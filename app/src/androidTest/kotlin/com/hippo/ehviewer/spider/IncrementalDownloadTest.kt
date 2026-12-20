// Copyright 2026 Hycnyl. SPDX-License-Identifier: GPL-3.0-or-later
package com.hippo.ehviewer.spider

import android.graphics.Bitmap
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ehviewer.core.database.model.DownloadInfo
import com.ehviewer.core.files.SystemFileSystem
import com.ehviewer.core.files.delete
import com.ehviewer.core.files.exists
import com.ehviewer.core.files.openFileDescriptor
import com.ehviewer.core.files.toOkioPath
import com.ehviewer.core.files.toUri
import com.ehviewer.core.files.write
import com.ehviewer.core.model.BaseGalleryInfo
import com.hippo.ehviewer.EhApplication.Companion.imageCache
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.client.data.GalleryVersionNode
import com.hippo.ehviewer.client.data.GalleryVersionRef
import com.hippo.ehviewer.client.data.IncrementalDiscovery
import com.hippo.ehviewer.client.data.IncrementalDiscoveryIssue
import com.hippo.ehviewer.client.getImageKey
import com.hippo.ehviewer.coil.edit
import com.hippo.ehviewer.download.DownloadManager
import com.hippo.ehviewer.download.IncrementalDownload
import com.hippo.ehviewer.download.IncrementalPhase
import com.hippo.ehviewer.download.IncrementalRequest
import com.hippo.ehviewer.download.IncrementalStatus
import com.hippo.ehviewer.download.VersionDownloadSelection
import com.hippo.ehviewer.download.downloadLocation
import com.hippo.ehviewer.download.tempDownloadDir
import com.hippo.ehviewer.jni.archiveFdBatch
import com.hippo.ehviewer.ui.VersionCleanupChoice
import com.hippo.ehviewer.ui.VersionCleanupTarget
import com.hippo.ehviewer.ui.VersionFavorites
import com.hippo.ehviewer.ui.cleanVersion
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.Path
import okio.Path.Companion.toOkioPath
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import splitties.init.appCtx

@RunWith(AndroidJUnit4::class)
class IncrementalDownloadTest {
    @Before
    fun prepareDownloads() {
        checkNotNull(appCtx.getExternalFilesDir(null)).resolve("download").mkdirs()
    }

    private fun gallery(label: String, pages: Int = 6) = BaseGalleryInfo(System.nanoTime(), "abcdef1234", title = label, pages = pages)

    private fun png(color: Int): ByteArray = ByteArrayOutputStream().use { out ->
        val bitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(color or 0xff000000.toInt())
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
            out.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }

    private suspend fun register(book: BaseGalleryInfo): Path {
        val path = downloadLocation / "${book.gid}-incremental-test"
        SystemFileSystem.createDirectory(path, mustCreate = true)
        writeComicInfo(book.getComicInfo(), path / COMIC_INFO_FILE)
        assertTrue(DownloadManager.restoreFromDirectory(downloadLocation, book, path.name))
        return path
    }

    private suspend fun selectDownloadFormat(cbz: Boolean) {
        Settings.withMutableSnapshot { it[Settings.saveAsCbz] = cbz }
        assertEquals(cbz, Settings.snapshot()[Settings.saveAsCbz])
    }

    private suspend fun awaitPreview(target: BaseGalleryInfo): IncrementalStatus = withTimeout(25_000) {
        val status = IncrementalDownload.state.first { it != null && it.target.gid == target.gid && (it.phase == IncrementalPhase.Review || !it.active) }
        checkNotNull(status).also { assertEquals(IncrementalPhase.Review, it.phase) }
    }

    private suspend fun approvePreview(target: BaseGalleryInfo) {
        assertTrue(IncrementalDownload.approve(awaitPreview(target), label = null, pauseSources = false))
    }

    private fun discovery(vararg sources: BaseGalleryInfo) = IncrementalDiscovery(
        sources.map { GalleryVersionNode(GalleryVersionRef(it.gid, it.token), pages = it.pages) },
    )

    private fun request(target: BaseGalleryInfo, vararg sources: BaseGalleryInfo) = IncrementalRequest(target) { discovery(*sources) }

    private suspend fun awaitPhase(target: BaseGalleryInfo, phase: IncrementalPhase, after: Int = -1): IncrementalStatus = withTimeout(25_000) {
        checkNotNull(IncrementalDownload.state.first { it != null && it.target.gid == target.gid && it.phase == phase && it.decisionId > after })
    }

    @Test
    fun runningTargetKeepsDownloadingUntilTheUserConfirms() = transferOrdinaryTarget(queued = false)

    @Test
    fun waitingTargetCanEnterIncrementalWhileTheQueueIsBusy() = transferOrdinaryTarget(queued = true)

    @Test
    fun changedPlanAfterPausingTargetAsksForASecondConfirmation() = transferOrdinaryTarget(queued = true, revisePlan = true)

