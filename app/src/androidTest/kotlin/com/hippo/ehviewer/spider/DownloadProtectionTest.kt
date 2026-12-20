// Copyright 2026 Hycnyl. SPDX-License-Identifier: GPL-3.0-or-later
package com.hippo.ehviewer.spider

import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ehviewer.core.database.model.DownloadInfo
import com.ehviewer.core.files.exists
import com.ehviewer.core.files.toOkioPath
import com.ehviewer.core.model.BaseGalleryInfo
import com.ehviewer.core.model.V1GalleryPreview
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.download.DownloadManager
import com.hippo.ehviewer.download.SpiderInfoRefreshProblem
import com.hippo.ehviewer.download.SpiderInfoRefreshResult
import com.hippo.ehviewer.download.archiveFile
import com.hippo.ehviewer.download.downloadLocation
import com.hippo.ehviewer.download.galleryWorkGate
import com.hippo.ehviewer.download.readDirectoryIdentity
import com.hippo.ehviewer.download.refreshSpiderInfoDownload
import com.hippo.ehviewer.download.tempDownloadDir
import com.hippo.ehviewer.jni.archiveFdBatch
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.Path.Companion.toOkioPath
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import splitties.init.appCtx

@RunWith(AndroidJUnit4::class)
class DownloadProtectionTest {
    @Before
    fun prepareDownloadsOnFreshInstallation() {
        val root = File(requireNotNull(appCtx.getExternalFilesDir(null)), "download")
        check(root.isDirectory || root.mkdirs()) { "Cannot create fixture download root: $root" }
        assertEquals(root.toOkioPath(), downloadLocation)
    }

    private fun gallery() = BaseGalleryInfo(System.nanoTime(), "abcdef1234", title = "Local fixture", pages = 2)

    @Test
    fun nativeWriterReportsSourceAndOutputFailures() {
        val input = File.createTempFile("archive-input", ".bin", appCtx.cacheDir)
        val output = File.createTempFile("archive-output", ".cbz", appCtx.cacheDir)
        try {
            input.writeBytes(ByteArray(65536) { it.toByte() })
            fun write(inMode: Int, outMode: Int) {
                ParcelFileDescriptor.open(input, inMode).use { src ->
                    ParcelFileDescriptor.open(output, outMode).use { dst ->
                        archiveFdBatch(intArrayOf(src.fd), arrayOf("page"), dst.fd, 1)
                    }
                }
            }
            assertThrows(IOException::class.java) { write(ParcelFileDescriptor.MODE_WRITE_ONLY, ParcelFileDescriptor.MODE_WRITE_ONLY) }
            assertThrows(IOException::class.java) { write(ParcelFileDescriptor.MODE_READ_ONLY, ParcelFileDescriptor.MODE_READ_ONLY) }
        } finally {
            input.delete()
            output.delete()
        }
    }

    @Test
    fun archiveWriterMeasuresEntriesAndCompleteZipThroughPipe() = runBlocking(Dispatchers.IO) {
        val input = File.createTempFile("archive-pipe-input", ".bin", appCtx.cacheDir)
        val output = File.createTempFile("archive-pipe-output", ".cbz", appCtx.cacheDir)
        try {
            input.writeBytes(ByteArray(131072) { it.toByte() })
            val measurements = LongArray(4)
            val (readPipe, writePipe) = ParcelFileDescriptor.createPipe()
            val read = async {
                ParcelFileDescriptor.AutoCloseInputStream(readPipe).use { incoming ->
                    output.outputStream().use { incoming.copyTo(it) }
                }
            }
            writePipe.use { target ->
                ParcelFileDescriptor.open(input, ParcelFileDescriptor.MODE_READ_ONLY).use { page ->
                    archiveFdBatch(intArrayOf(page.fd), arrayOf("page"), target.fd, 1, measurements)
                }
            }
            read.await()
            assertEquals(input.inputStream().use { readRescueBytes(it) }, RescueFingerprint(measurements[0], measurements[1]))
            assertEquals(output.inputStream().use { readRescueBytes(it) }, RescueFingerprint(measurements[2], measurements[3]))
            ZipFile(output).use { zip ->
                val entry = requireNotNull(zip.getEntry("page"))
                assertEquals(ZipEntry.STORED, entry.method)
                assertArrayEquals(input.readBytes(), zip.getInputStream(entry).use { it.readBytes() })
            }
        } finally {
            input.delete()
            output.delete()
        }
        Unit
    }