    private fun transferOrdinaryTarget(queued: Boolean, revisePlan: Boolean = false) = runBlocking(Dispatchers.IO) {
        val preferences = Settings.snapshot()
        val oldDelay = preferences[Settings.downloadDelay]
        val oldThreads = preferences[Settings.multiThreadDownload]
        val oldFormat = preferences[Settings.saveAsCbz]
        Settings.withMutableSnapshot {
            it[Settings.downloadDelay] = 120_000
            it[Settings.multiThreadDownload] = 1
            it[Settings.saveAsCbz] = false
        }
        val source = gallery("Source with the two missing pages", 2)
        val target = gallery("Partly downloaded target", 3)
        val blocker = gallery("Earlier queue entry", 1).takeIf { queued }
        val sourceDir = register(source)
        val targetDir = register(target)
        val original = checkNotNull(DownloadManager.getDownloadInfo(target.gid))
        val label = "Incremental test ${target.gid}"
        val tokens = listOf("1111111111", "2222222222", "3333333333")
        val bytes = List(3) { png(it + 41) }
        val expected = if (queued) DownloadInfo.STATE_WAIT else DownloadInfo.STATE_DOWNLOAD
        try {
            DownloadManager.addLabel(label)
            DownloadManager.changeLabel(listOf(original), label)
            for (page in 0..1) (sourceDir / perFilename(page, "png")).write { write(bytes[page + 1]) }
            SpiderInfo(source.gid, source.token, 2, mutableMapOf(0 to tokens[1], 1 to tokens[2])).write(sourceDir / SpiderQueen.SPIDER_INFO_FILENAME)
            (targetDir / perFilename(0, "png")).write { write(bytes[0]) }
            SpiderInfo(target.gid, target.token, 3, tokens.withIndex().associate { it.index to it.value }.toMutableMap()).write(targetDir / SpiderQueen.SPIDER_INFO_FILENAME)
            if (blocker != null) {
                val dir = register(blocker)
                SpiderInfo(blocker.gid, blocker.token, 1, mutableMapOf(0 to "4444444444")).write(dir / SpiderQueen.SPIDER_INFO_FILENAME)
                DownloadManager.startDownload(blocker, null)
                awaitDownloadState(blocker, DownloadInfo.STATE_DOWNLOAD)
            }
            DownloadManager.startDownload(target, null)
            awaitDownloadState(target, expected)

            assertTrue(IncrementalDownload.start(request(target, source)) { _, _, _, _, _ -> error("Unexpected metadata request") })
            val cancelledReview = awaitPreview(target)
            assertEquals(2, cancelledReview.preview?.planned)
            assertEquals(expected, original.state)
            IncrementalDownload.cancel()
            IncrementalDownload.awaitCompletion()
            assertEquals(IncrementalPhase.Cancelled, IncrementalDownload.state.value?.phase)
            assertEquals(expected, original.state)
            assertFalse((targetDir / perFilename(1, "png")).exists())

            assertTrue(IncrementalDownload.start(request(target, source)) { _, _, _, _, _ -> error("Unexpected metadata request") })
            val review = awaitPreview(target)
            if (revisePlan) {
                for (page in 0..1) (sourceDir / perFilename(page, "png")).delete()
            }
            assertTrue(IncrementalDownload.approve(review, label = null, pauseSources = false))
            if (revisePlan) {
                val revised = awaitPhase(target, IncrementalPhase.Review, after = review.decisionId)
                assertTrue(revised.targetPaused)
                assertTrue(checkNotNull(revised.preview).planChanged)
                assertEquals(0, revised.preview.planned)
                assertEquals(DownloadInfo.STATE_NONE, original.state)
                assertSame(original, DownloadManager.getDownloadInfo(target.gid))
                assertFalse(IncrementalDownload.approve(review, label = null, pauseSources = false))
                assertFalse((targetDir / perFilename(1, "png")).exists())
                assertTrue(IncrementalDownload.downloadNormally(revised))
                IncrementalDownload.awaitCompletion()
                DownloadManager.startDownload(target, null)
                awaitDownloadState(target, DownloadInfo.STATE_WAIT)
                return@runBlocking
            }
            val queuedStatus = awaitPhase(target, IncrementalPhase.Queued)
            assertTrue(queuedStatus.targetPaused)
            assertEquals(2, queuedStatus.reused)
            assertEquals(0, queuedStatus.remaining)
            assertSame(original, DownloadManager.getDownloadInfo(target.gid))
            assertEquals(targetDir.name, original.dirname)
            assertEquals(label, original.label)
            bytes.forEachIndexed { page, image -> assertArrayEquals(image, (targetDir / perFilename(page, "png")).withRescueInput { it.readBytes() }) }
            if (blocker != null) DownloadManager.stopDownload(blocker.gid)
            awaitDownloadState(target, DownloadInfo.STATE_FINISH)
        } finally {
            IncrementalDownload.cancel()
            IncrementalDownload.awaitCompletion()
            if (blocker != null) DownloadManager.deleteDownload(blocker.gid, deleteFiles = true)
            DownloadManager.deleteDownload(target.gid, deleteFiles = true)
            DownloadManager.deleteDownload(source.gid, deleteFiles = true)
            DownloadManager.deleteLabel(label)
            Settings.withMutableSnapshot {
                it[Settings.downloadDelay] = oldDelay
                it[Settings.multiThreadDownload] = oldThreads
                it[Settings.saveAsCbz] = oldFormat
            }
        }
    }

    @Test
    fun targetFinishingDuringReviewEndsTheIncrementalTask() = runBlocking(Dispatchers.IO) {
        val oldFormat = Settings.snapshot()[Settings.saveAsCbz]
        selectDownloadFormat(false)
        val source = gallery("Same single page", 1)
        val target = gallery("Finishes before confirmation", 1)
        val sourceDir = register(source)
        val targetDir = register(target)
        try {
            val tokens = mapOf(0 to "1111111111")
            (sourceDir / perFilename(0, "png")).write { write(png(56)) }
            SpiderInfo(source.gid, source.token, 1, tokens.toMutableMap()).write(sourceDir / SpiderQueen.SPIDER_INFO_FILENAME)
            SpiderInfo(target.gid, target.token, 1, tokens.toMutableMap()).write(targetDir / SpiderQueen.SPIDER_INFO_FILENAME)
            assertTrue(IncrementalDownload.start(request(target, source)) { _, _, _, _, _ -> error("Unexpected metadata request") })
            val original = awaitPreview(target)
            (targetDir / perFilename(0, "png")).write { write(png(57)) }
            DownloadManager.startDownload(target, null)
            awaitDownloadState(target, DownloadInfo.STATE_FINISH)
            val finished = awaitPhase(target, IncrementalPhase.TargetFinished)
            assertFalse(finished.targetPaused)
            assertFalse(IncrementalDownload.approve(original, label = null, pauseSources = false))
            assertArrayEquals(png(57), (targetDir / perFilename(0, "png")).withRescueInput { it.readBytes() })
        } finally {
            IncrementalDownload.cancel()
            IncrementalDownload.awaitCompletion()
            DownloadManager.deleteDownload(target.gid, deleteFiles = true)
            DownloadManager.deleteDownload(source.gid, deleteFiles = true)
            selectDownloadFormat(oldFormat)
        }
    }

    @Test
    fun versionCleanupReusesDownloadAndLocalFavoriteRemoval() = runBlocking(Dispatchers.IO) {
        val book = gallery("Local download and favorite", 1)
        val dir = register(book)
        val image = dir / perFilename(0, "png")
        val ref = GalleryVersionRef(book.gid, book.token)
        fun selection() = VersionCleanupTarget(
            ref,
            book,
            VersionDownloadSelection(ref, checkNotNull(DownloadManager.getDownloadInfo(book.gid)), downloadLocation, dir.name),
        )
        try {
            val bytes = png(61)
            image.write { write(bytes) }
            EhDB.putLocalFavorites(book)

            val unstarred = cleanVersion(selection(), VersionFavorites(local = true), VersionCleanupChoice(false, false, true))
            assertEquals(1, unstarred.succeeded.size)
            assertTrue(unstarred.failed.isEmpty())
            assertFalse(EhDB.containLocalFavorites(book.gid))
            assertTrue(DownloadManager.containDownloadInfo(book.gid))
            assertEquals(book.token, EhDB.findGalleryInfo(book.gid)?.token)
            assertTrue(image.exists())

            val originalSelection = selection()
            val retained = cleanVersion(originalSelection, VersionFavorites(), VersionCleanupChoice(true, false, false))
            assertEquals(1, retained.succeeded.size)
            assertTrue(retained.failed.isEmpty())
            assertFalse(DownloadManager.containDownloadInfo(book.gid))
            assertArrayEquals(bytes, image.withRescueInput { it.readBytes() })

            assertTrue(DownloadManager.restoreFromDirectory(downloadLocation, book, dir.name))
            EhDB.putLocalFavorites(book)
            val stale = cleanVersion(originalSelection, VersionFavorites(local = true), VersionCleanupChoice(true, false, false))
            assertTrue(stale.succeeded.isEmpty())
            assertEquals(1, stale.failed.size)
            assertTrue(DownloadManager.containDownloadInfo(book.gid))
            assertTrue(image.exists())

            writeComicInfo(gallery("Unrelated directory", 1).getComicInfo(), dir / COMIC_INFO_FILE)
            val partial = cleanVersion(selection(), VersionFavorites(local = true), VersionCleanupChoice(true, true, false))
            assertEquals(1, partial.succeeded.size)
            assertEquals(1, partial.failed.size)
            assertTrue(image.exists())
            assertFalse(DownloadManager.containDownloadInfo(book.gid))

            writeComicInfo(book.getComicInfo(), dir / COMIC_INFO_FILE)
            assertTrue(DownloadManager.restoreFromDirectory(downloadLocation, book, dir.name))
            val all = cleanVersion(selection(), VersionFavorites(local = true), VersionCleanupChoice(true, true, true))
            assertEquals(3, all.succeeded.size)
            assertTrue(all.failed.isEmpty())
            assertFalse(DownloadManager.containDownloadInfo(book.gid))
            assertFalse(EhDB.containLocalFavorites(book.gid))
            assertFalse(dir.exists())
        } finally {
            if (EhDB.containLocalFavorites(book.gid)) EhDB.removeLocalFavorites(book)
            if (DownloadManager.containDownloadInfo(book.gid)) DownloadManager.deleteDownload(book.gid, deleteFiles = true)
            if (dir.exists()) SystemFileSystem.deleteRecursively(dir)
        }
    }

    private suspend fun awaitDownloadState(book: BaseGalleryInfo, expected: Int) {
        withTimeout(25_000) {
            while (DownloadManager.getDownloadState(book.gid) != expected) delay(30)
        }
    }

    @Test
    fun retriesDiscoveryAndPreviewsAConfirmedZeroMatch() = runBlocking(Dispatchers.IO) {
        val source = gallery("Different fingerprints", 2)
        val target = gallery("Zero matches", 2)
        val sourceDir = register(source)
        val (_, targetDir) = DownloadManager.inspectIncrementalTarget(target, downloadLocation)
        var discoveryCalls = 0
        try {
            (sourceDir / perFilename(0, "png")).write { write(png(91)) }
            SpiderInfo(source.gid, source.token, 2, mutableMapOf(0 to "1111111111", 1 to "2222222222")).write(sourceDir / SpiderQueen.SPIDER_INFO_FILENAME)
            assertTrue(SpiderInfo(target.gid, target.token, 2, mutableMapOf(0 to "3333333333", 1 to "4444444444")).saveToCache())
            val request = IncrementalRequest(target) {
                if (++discoveryCalls == 1) IncrementalDiscovery(issue = IncrementalDiscoveryIssue.Gnd) else discovery(source)
            }
            assertTrue(IncrementalDownload.start(request) { _, _, _, _, _ -> error("Unexpected fingerprint request") })
            val failed = awaitPhase(target, IncrementalPhase.DiscoveryFailed)
            assertEquals(IncrementalDiscoveryIssue.Gnd, failed.discoveryIssue)
            assertTrue(IncrementalDownload.retry(failed))

            val status = awaitPreview(target)
            val preview = checkNotNull(status.preview)
            assertEquals(2, preview.total)
            assertEquals(0, preview.estimate(pauseSources = false).reuse)
            assertEquals(2, preview.estimate(pauseSources = false).download)
            assertFalse(IncrementalDownload.approve(status, label = null, pauseSources = true))
            assertTrue(IncrementalDownload.downloadNormally(status))
            IncrementalDownload.awaitCompletion()
            assertEquals(IncrementalPhase.OrdinaryDownload, IncrementalDownload.state.value?.phase)
            assertEquals(2, discoveryCalls)
            assertFalse(targetDir.exists())
            assertFalse(DownloadManager.containDownloadInfo(target.gid))
        } finally {
            IncrementalDownload.cancel()
            IncrementalDownload.awaitCompletion()
            DownloadManager.deleteDownload(source.gid, deleteFiles = true)
        }
    }