    @Test
    fun interruptedDownloadKeepsOnlyVerifiedSourcesEligibleForCleanup() = runBlocking(Dispatchers.IO) {
        val book = gallery()
        val dir = downloadLocation / "${book.gid}-archive-test"
        val temp = requireNotNull(book.tempDownloadDir).toFile()
        val first = File(temp, perFilename(0, "jpg"))
        val second = File(temp, perFilename(1, "jpg"))
        val archive = dir / "${book.gid}.cbz"
        val old = Settings.saveAsCbz.value
        try {
            Settings.saveAsCbz.value = true
            Settings.saveAsCbz.valueFlow().first { it }
            assertTrue(dir.toFile().mkdirs())
            assertTrue(temp.mkdirs())
            writeComicInfo(book.getComicInfo(), dir / COMIC_INFO_FILE)
            first.writeBytes(byteArrayOf(11, 12))
            suspend fun open() = SpiderDen(book, dir.name).also { it.setMode(SpiderQueen.MODE_DOWNLOAD) }
            val failed = open()
            assertTrue(failed.archive(2))
            assertFalse(failed.postArchive())
            assertTrue(first.exists())
            assertFalse(archive.exists())

            second.writeBytes(byteArrayOf(20, 21))
            val marker = dir / ".${archive.name}.download-incomplete"
            marker.toFile().writeText(archive.name)
            archive.toFile().writeText("interrupted")
            assertNull(dir.completedArchive(archive.name))
            val cachedOutput = CachedPageOutput({}) { error("Must not offer to overwrite an incomplete managed archive") }
            assertThrows(IllegalStateException::class.java) { runBlocking { cachedOutput.write(first, archive) } }
            val retry = open()
            assertFalse(retry.archive(2))
            assertFalse(marker.exists())
            ZipFile(archive.toFile()).use { zip ->
                assertEquals(listOf(first.name, second.name, COMIC_INFO_FILE), zip.entries().asSequence().map { it.name }.toList())
                assertArrayEquals(first.readBytes(), zip.getInputStream(zip.getEntry(first.name)).use { it.readBytes() })
            }
            val backup = File(dir.toFile(), "moved.cbz")
            assertTrue(archive.toFile().renameTo(backup))
            assertFalse(retry.postArchive())
            assertTrue(first.exists())
            assertTrue(backup.renameTo(archive.toFile()))
            second.writeText("replaced after archiving")
            val extra = File(temp, "keep.txt").apply { writeText("unrelated") }
            assertTrue(retry.postArchive())
            assertFalse(first.exists())
            assertTrue(second.exists())
            assertTrue(extra.exists())
        } finally {
            temp.deleteRecursively()
            dir.toFile().deleteRecursively()
            Settings.saveAsCbz.value = old
        }
        Unit
    }