    @Test
    fun missingFingerprintsCanRetryAnalysisWithoutRepeatingDiscovery() = runBlocking(Dispatchers.IO) {
        val source = gallery("Known source", 2)
        val target = gallery("Partial fingerprints", 2)
        val sourceDir = register(source)
        var discoveryCalls = 0
        var metadataCalls = 0
        try {
            (sourceDir / perFilename(0, "png")).write { write(png(92)) }
            SpiderInfo(source.gid, source.token, 2, mutableMapOf(0 to "1111111111", 1 to "2222222222")).write(sourceDir / SpiderQueen.SPIDER_INFO_FILENAME)
            val request = IncrementalRequest(target) {
                discoveryCalls++
                discovery(source)
            }
            assertTrue(
                IncrementalDownload.start(request) { gid, key, _, _, _ ->
                    assertEquals(target.gid, gid)
                    val tokens = mutableMapOf(0 to "3333333333")
                    if (++metadataCalls > 1) tokens[1] = "1111111111"
                    SpiderInfoFetch(SpiderInfo(gid, key, 2, tokens))
                },
            )
            val failed = awaitPhase(target, IncrementalPhase.AnalysisFailed)
            assertFalse(DownloadManager.containDownloadInfo(target.gid))
            assertTrue(IncrementalDownload.retry(failed))
            val status = awaitPreview(target)
            val preview = checkNotNull(status.preview)
            assertEquals(1, preview.planned)
            assertFalse(preview.incompleteAnalysis)
            assertEquals(1, discoveryCalls)
            assertEquals(2, metadataCalls)
        } finally {
            IncrementalDownload.cancel()
            IncrementalDownload.awaitCompletion()
            DownloadManager.deleteDownload(source.gid, deleteFiles = true)
        }
    }

    @Test
    fun missingSourcePagesRequireARevisedPreviewBeforeRegistration() = runBlocking(Dispatchers.IO) {
        val source = gallery("Disappearing images", 5)
        val target = gallery("Revised plan", 5)
        val sourceDir = register(source)
        val (_, targetDir) = DownloadManager.inspectIncrementalTarget(target, downloadLocation)
        try {
            val tokens = (0 until 5).associateWith { "%010x".format(it + 1) }
            for (page in tokens.keys) (sourceDir / perFilename(page, "png")).write { write(png(93 + page)) }
            SpiderInfo(source.gid, source.token, 5, tokens.toMutableMap()).write(sourceDir / SpiderQueen.SPIDER_INFO_FILENAME)
            assertTrue(SpiderInfo(target.gid, target.token, 5, tokens.toMutableMap()).saveToCache())
            assertTrue(IncrementalDownload.start(request(target, source)) { _, _, _, _, _ -> error("Unexpected metadata request") })
            val original = awaitPreview(target)
            assertEquals(5, original.preview?.planned)
            for (page in 2 until 5) (sourceDir / perFilename(page, "png")).delete()

            assertTrue(IncrementalDownload.approve(original, label = null, pauseSources = false))
            val revised = awaitPhase(target, IncrementalPhase.Review, original.decisionId)
            val preview = checkNotNull(revised.preview)
            assertTrue(preview.planChanged)
            assertEquals(2, preview.planned)
            assertEquals(3, preview.estimate(false).download)
            assertFalse(IncrementalDownload.approve(original, label = null, pauseSources = false))

            for (page in 0 until 2) (sourceDir / perFilename(page, "png")).delete()
            assertTrue(IncrementalDownload.approve(revised, label = null, pauseSources = false))
            val noReuse = awaitPhase(target, IncrementalPhase.Review, revised.decisionId)
            assertEquals(0, noReuse.preview?.planned)
            assertEquals(5, noReuse.preview?.estimate(false)?.download)
            assertFalse(DownloadManager.containDownloadInfo(target.gid))
            assertFalse(targetDir.exists())
        } finally {
            IncrementalDownload.cancel()
            IncrementalDownload.awaitCompletion()
            DownloadManager.deleteDownload(source.gid, deleteFiles = true)
        }
    }

    @Test
    fun aSourceEnteringTheQueueRequiresNewPauseConsent() = runBlocking(Dispatchers.IO) {
        val source = gallery("Newly queued", 1)
        val target = gallery("Needs fresh consent", 1)
        val sourceDir = register(source)
        val entry = checkNotNull(DownloadManager.getDownloadInfo(source.gid))
        val previousState = entry.state
        try {
            (sourceDir / perFilename(0, "png")).write { write(png(98)) }
            val token = "1111111111"
            SpiderInfo(source.gid, source.token, 1, mutableMapOf(0 to token)).write(sourceDir / SpiderQueen.SPIDER_INFO_FILENAME)
            assertTrue(SpiderInfo(target.gid, target.token, 1, mutableMapOf(0 to token)).saveToCache())
            assertTrue(IncrementalDownload.start(request(target, source)) { _, _, _, _, _ -> error("Unexpected metadata request") })
            val original = awaitPreview(target)
            assertEquals(1, original.preview?.plannedWithoutPausing)
            // Represent a queue update arriving after the first review was rendered.
            entry.state = DownloadInfo.STATE_WAIT

            assertTrue(IncrementalDownload.approve(original, label = null, pauseSources = true))
            val revised = awaitPhase(target, IncrementalPhase.Review, original.decisionId)
            val preview = checkNotNull(revised.preview)
            assertEquals(setOf(GalleryVersionRef(source.gid, source.token)), preview.sourcesNeedingPause)
            assertEquals(0, preview.plannedWithoutPausing)
            assertEquals(1, preview.planned)
            assertEquals(0, revised.pausedSources)
            assertFalse(IncrementalDownload.approve(original, label = null, pauseSources = true))
            assertFalse(DownloadManager.containDownloadInfo(target.gid))
            assertEquals(DownloadInfo.STATE_WAIT, entry.state)
        } finally {
            IncrementalDownload.cancel()
            IncrementalDownload.awaitCompletion()
            entry.state = previousState
            DownloadManager.deleteDownload(source.gid, deleteFiles = true)
        }
    }

    @Test
    fun allLocalPagesCanBePreviewedWithoutFingerprints() = runBlocking(Dispatchers.IO) {
        val source = gallery("Registered version", 2)
        val target = gallery("All images local", 2)
        register(source)
        val targetDir = register(target)
        try {
            for (page in 0 until target.pages) (targetDir / perFilename(page, "png")).write { write(png(99 + page)) }
            assertTrue(IncrementalDownload.start(request(target, source)) { _, _, _, _, _ -> error("Fixture has no remote fingerprints") })
            val preview = checkNotNull(awaitPreview(target).preview)
            assertEquals(2, preview.existing)
            assertEquals(0, preview.planned)
            assertEquals(0, preview.estimate(false).download)
            assertFalse(preview.incompleteAnalysis)
        } finally {
            IncrementalDownload.cancel()
            IncrementalDownload.awaitCompletion()
            DownloadManager.deleteDownload(target.gid, deleteFiles = true)
            DownloadManager.deleteDownload(source.gid, deleteFiles = true)
        }
    }

    @Test
    fun cancellingPreviewLeavesTheDownloadDirectoryAndRecordsUntouched() = runBlocking(Dispatchers.IO) {
        val source = gallery("Unchanged source", 2)
        val target = gallery("Unregistered preview", 2)
        val root = downloadLocation
        val (_, targetDir) = DownloadManager.inspectIncrementalTarget(target, root)
        val sourceDir = register(source)
        val sourceImage = sourceDir / perFilename(0, "png")
        val bytes = png(71)
        val token = "1212121212"
        val sidecar = sourceDir / SpiderQueen.SPIDER_INFO_FILENAME
        try {
            sourceImage.write { write(bytes) }
            val request = request(target, source)
            assertTrue(
                IncrementalDownload.start(request) { gid, key, _, _, _ ->
                    SpiderInfoFetch(SpiderInfo(gid, key, 2, mutableMapOf(0 to token, 1 to "5555555555")))
                },
            )
            val status = awaitPreview(target)
            val preview = checkNotNull(status.preview)
            assertEquals(2, preview.total)
            assertEquals(0, preview.existing)
            assertEquals(1, preview.planned)
            assertEquals(listOf(source.gid), preview.sources.map { it.ref.gid })
            assertFalse(DownloadManager.containDownloadInfo(target.gid))
            assertFalse(targetDir.exists())
            assertFalse(sidecar.exists())

            IncrementalDownload.cancel(status)
            IncrementalDownload.awaitCompletion()
            assertEquals(IncrementalPhase.Cancelled, IncrementalDownload.state.value?.phase)
            assertFalse(DownloadManager.containDownloadInfo(target.gid))
            assertFalse(targetDir.exists())
            assertFalse(sidecar.exists())
            assertArrayEquals(bytes, sourceImage.withRescueInput { it.readBytes() })
        } finally {
            IncrementalDownload.cancel()
            IncrementalDownload.awaitCompletion()
            DownloadManager.deleteDownload(source.gid, deleteFiles = true)
        }
    }

    @Test
    fun continuingUsesTheCurrentTargetFilesAndCopiesOnlyStillMissingPages() = runBlocking(Dispatchers.IO) {
        val previous = Settings.saveAsCbz.value
        selectDownloadFormat(false)
        val source = gallery("Reusable source", 2)
        val target = gallery("Already resumed target", 2)
        val sourceDir = register(source)
        val targetDir = register(target)
        val original = listOf(png(72), png(73))
        val retained = png(74)
        val tokens = mutableMapOf(0 to "1111111111", 1 to "2222222222")
        try {
            original.forEachIndexed { index, bytes -> (sourceDir / perFilename(index, "png")).write { write(bytes) } }
            SpiderInfo(source.gid, source.token, 2, tokens.toMutableMap()).write(sourceDir / SpiderQueen.SPIDER_INFO_FILENAME)
            assertTrue(SpiderInfo(target.gid, target.token, 2, tokens).saveToCache())
            assertTrue(
                IncrementalDownload.start(
                    request(target, source),
                ) { _, _, _, _, _ -> error("Unexpected network request") },
            )
            val status = awaitPreview(target)
            assertEquals(2, status.preview?.planned)
            val existing = targetDir / perFilename(0, "png")
            existing.write { write(retained) }
            assertTrue(IncrementalDownload.approve(status, label = null, pauseSources = false))
            IncrementalDownload.awaitCompletion()

            val result = checkNotNull(IncrementalDownload.state.value)
            assertEquals(IncrementalPhase.Queued, result.phase)
            assertEquals(1, result.reused)
            assertEquals(0, result.remaining)
            assertArrayEquals(retained, existing.withRescueInput { it.readBytes() })
            assertArrayEquals(original[1], (targetDir / perFilename(1, "png")).withRescueInput { it.readBytes() })
            withTimeout(25_000) {
                while (DownloadManager.getDownloadState(target.gid) != DownloadInfo.STATE_FINISH) delay(100)
            }
            SpiderQueen.awaitRetired(target.gid)
        } finally {
            IncrementalDownload.cancel()
            IncrementalDownload.awaitCompletion()
            DownloadManager.deleteDownload(source.gid, deleteFiles = true)
            DownloadManager.deleteDownload(target.gid, deleteFiles = true)
            selectDownloadFormat(previous)
        }
    }