    @Test
    fun publicationFailurePreservesSourceAndExistingUnmarkedArchive() {
        val dir = File(appCtx.cacheDir, "publish-${System.nanoTime()}")
        assertTrue(dir.mkdirs())
        try {
            val source = File(dir, "page").apply { writeBytes(ByteArray(131072) { it.toByte() }) }
            val original = source.readBytes()
            val destination = File(dir, "123.cbz").toOkioPath()
            fun stage() = prepareDownloadArchive(destination).also { staged ->
                ZipOutputStream(staged.toFile().outputStream()).use { zip ->
                    zip.putNextEntry(ZipEntry("page").apply { time = 1700000000000L })
                    source.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
            }
            val firstStage = stage()
            assertEquals(destination.parent, firstStage.parent)
            val bytes = firstStage.toFile().readBytes()
            val expected = firstStage.withRescueInput { readRescueBytes(it) }
            firstStage.toFile().appendBytes(byteArrayOf(100))
            assertThrows(IllegalStateException::class.java) { publishDownloadArchive(firstStage, destination, expected) {} }
            assertFalse(destination.exists())
            val secondStage = stage()
            assertThrows(IOException::class.java) {
                publishDownloadArchive(secondStage, destination, expected) {
                    if (destination.exists() && destination.hasIncompleteDownloadArchive()) throw IOException("Interrupted before final verification")
                }
            }
            assertArrayEquals(original, source.readBytes())
            assertNull(dir.toOkioPath().completedArchive(destination.name))
            val thirdStage = stage()
            publishDownloadArchive(thirdStage, destination, thirdStage.withRescueInput { readRescueBytes(it) }) {}
            assertArrayEquals(bytes, destination.toFile().readBytes())
            destination.toFile().writeText("pre-existing archive")
            assertThrows(IllegalStateException::class.java) { prepareDownloadArchive(destination) }
            assertEquals("pre-existing archive", destination.toFile().readText())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun retainedReaderCanCompleteAnotherDownloadAfterTheFirstCbz() = runBlocking(Dispatchers.IO) {
        val book = gallery()
        val root = downloadLocation
        val dir = root / "${book.gid}-retry"
        val temp = requireNotNull(book.tempDownloadDir).toFile()
        val archive = File(dir.toFile(), "${book.gid}.cbz")
        val old = Settings.saveAsCbz.value
        var attachedReader: SpiderQueen? = null
        try {
            Settings.saveAsCbz.value = true
            Settings.saveAsCbz.valueFlow().first { it }
            assertTrue(dir.toFile().mkdirs())
            assertTrue(temp.mkdirs())
            writeComicInfo(book.getComicInfo(), dir / COMIC_INFO_FILE)
            val info = SpiderInfo(book.gid, book.token, 2, mutableMapOf(0 to "0123456789", 1 to "fedcba9876"))
            val sidecar = dir / SpiderQueen.SPIDER_INFO_FILENAME
            assertTrue(info.saveToCache())
            assertFalse(sidecar.exists())
            repeat(2) { File(temp, perFilename(it, "jpg")).writeBytes(byteArrayOf(it.toByte(), 10)) }
            assertTrue(DownloadManager.restoreFromDirectory(root, book, dir.name))
            val reader = SpiderQueen.obtainSpiderQueen(book, SpiderQueen.MODE_READ)
            attachedReader = reader
            withTimeout(20_000) { reader.awaitReady() }

            suspend fun finishAttempt() = coroutineScope {
                val result = async(start = CoroutineStart.UNDISPATCHED) {
                    withTimeout(25_000) {
                        DownloadManager.notifyFlow.first { it.gid == book.gid && it.state == DownloadInfo.STATE_FINISH }
                    }
                }
                DownloadManager.startDownload(book, null)
                result.await()
            }
            finishAttempt()
            assertTrue(archive.isFile)
            assertEquals(info.pTokenMap, readCompatFromPath(sidecar)?.pTokenMap)
            val saved = File(dir.toFile(), "first.saved")
            assertTrue(archive.renameTo(saved))
            finishAttempt()
            ZipFile(archive).use { zip -> assertEquals(3, zip.size()) }
            assertTrue(File(temp, perFilename(0, "jpg")).isFile)
            assertEquals(2, reader.size)

            assertTrue(archive.renameTo(File(dir.toFile(), "second.saved")))
            Settings.saveAsCbz.value = false
            Settings.saveAsCbz.valueFlow().first { !it }
            assertTrue(sidecar.toFile().delete())
            finishAttempt()
            assertEquals(info.pTokenMap, readCompatFromPath(sidecar)?.pTokenMap)
            assertFalse(archive.exists())
            assertArrayEquals(byteArrayOf(0, 10), File(dir.toFile(), perFilename(0, "jpg")).readBytes())
            assertArrayEquals(byteArrayOf(1, 10), File(dir.toFile(), perFilename(1, "jpg")).readBytes())
        } finally {
            DownloadManager.stopDownload(book.gid)
            attachedReader?.let {
                SpiderQueen.releaseSpiderQueen(it, SpiderQueen.MODE_READ)
                withTimeout(25_000) { it.coroutineContext.job.join() }
            }
            DownloadManager.deleteDownload(book.gid, false)
            EhDB.removeDownloadDirname(book.gid)
            dir.toFile().deleteRecursively()
            temp.deleteRecursively()
            Settings.saveAsCbz.value = old
        }
        Unit
    }

    @Test
    fun activeReaderCheckpointsAndFailedCbzStillPersistsMetadata() = runBlocking(Dispatchers.IO) {
        val book = gallery()
        val root = downloadLocation
        val dir = root / "${book.gid}-failed-archive"
        val temp = requireNotNull(book.tempDownloadDir).toFile()
        val sidecar = dir / SpiderQueen.SPIDER_INFO_FILENAME
        val old = Settings.saveAsCbz.value
        var reader: SpiderQueen? = null
        var downloading: SpiderQueen? = null
        try {
            Settings.saveAsCbz.value = true
            Settings.saveAsCbz.valueFlow().first { it }
            assertTrue(dir.toFile().mkdirs())
            assertTrue(temp.mkdirs())
            writeComicInfo(book.getComicInfo(), dir / COMIC_INFO_FILE)
            val info = SpiderInfo(book.gid, book.token, 2, mutableMapOf(0 to "1234567890"))
            assertTrue(info.saveToCache())
            assertTrue(DownloadManager.restoreFromDirectory(root, book, dir.name))
            reader = SpiderQueen.obtainSpiderQueen(book, SpiderQueen.MODE_READ)
            reader.awaitReady()
            val added = "fedcba9876"
            val expected = info.pTokenMap + (1 to added)
            assertEquals(added, reader.readPreviewToken(listOf(V1GalleryPreview("", 1, added)), previewIndex = 0, index = 1))
            withTimeout(20_000) {
                while (readCompatFromPath(sidecar)?.pTokenMap != expected || readFromCache(book.gid)?.pTokenMap != expected) delay(100)
            }
            assertTrue(sidecar.toFile().delete())
            assertTrue(File(dir.toFile(), "${book.gid}.cbz").mkdir())
            repeat(2) { File(temp, perFilename(it, "jpg")).writeBytes(byteArrayOf(10, it.toByte())) }
            val result = CompletableDeferred<Boolean>()
            downloading = SpiderQueen.obtainSpiderQueen(book, SpiderQueen.MODE_DOWNLOAD)
            downloading.addOnSpiderListener(object : SpiderQueen.OnSpiderListener {
                override fun onFinish(finished: Int, downloaded: Int, total: Int, failed: Boolean) {
                    result.complete(failed)
                }
            })
            downloading.startDownload()
            assertTrue(withTimeout(25_000) { result.await() })
            assertEquals(expected, readCompatFromPath(sidecar)?.pTokenMap)
            repeat(2) { assertArrayEquals(byteArrayOf(10, it.toByte()), File(temp, perFilename(it, "jpg")).readBytes()) }
        } finally {
            downloading?.let { SpiderQueen.releaseSpiderQueen(it, SpiderQueen.MODE_DOWNLOAD) }
            reader?.let {
                SpiderQueen.releaseSpiderQueen(it, SpiderQueen.MODE_READ)
                withTimeout(25_000) { it.coroutineContext.job.join() }
            }
            DownloadManager.deleteDownload(book.gid, false)
            EhDB.removeDownloadDirname(book.gid)
            dir.toFile().deleteRecursively()
            temp.deleteRecursively()
            Settings.saveAsCbz.value = old
        }
        Unit
    }

    @Test
    fun readerBackfillsMissingCacheAndReusesBothSyncedCopies() = runBlocking(Dispatchers.IO) {
        val book = gallery()
        val dir = getGalleryDownloadDir(book)
        val sidecar = dir / SpiderQueen.SPIDER_INFO_FILENAME
        val info = SpiderInfo(book.gid, book.token, 2, mutableMapOf(0 to "1234567890", 1 to "fedcba9876"))
        try {
            assertTrue(dir.toFile().mkdirs())
            info.write(sidecar)
            assertTrue(sidecar.toFile().setLastModified(1_700_000_000_000))
            val sidecarTime = sidecar.toFile().lastModified()

            suspend fun openAndClose() {
                val reader = SpiderQueen.obtainSpiderQueen(book, SpiderQueen.MODE_READ)
                try {
                    reader.awaitReady()
                    assertEquals(2, reader.size)
                } finally {
                    SpiderQueen.releaseSpiderQueen(reader, SpiderQueen.MODE_READ)
                    withTimeout(25_000) { reader.coroutineContext.job.join() }
                }
            }

            assertNull(readFromCache(book.gid))
            openAndClose()
            val cached = requireNotNull(readCachedSpiderInfo(book.gid))
            assertTrue(info.sameStoredMetadata(cached.first))
            delay(30)
            openAndClose()
            assertEquals(sidecarTime, sidecar.toFile().lastModified())
            assertEquals(cached.second, readCachedSpiderInfo(book.gid)?.second)
        } finally {
            EhDB.removeDownloadDirname(book.gid)
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun newerRescueCacheDoesNotOverrideAnAuthoritativeSidecar() {
        val book = gallery()
        val directory = File.createTempFile("spider-info-merge", "", appCtx.cacheDir).apply {
            check(delete() && mkdir())
        }
        val file = directory.toOkioPath() / SpiderQueen.SPIDER_INFO_FILENAME
        val authoritative = SpiderInfo(book.gid, book.token, 600, mutableMapOf(0 to "aaaaaaaaaa"))
        val rescue = SpiderInfo(
            book.gid,
            book.token,
            0,
            mutableMapOf(0 to "bbbbbbbbbb", 599 to "cccccccccc", 649 to "dddddddddd"),
            cachedPageCount = 650,
        )
        try {
            authoritative.write(file)
            assertTrue(file.toFile().setLastModified(1_700_000_000_000))
            assertTrue(rescue.saveToCache())
            val local = SpiderInfoFile(file)
            val cached = requireNotNull(readCachedSpiderInfo(book.gid))
            assertTrue(cached.second > local.lastModifiedAt)
            val copies = storedSpiderInfoSources(book.gid, book.token, local, cached)
            val merged = copies.first().mergeMissingFrom(copies.drop(1))
            assertEquals(600, merged.authoritativePages)
            assertEquals(0, merged.cachedPageCount)
            assertEquals(mapOf(0 to "aaaaaaaaaa", 599 to "cccccccccc"), merged.pTokenMap)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun atomicMetadataWritePreservesTheOldFileOnCancellation() {
        val directory = File.createTempFile("spider-info", "", appCtx.cacheDir).apply {
            check(delete() && mkdir())
        }
        val file = directory.toOkioPath() / SpiderQueen.SPIDER_INFO_FILENAME
        val old = SpiderInfo(20, "abcdef1234", 2, mutableMapOf(0 to "1234567890"))
        val fresh = SpiderInfo(20, "abcdef1234", 2, mutableMapOf(0 to "9876543210"))
        try {
            old.writeSafely(file)
            var checkpoints = 0
            assertThrows(CancellationException::class.java) {
                fresh.writeSafely(file) { if (++checkpoints == 2) throw CancellationException() }
            }
            assertEquals(old.pTokenMap, readCompatFromPath(file)?.pTokenMap)
            assertEquals(listOf(SpiderQueen.SPIDER_INFO_FILENAME), directory.list().orEmpty().toList())
            fresh.writeSafely(file)
            assertEquals(fresh.pTokenMap, readCompatFromPath(file)?.pTokenMap)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun safWriteReadsTheBackupAfterTheProviderInterruptsReplacementAndRollback() {
        val tree = DocumentsContract.buildTreeDocumentUri(SpiderInfoTestProvider.AUTHORITY, "root")
        val rootUri = DocumentsContract.buildDocumentUriUsingTree(tree, "root")
        val file = rootUri.toOkioPath() / SpiderQueen.SPIDER_INFO_FILENAME
        val resolver = appCtx.contentResolver
        val authority = Uri.parse("content://${SpiderInfoTestProvider.AUTHORITY}")
        fun control(method: String) = resolver.call(authority, method, null, null)
        val old = SpiderInfo(21, "abcdef1234", 2, mutableMapOf(0 to "1234567890"))
        val fresh = SpiderInfo(21, "abcdef1234", 2, mutableMapOf(1 to "9876543210"))
        control("reset")
        try {
            old.writeSafely(file)
            assertEquals(old.pTokenMap, readCompatFromPath(file)?.pTokenMap)
            control("interrupt")
            assertThrows(IOException::class.java) { fresh.writeSafely(file) }
            assertEquals(old.pTokenMap, readCompatFromPath(file)?.pTokenMap)
            assertTrue((rootUri.toOkioPath() / ".ehviewer.previous").exists())
            control("resume")
            fresh.writeSafely(file)
            assertEquals(fresh.pTokenMap, readCompatFromPath(file)?.pTokenMap)
            assertFalse((rootUri.toOkioPath() / ".ehviewer.previous").exists())
            assertFalse((rootUri.toOkioPath() / ".ehviewer.writing").exists())
        } finally {
            control("reset")
        }
    }

    @Test
    fun refreshBackfillsExistingCbzAndPreservesDataOnPartialOrFailedRequests() = runBlocking(Dispatchers.IO) {
        val book = gallery()
        val root = downloadLocation
        val dir = root / "${book.gid}-metadata-refresh"
        val sidecar = dir / SpiderQueen.SPIDER_INFO_FILENAME
        val comic = (dir / COMIC_INFO_FILE).toFile()
        val archive = (dir / "${book.gid}.cbz").toFile()
        try {
            assertTrue(dir.toFile().mkdirs())
            writeComicInfo(book.getComicInfo(), comic.toOkioPath())
            ZipOutputStream(archive.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry(perFilename(0, "jpg")))
                zip.write(byteArrayOf(1, 2, 3))
                zip.closeEntry()
            }
            assertTrue(DownloadManager.restoreFromDirectory(root, book, dir.name))
            val row = requireNotNull(DownloadManager.getDownloadInfo(book.gid))
            val state = row.state
            val oldComic = comic.readBytes()
            val oldArchive = archive.readBytes()
            val target = DownloadManager.snapshotSpiderInfoRefresh().second.single { it.gid == book.gid }
            val busy = Job()
            galleryWorkGate.observe(book.gid, busy)
            try {
                assertNull(refreshSpiderInfoDownload(root, target, postponeIfBusy = true) { _, _ -> error("An active gallery was fetched") })
            } finally {
                busy.complete()
            }

            assertFalse(sidecar.exists())
            val initial = SpiderInfo(book.gid, book.token, 2, mutableMapOf(0 to "1234567890", 1 to "fedcba9876"))
            val complete = refreshSpiderInfoDownload(root, target) { gid, token ->
                assertEquals(book.gid, gid)
                assertEquals(book.token, token)
                SpiderInfoFetch(initial)
            }
            assertEquals(SpiderInfoRefreshResult.Complete, complete?.result)
            assertTrue(complete?.created == true)
            assertEquals(initial.pTokenMap, readCompatFromPath(sidecar)?.pTokenMap)
            assertEquals(initial.pTokenMap, readFromCache(book.gid)?.pTokenMap)

            val partial = SpiderInfo(book.gid, book.token, 2, mutableMapOf(0 to "abcdef1234"))
            val result = refreshSpiderInfoDownload(root, target) { _, _ -> SpiderInfoFetch(partial, IOException("Preview ended early")) }
            assertEquals(SpiderInfoRefreshResult.Partial, result?.result)
            assertFalse(result?.created ?: true)
            val expected = mutableMapOf(0 to "abcdef1234", 1 to "fedcba9876")
            assertEquals(expected, readCompatFromPath(sidecar)?.pTokenMap)

            val unavailable = refreshSpiderInfoDownload(root, target) { _, _ -> throw IOException("Gallery unavailable") }
            assertEquals(SpiderInfoRefreshResult.Unavailable, unavailable?.result)
            assertEquals(expected, readCompatFromPath(sidecar)?.pTokenMap)
            assertArrayEquals(oldComic, comic.readBytes())
            val cancelled = runCatching {
                refreshSpiderInfoDownload(root, target) { _, _ -> throw CancellationException("Fixture cancelled") }
            }.exceptionOrNull()
            assertTrue(cancelled is CancellationException)
            assertEquals(expected, readCompatFromPath(sidecar)?.pTokenMap)
            assertArrayEquals(oldArchive, archive.readBytes())
            assertSame(row, DownloadManager.getDownloadInfo(book.gid))
            assertEquals(state, row.state)

            val removed = refreshSpiderInfoDownload(root, target) { _, _ ->
                DownloadManager.deleteDownload(book.gid, false)
                SpiderInfoFetch(initial)
            }
            assertEquals(SpiderInfoRefreshProblem.Directory, removed?.issue)
            assertEquals(expected, readCompatFromPath(sidecar)?.pTokenMap)
        } finally {
            DownloadManager.deleteDownload(book.gid, false)
            EhDB.removeDownloadDirname(book.gid)
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun refreshRepairsWrongIdentityWithMatchingDatabaseAndComicInfo() = runBlocking(Dispatchers.IO) {
        val book = gallery()
        val root = downloadLocation
        val dir = root / "${book.gid}-repair-sidecar"
        val comic = dir / COMIC_INFO_FILE
        val sidecar = dir / SpiderQueen.SPIDER_INFO_FILENAME
        val wrong = SpiderInfo(book.gid + 1, "0123456789", 2, mutableMapOf(0 to "1234567890"), previewPerPage = 60)
        val fresh = SpiderInfo(book.gid, book.token, 2, mutableMapOf(0 to "aaaaaaaaaa", 1 to "bbbbbbbbbb"))
        try {
            assertTrue(dir.toFile().mkdirs())
            writeComicInfo(book.getComicInfo(), comic)
            assertTrue(DownloadManager.restoreFromDirectory(root, book, dir.name))
            wrong.write(sidecar)
            val target = DownloadManager.snapshotSpiderInfoRefresh().second.single { it.gid == book.gid }
            val original = sidecar.toFile().readBytes()
            assertThrows(IllegalStateException::class.java) { fresh.writeSafely(sidecar) }
            assertArrayEquals(original, sidecar.toFile().readBytes())

            val partial = SpiderInfo(book.gid, book.token, 2, mutableMapOf(0 to "cccccccccc"), previewPerPage = 44)
            assertEquals(
                SpiderInfoRefreshResult.Deferred,
                refreshSpiderInfoDownload(root, target) { _, _ -> SpiderInfoFetch(partial) }?.result,
            )
            assertArrayEquals(original, sidecar.toFile().readBytes())

            val repaired = refreshSpiderInfoDownload(root, target) { _, _ -> SpiderInfoFetch(fresh) }
            assertEquals(SpiderInfoRefreshResult.Complete, repaired?.result)
            assertFalse(repaired?.created ?: true)
            assertTrue(fresh.sameStoredMetadata(readCompatFromPath(sidecar)))
            assertTrue(fresh.sameStoredMetadata(readFromCache(book.gid)))

            val conflicting = BaseGalleryInfo(book.gid, "0123456789", title = "Conflicting link", pages = 2)
            writeComicInfo(conflicting.getComicInfo(), comic)
            val result = refreshSpiderInfoDownload(root, target) { _, _ -> error("Conflicting identity was fetched") }
            assertEquals(SpiderInfoRefreshProblem.Identity, result?.issue)
            assertTrue(fresh.sameStoredMetadata(readCompatFromPath(sidecar)))
        } finally {
            DownloadManager.deleteDownload(book.gid, false)
            EhDB.removeDownloadDirname(book.gid)
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun refreshUsesTheMatchingCacheWhenTheRegisteredTokenIsMissing() = runBlocking(Dispatchers.IO) {
        val book = BaseGalleryInfo(System.nanoTime(), "", title = "Missing token fixture", pages = 2)
        val root = downloadLocation
        val dir = root / "${book.gid}-missing-token"
        val info = SpiderInfo(book.gid, "abcdef1234", 2, mutableMapOf(0 to "aaaaaaaaaa", 1 to "bbbbbbbbbb"))
        try {
            assertTrue(dir.toFile().mkdirs())
            assertTrue(DownloadManager.restoreDownload(book, dir.name))
            assertTrue(info.saveToCache())
            val target = DownloadManager.snapshotSpiderInfoRefresh().second.single { it.gid == book.gid }
            val result = refreshSpiderInfoDownload(root, target) { gid, token ->
                assertEquals(info.gid, gid)
                assertEquals(info.token, token)
                SpiderInfoFetch(info)
            }
            assertEquals(SpiderInfoRefreshResult.Complete, result?.result)
            assertTrue(result?.created == true)
            assertTrue(info.sameStoredMetadata(readCompatFromPath(dir / SpiderQueen.SPIDER_INFO_FILENAME)))
            assertEquals("", DownloadManager.getDownloadInfo(book.gid)?.token)
        } finally {
            DownloadManager.deleteDownload(book.gid, false)
            EhDB.removeDownloadDirname(book.gid)
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun restorationProtectsRenamedDirectoryBeforeAndAfterConfirmation() = runBlocking(Dispatchers.IO) {
        val book = gallery()
        val root = downloadLocation
        val old = root / "${book.gid}-before"
        val moved = root / "${book.gid}-after"
        val orphan = root / "${book.gid + 1}-unused"
        val backup = File.createTempFile("download-restored-backup", ".db", appCtx.cacheDir)
        try {
            assertTrue(old.toFile().mkdirs())
            writeComicInfo(book.getComicInfo(), old / COMIC_INFO_FILE)
            assertTrue(DownloadManager.restoreFromDirectory(root, book, old.name))
            val item = requireNotNull(DownloadManager.getDownloadInfo(book.gid))
            val state = item.state
            assertTrue(old.toFile().renameTo(moved.toFile()))
            assertTrue(DownloadManager.reattachDownloadDirectory(root, book, moved))
            assertSame(item, DownloadManager.getDownloadInfo(book.gid))
            assertEquals(moved.name, item.dirname)
            assertEquals(state, item.state)
            assertEquals(moved.name, EhDB.getAllDownloadInfo().single { it.gid == book.gid }.dirname)
            File(moved.toFile(), "${book.gid}.zip").writeText("old archive")
            File(moved.toFile(), "${book.gid}.cbz").writeText("in progress")
            File(moved.toFile(), ".${book.gid}.cbz.download-incomplete").writeText("busy")
            assertEquals("${book.gid}.zip", item.archiveFile?.name)
            assertFalse(DownloadManager.isRedundantDirectory(root, moved))
            assertFalse(DownloadManager.deleteRedundantDirectory(root, moved))
            assertTrue(moved.exists())

            assertTrue(orphan.toFile().mkdirs())
            assertTrue(DownloadManager.isRedundantDirectory(root, orphan))
            // A replacement may contain only its CBZ, with neither sidecar available.
            val namedArchive = File(orphan.toFile(), "${book.gid}.cbz")
            namedArchive.writeText("foreign gallery")
            assertFalse(DownloadManager.deleteRedundantDirectory(root, orphan))
            assertTrue(namedArchive.delete())
            assertTrue(DownloadManager.isRedundantDirectory(root, orphan))
            // The dialog is open. Ownership changes before its delete button is pressed.
            writeComicInfo(book.getComicInfo(), orphan / COMIC_INFO_FILE)
            assertFalse(DownloadManager.deleteRedundantDirectory(root, orphan))
            assertTrue(orphan.exists())
            SpiderInfo(book.gid + 1, book.token, 2).write(orphan / SpiderQueen.SPIDER_INFO_FILENAME)
            assertNull(readDirectoryIdentity(orphan))
            assertFalse(DownloadManager.deleteRedundantDirectory(root, orphan))
            assertNotNull(readDirectoryIdentity(moved))

            EhDB.exportDB(backup.toOkioPath())
            DownloadManager.deleteDownload(book.gid, false)
            EhDB.removeDownloadDirname(book.gid)
            EhDB.importDB(backup.toOkioPath())
            assertEquals(moved.name, DownloadManager.getDownloadInfo(book.gid)?.dirname)
        } finally {
            backup.delete()
            DownloadManager.deleteDownload(book.gid, false)
            EhDB.removeDownloadDirname(book.gid)
            listOf(old, moved, orphan).forEach { it.toFile().deleteRecursively() }
        }
    }
}