    @Test
    fun reusesLooseTemporarySparseArchiveAndCacheForBothTargetFormats() = runBlocking(Dispatchers.IO) {
        val previous = Settings.saveAsCbz.value
        val loose = gallery("Loose and incomplete")
        val archive = gallery("Historic sparse CBZ")
        val targets = listOf(gallery("Target loose"), gallery("Target CBZ"))
        val looseDir = register(loose)
        val archiveDir = register(archive)
        val targetDirs = targets.map { register(it) }
        val temporary = checkNotNull(loose.tempDownloadDir).toFile().apply { check(mkdirs()) }
        val files = listOf(png(1), png(2), png(3), png(4))
        val keep = png(77)
        val a = "1111111111"
        val b = "2222222222"
        val c = "3333333333"
        val d = "4444444444"
        val preserved = "5555555555"
        val sparse = archiveDir.toFile().resolve("${archive.gid}.cbz")
        try {
            looseDir.toFile().resolve(perFilename(2, "png")).writeBytes(files[0])
            temporary.resolve(perFilename(5, "png")).writeBytes(files[1])
            // The unusable loose candidate must fall through to the archived candidate.
            looseDir.toFile().resolve(perFilename(3, "png")).writeBytes(byteArrayOf(1, 2))
            assertTrue(
                imageCache.edit(getImageKey(loose.gid, 4)) {
                    metadata.toFile().writeText("png")
                    data.toFile().writeBytes(files[3])
                },
            )
            SpiderInfo(loose.gid, loose.token, 6, mutableMapOf(2 to a, 5 to b, 3 to c, 4 to d)).write(looseDir / SpiderQueen.SPIDER_INFO_FILENAME)
            ZipOutputStream(sparse.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry(perFilename(4, "png")))
                zip.write(files[2])
                zip.closeEntry()
            }
            val originalZip = sparse.readBytes()
            val records = listOf(loose, archive).map { DownloadManager.getDownloadInfo(it.gid) }
            for ((idx, target) in targets.withIndex()) {
                val asCbz = idx == 1
                selectDownloadFormat(asCbz)
                val dir = targetDirs[idx]
                dir.toFile().resolve(perFilename(0, "png")).writeBytes(keep)
                val desired = mutableMapOf(0 to preserved, 1 to c, 2 to a, 3 to d, 4 to b, 5 to a)
                assertTrue(SpiderInfo(target.gid, target.token, 6, desired).saveToCache())
                val request = request(target, loose, archive)
                assertTrue(
                    IncrementalDownload.start(request) { gid, token, _, _, _ ->
                        assertEquals(archive.gid, gid)
                        SpiderInfoFetch(SpiderInfo(gid, token, 6, mutableMapOf(4 to c)))
                    },
                )
                approvePreview(target)
                IncrementalDownload.awaitCompletion()
                val result = IncrementalDownload.state.value
                assertEquals(IncrementalPhase.Queued, result?.phase)
                assertEquals(5, result?.reused)
                assertEquals(0, result?.remaining)
                withTimeout(25_000) {
                    while (DownloadManager.getDownloadState(target.gid) != DownloadInfo.STATE_FINISH) delay(100)
                }
                SpiderQueen.awaitRetired(target.gid)
                val expected = listOf(keep, files[2], files[0], files[3], files[1], files[0])
                if (asCbz) {
                    ZipFile(dir.toFile().resolve("${target.gid}.cbz")).use { zip ->
                        expected.forEachIndexed { page, bytes ->
                            assertArrayEquals(bytes, zip.getInputStream(zip.getEntry(perFilename(page, "png"))).use { it.readBytes() })
                        }
                    }
                } else {
                    expected.forEachIndexed { page, bytes -> assertArrayEquals(bytes, dir.toFile().resolve(perFilename(page, "png")).readBytes()) }
                }
                assertEquals(desired, readCompatFromPath(dir / SpiderQueen.SPIDER_INFO_FILENAME)?.pTokenMap)
            }
            assertNotNull(readCompatFromPath(archiveDir / SpiderQueen.SPIDER_INFO_FILENAME))
            assertArrayEquals(originalZip, sparse.readBytes())
            assertArrayEquals(files[1], temporary.resolve(perFilename(5, "png")).readBytes())
            assertEquals(records, listOf(loose, archive).map { DownloadManager.getDownloadInfo(it.gid) })
        } finally {
            IncrementalDownload.cancel()
            IncrementalDownload.awaitCompletion()
            for (book in listOf(loose, archive) + targets) {
                DownloadManager.deleteDownload(book.gid, deleteFiles = true)
            }
            imageCache.remove(getImageKey(loose.gid, 4))
            selectDownloadFormat(previous)
        }
    }

    @Test
    fun reusesNativeCbzOnlySourceOnDisk() = runBlocking(Dispatchers.IO) {
        verifyNativeCbzReuse(pipeSource = false)
    }

    @Test
    fun reusesNativeCbzOnlySourceThroughSafPipe() = runBlocking(Dispatchers.IO) {
        verifyNativeCbzReuse(pipeSource = true)
    }

    private suspend fun verifyNativeCbzReuse(pipeSource: Boolean) {
        val previousLocation = downloadLocation
        val previousFormat = Settings.saveAsCbz.value
        val resolver = appCtx.contentResolver
        val authority = Uri.parse("content://${SpiderInfoTestProvider.AUTHORITY}")
        val book = gallery("Native CBZ with sparse original page numbers")
        val targets = listOf(gallery("Loose output", 3), gallery("CBZ output", 3))
        val red = png(0xff3300)
        val blue = png(0x0033ff)
        val a = "1111111111"
        val b = "2222222222"
        try {
            if (pipeSource) {
                resolver.call(authority, "reset", null, null)
                val tree = DocumentsContract.buildTreeDocumentUri(SpiderInfoTestProvider.AUTHORITY, "root")
                val safRoot = DocumentsContract.buildDocumentUriUsingTree(tree, "root").toOkioPath()
                selectDownloadRoot(safRoot)
                assertFalse(downloadLocation.isAbsolute)
            }
            val sourceDir = register(book)
            val archive = sourceDir / "${book.gid}.cbz"
            writeNativeCbz(archive, perFilename(1, "png") to red, perFilename(4, "png") to blue)
            SpiderInfo(book.gid, book.token, book.pages, mutableMapOf(1 to a, 4 to b)).write(sourceDir / SpiderQueen.SPIDER_INFO_FILENAME)
            val original = archive.withRescueInput { it.readBytes() }
            assertEquals(8, original[6].toInt() and 8) // Data descriptor
            assertEquals(0, original[8].toInt()) // STORED
            assertEquals(setOf(archive.name, COMIC_INFO_FILE, SpiderQueen.SPIDER_INFO_FILENAME), SystemFileSystem.list(sourceDir).map { it.name }.toSet())
            assertFalse(checkNotNull(book.tempDownloadDir).exists())
            for (page in 0 until book.pages) {
                imageCache.remove(getImageKey(book.gid, page))
                assertFalse(hasIncrementalCachedPage(book.gid, page))
            }
            if (pipeSource) {
                resolver.call(authority, "pipeDocument", DocumentsContract.getDocumentId(archive.toUri()), null)
                archive.openFileDescriptor("r").use { assertEquals(-1L, it.statSize) }
            }

            for ((index, target) in targets.withIndex()) {
                val asCbz = index == 1
                selectDownloadFormat(asCbz)
                val dir = register(target)
                val tokens = mutableMapOf(0 to b, 1 to a, 2 to a)
                assertTrue(SpiderInfo(target.gid, target.token, target.pages, tokens).saveToCache())
                val request = request(target, book)
                assertTrue(IncrementalDownload.start(request) { _, _, _, _, _ -> throw AssertionError("The fixture already has all available pTokens") })
                approvePreview(target)
                IncrementalDownload.awaitCompletion()
                val state = IncrementalDownload.state.value
                assertEquals(IncrementalPhase.Queued, state?.phase)
                assertEquals(3, state?.reused)
                assertEquals(0, state?.remaining)

                // With network disabled, download can finish only by skipping the copied pages.
                withTimeout(25_000) {
                    while (DownloadManager.getDownloadState(target.gid) != DownloadInfo.STATE_FINISH) delay(100)
                }
                SpiderQueen.awaitRetired(target.gid)
                val expected = listOf(blue, red, red)
                if (asCbz) {
                    verifyNativeTargetCbz(dir / "${target.gid}.cbz", expected)
                } else {
                    expected.forEachIndexed { page, bytes ->
                        assertArrayEquals(bytes, (dir / perFilename(page, "png")).withRescueInput { it.readBytes() })
                    }
                }
                assertEquals(tokens, readCompatFromPath(dir / SpiderQueen.SPIDER_INFO_FILENAME)?.pTokenMap)
                assertArrayEquals(original, archive.withRescueInput { it.readBytes() })
            }
        } finally {
            IncrementalDownload.cancel()
            IncrementalDownload.awaitCompletion()
            for (gallery in listOf(book) + targets) {
                DownloadManager.deleteDownload(gallery.gid, deleteFiles = true)
            }
            selectDownloadFormat(previousFormat)
            if (pipeSource) {
                selectDownloadRoot(previousLocation)
                resolver.call(authority, "reset", null, null)
            }
        }
    }

    private suspend fun selectDownloadRoot(root: Path) {
        downloadLocation = root
        withTimeout(10_000) {
            while (downloadLocation != root) delay(25)
        }
    }

    private fun writeNativeCbz(archive: Path, vararg pages: Pair<String, ByteArray>) {
        val sources = pages.map { (_, bytes) ->
            File.createTempFile("native-cbz-source-", ".png", appCtx.cacheDir).apply { writeBytes(bytes) }
        }
        try {
            val descriptors = sources.map { ParcelFileDescriptor.open(it, ParcelFileDescriptor.MODE_READ_ONLY) }
            try {
                archive.openFileDescriptor("wt").use { output ->
                    archiveFdBatch(
                        descriptors.map { it.fd }.toIntArray(),
                        pages.map { it.first }.toTypedArray(),
                        output.fd,
                        pages.size,
                        LongArray((pages.size + 1) * 2),
                    )
                }
            } finally {
                descriptors.forEach { it.close() }
            }
        } finally {
            sources.forEach { it.delete() }
        }
    }

    private fun verifyNativeTargetCbz(archive: Path, expected: List<ByteArray>) {
        // Validate the reader output independently with Java ZipFile against a tiny fixture.
        val local = File.createTempFile("native-cbz-target-", ".cbz", appCtx.cacheDir)
        try {
            archive.withRescueInput { input -> local.outputStream().use { input.copyTo(it) } }
            ZipFile(local).use { zip ->
                expected.forEachIndexed { page, bytes ->
                    val entry = requireNotNull(zip.getEntry(perFilename(page, "png")))
                    assertArrayEquals(bytes, zip.getInputStream(entry).use { it.readBytes() })
                }
            }
        } finally {
            local.delete()
        }
    }

    @Test
    fun retains650PhysicalRescuePagesWhileTheServerTotalRemains600() = runBlocking(Dispatchers.IO) {
        val book = gallery("Higher offline bound", 600)
        val dir = register(book)
        val meta = dir / SpiderQueen.SPIDER_INFO_FILENAME
        try {
            SpiderInfo(book.gid, book.token, 600, mutableMapOf(0 to "1111111111")).write(meta)
            val last = png(9)
            dir.toFile().resolve(perFilename(649, "png")).writeBytes(last)
            val reader = SpiderQueen.obtainSpiderQueen(book, SpiderQueen.MODE_READ)
            try {
                reader.awaitReady()
                assertEquals(650, reader.size)
                assertTrue(reader.isOfflinePage(649))
                assertFalse(reader.isOfflinePage(599))
                reader.spiderDen.getImageSource(649, localOnly = true).use { assertArrayEquals(last, it.source.toFile().readBytes()) }
            } finally {
                SpiderQueen.releaseSpiderQueen(reader, SpiderQueen.MODE_READ)
                withTimeout(20_000) { reader.coroutineContext.job.join() }
            }
            assertEquals(600, readCompatFromPath(meta)?.authoritativePages)
            assertEquals(600, readFromCache(book.gid)?.authoritativePages)
        } finally {
            DownloadManager.deleteDownload(book.gid, deleteFiles = true)
        }
    }

    @Test
    fun retriesAnInterruptedSafPreparationAndKeepsCommittedPages() = runBlocking(Dispatchers.IO) {
        val previousRoot = downloadLocation
        val previousFormat = Settings.saveAsCbz.value
        val resolver = appCtx.contentResolver
        val authority = Uri.parse("content://${SpiderInfoTestProvider.AUTHORITY}")
        val tree = DocumentsContract.buildTreeDocumentUri(SpiderInfoTestProvider.AUTHORITY, "root")
        val root = DocumentsContract.buildDocumentUriUsingTree(tree, "root").toOkioPath()
        val source = gallery("Native archive", 5)
        val target = gallery("Interrupted target", 5)
        val archived = List(5) { png(it + 1) }
        val preserved = png(97)
        val tokens = (0 until target.pages).associateWith { "%010x".format(it + 1) }.toMutableMap()
        resolver.call(authority, "reset", null, null)
        selectDownloadRoot(root)
        try {
            selectDownloadFormat(false)
            val sourceDir = register(source)
            val archive = sourceDir / "${source.gid}.cbz"
            writeNativeCbz(archive, *archived.mapIndexed { page, bytes -> perFilename(page, "png") to bytes }.toTypedArray())
            SpiderInfo(source.gid, source.token, source.pages, tokens.toMutableMap()).write(sourceDir / SpiderQueen.SPIDER_INFO_FILENAME)
            val originalArchive = archive.withRescueInput { it.readBytes() }
            resolver.call(authority, "pipeDocument", DocumentsContract.getDocumentId(archive.toUri()), null)
            val dir = register(target)
            fun page(index: Int) = dir / perFilename(index, "png")
            fun marker(index: Int) = dir / rescueMarkerName(page(index).name)
            fun stage(index: Int) = dir / ".${page(index).name}.${UUID.randomUUID()}.tmp"
            fun journal(index: Int, bytes: ByteArray, temporary: Path) {
                val fingerprint = bytes.inputStream().use { readRescueBytes(it) }
                marker(index).write { write("1\n${page(index).name}\n${fingerprint.size}\n${fingerprint.crc}\n${temporary.name}".encodeToByteArray()) }
            }
            page(0).write { write(preserved) }
            page(1).write { write(byteArrayOf(1, 2)) }
            marker(1).write { write(page(1).name.encodeToByteArray()) }
            val orphan = stage(2)
            orphan.write { write(byteArrayOf(1)) }
            marker(2).write {}
            page(3).write { write(preserved) }
            journal(3, preserved, stage(3))
            val verifiedStage = stage(4)
            verifiedStage.write { write(preserved) }
            page(4).write { write(byteArrayOf(1)) }
            journal(4, preserved, verifiedStage)
            assertTrue(SpiderInfo(target.gid, target.token, target.pages, tokens.toMutableMap()).saveToCache())
            val request = request(target, source)
            assertTrue(IncrementalDownload.start(request) { _, _, _, _, _ -> error("Unexpected metadata fetch") })
            approvePreview(target)
            IncrementalDownload.awaitCompletion()
            val result = checkNotNull(IncrementalDownload.state.value)
            assertEquals(IncrementalPhase.Queued, result.phase)
            assertEquals(2, result.reused)
            assertEquals(0, result.remaining)
            withTimeout(25_000) {
                while (DownloadManager.getDownloadState(target.gid) != DownloadInfo.STATE_FINISH) delay(100)
            }
            SpiderQueen.awaitRetired(target.gid)
            val expected = listOf(preserved, archived[1], archived[2], preserved, preserved)
            expected.forEachIndexed { index, bytes ->
                assertArrayEquals(bytes, page(index).withRescueInput { it.readBytes() })
                assertFalse(marker(index).exists())
            }
            assertFalse(orphan.exists())
            assertFalse(verifiedStage.exists())
            assertArrayEquals(originalArchive, archive.withRescueInput { it.readBytes() })
        } finally {
            IncrementalDownload.cancel()
            IncrementalDownload.awaitCompletion()
            for (item in listOf(source, target)) DownloadManager.deleteDownload(item.gid, deleteFiles = true)
            selectDownloadRoot(previousRoot)
            selectDownloadFormat(previousFormat)
            resolver.call(authority, "reset", null, null)
        }
    }

    @Test
    fun theOrdinaryDownloaderCanReplaceARecognizedInterruptedPage() = runBlocking(Dispatchers.IO) {
        val previousFormat = Settings.saveAsCbz.value
        val book = gallery("Ordinary retry", 3)
        val directory = register(book)
        val bytes = png(55)
        val retained = png(80)
        val page = directory / perFilename(1, "png")
        val marker = directory / rescueMarkerName(page.name)
        val unknownPage = directory / perFilename(2, "png")
        val unknownMarker = directory / rescueMarkerName(unknownPage.name)
        try {
            selectDownloadFormat(false)
            (directory / perFilename(0, "png")).write { write(retained) }
            page.write { write(byteArrayOf(1, 2)) }
            marker.write { write(page.name.encodeToByteArray()) }
            unknownPage.write { write(retained) }
            unknownMarker.write { write("An unrelated file".encodeToByteArray()) }
            val den = SpiderDen(book, directory)
            den.setMode(SpiderQueen.MODE_DOWNLOAD)
            assertTrue(0 in den)
            assertFalse(1 in den)
            assertTrue(den.saveResponseMeta(1, "png") { it.write { write(bytes) } })
            assertTrue(1 in den)
            assertArrayEquals(bytes, page.withRescueInput { it.readBytes() })
            assertFalse(marker.exists())
            assertArrayEquals(retained, (directory / perFilename(0, "png")).withRescueInput { it.readBytes() })
            assertArrayEquals(retained, unknownPage.withRescueInput { it.readBytes() })
            assertTrue(unknownMarker.exists())
        } finally {
            selectDownloadFormat(previousFormat)
            DownloadManager.deleteDownload(book.gid, deleteFiles = true)
        }
    }

    @Test
    fun physicalPublicationProtectsAFileThatAppearsAfterStaging() {
        val parent = checkNotNull(appCtx.getExternalFilesDir(null)).resolve("publish-race-${System.nanoTime()}").apply { check(mkdirs()) }
        val page = parent.resolve(perFilename(0, "png")).toOkioPath()
        val original = png(11)
        val incoming = png(12)
        try {
            val published = runCatching {
                incoming.inputStream().use {
                    commitLocalPage(it, page, "png", checkpoint = {}, beforePublish = { page.toFile().writeBytes(original) }, downloadPage = true)
                }
            }.getOrDefault(false)
            assertFalse(published)
            assertArrayEquals(original, page.toFile().readBytes())
            assertEquals(listOf(page.name), checkNotNull(parent.list()).toList())
        } finally {
            parent.deleteRecursively()
        }
    }

    @Test
    fun copiesToSafAndPreservesCommittedDataOnCancellation() {
        val tree = DocumentsContract.buildTreeDocumentUri(SpiderInfoTestProvider.AUTHORITY, "root")
        val root = DocumentsContract.buildDocumentUriUsingTree(tree, "root").toOkioPath()
        val authority = Uri.parse("content://${SpiderInfoTestProvider.AUTHORITY}")
        val resolver = appCtx.contentResolver
        val first = root / "00000001.png"
        val second = root / "00000002.png"
        val bytes = png(55)
        resolver.call(authority, "reset", null, null)
        try {
            bytes.inputStream().use { commitLocalPage(it, first, "png", checkpoint = {}, downloadPage = true) }
            assertThrows(CancellationException::class.java) {
                bytes.inputStream().use {
                    commitLocalPage(it, second, "png", checkpoint = {}, beforePublish = { throw CancellationException() }, downloadPage = true)
                }
            }
            assertArrayEquals(bytes, first.withRescueInput { it.readBytes() })
            assertFalse(second.exists())
        } finally {
            resolver.call(authority, "reset", null, null)
        }
    }
}
