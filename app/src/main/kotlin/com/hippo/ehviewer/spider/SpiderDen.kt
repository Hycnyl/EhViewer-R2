/*
 * Copyright 2016 Hippo Seven
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.hippo.ehviewer.spider

import android.os.ParcelFileDescriptor
import android.webkit.MimeTypeMap
import arrow.fx.coroutines.autoCloseable
import arrow.fx.coroutines.closeable
import arrow.fx.coroutines.parMap
import arrow.fx.coroutines.resourceScope
import com.ehviewer.core.database.model.DownloadArtist
import com.ehviewer.core.files.SystemFileSystem
import com.ehviewer.core.files.delete
import com.ehviewer.core.files.exists
import com.ehviewer.core.files.find
import com.ehviewer.core.files.isDirectory
import com.ehviewer.core.files.list
import com.ehviewer.core.files.mkdirs
import com.ehviewer.core.files.moveTo
import com.ehviewer.core.files.openFileDescriptor
import com.ehviewer.core.files.sendTo
import com.ehviewer.core.model.GalleryDetail
import com.ehviewer.core.model.GalleryInfo
import com.ehviewer.core.util.logcat
import com.ehviewer.core.util.withIOContext
import com.hippo.ehviewer.EhApplication.Companion.imageCache as sCache
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.client.EhEngine
import com.hippo.ehviewer.client.EhUtils.getSuitableTitle
import com.hippo.ehviewer.client.ehRequest
import com.hippo.ehviewer.client.getImageKey
import com.hippo.ehviewer.coil.read
import com.hippo.ehviewer.coil.suspendEdit
import com.hippo.ehviewer.download.DownloadManager
import com.hippo.ehviewer.download.downloadLocation
import com.hippo.ehviewer.download.tempDownloadDir
import com.hippo.ehviewer.image.PathSource
import com.hippo.ehviewer.jni.archiveFdBatch
import com.hippo.ehviewer.util.FileUtils
import com.hippo.ehviewer.util.copyTo
import com.hippo.ehviewer.util.sha1
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.request
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import moe.tarsin.coroutines.runSuspendCatching
import okio.Path

class SpiderDen(val info: GalleryInfo) {
    private val gid = info.gid

    @Volatile
    var downloadDir: Path? = null
        private set

    private var tempDownloadDir: Path? = null
    private var saveAsCbz = Settings.saveAsCbz.value
    private val archiveName = "$gid.cbz"

    private val lock = ReentrantReadWriteLock()
    private val pageCopyLock = ReentrantReadWriteLock()

    // Search in both directories to maintain compatibility
    private val fileCache by lazy {
        listOfNotNull(downloadDir, tempDownloadDir).flatMap { dir ->
            val files = dir.list()
            val names = files.map { it.name }.toSet()
            files.filterNot { rescueMarkerName(it.name) in names }
        }.associateBy { it }.toMutableMap()
    }

    private val imageDir
        get() = tempDownloadDir.takeIf { saveAsCbz } ?: downloadDir

    constructor(info: GalleryInfo, dirname: String) : this(info, downloadLocation / dirname)

    internal constructor(info: GalleryInfo, directory: Path) : this(info) {
        downloadDir = directory
    }

    @Volatile
    @SpiderQueen.Mode
    var mode = SpiderQueen.MODE_READ
        private set

    suspend fun setMode(value: Int) {
        if (value == SpiderQueen.MODE_DOWNLOAD) {
            // Latch the preference at the start of a download.
            saveAsCbz = Settings.saveAsCbz.value
            if (downloadDir?.isDirectory != true) {
                downloadDir = getGalleryDownloadDir(info).apply { mkdirs() }
            }
            if (saveAsCbz && tempDownloadDir?.isDirectory != true) {
                tempDownloadDir = info.tempDownloadDir!!.apply { mkdirs() }
            }
            val context = currentCoroutineContext()
            pageCopyLock.write {
                val restored = listOfNotNull(downloadDir, tempDownloadDir).distinct().flatMap {
                    recoverDownloadPageCopies(it, context::ensureActive)
                }
                if (restored.isNotEmpty()) lock.write { restored.forEach { fileCache[it] = it } }
            }
        }
        mode = value
    }

    private fun containInCache(index: Int): Boolean {
        val key = getImageKey(gid, index)
        return sCache.read(key) {} != null
    }

    private fun findImageFile(index: Int, temp: Boolean = false, directory: Path? = null) = lock.read {
        val head = perFilename(index)
        fileCache.values.firstOrNull { file ->
            file.name.startsWith(head) && temp == file.name.endsWith(TEMP_SUFFIX) &&
                (directory == null || file.parent == directory) &&
                (file.parent!! / rescueMarkerName(file.name)).exists().not() && (temp || isReadablePage(file))
        }
    }

    private fun isReadablePage(file: Path) = runCatching {
        file.withRescueInput { it.read() >= 0 }
    }.getOrDefault(false)

    private fun ensureImageInDownloadDir(index: Int): Boolean {
        val target = imageDir ?: return false
        if (findImageFile(index, directory = target) != null) return true
        val existing = findImageFile(index)
        if (existing != null) {
            val destination = target / existing.name
            val copied = runSuspendCatching {
                publishLocalDownloadPage(existing, destination).also { saved ->
                    if (saved) lock.write { fileCache[destination] = destination }
                }
            }.onFailure { logcat(it) }.getOrDefault(false)
            if (copied) return true
        }
        return copyFromCacheToDownloadDir(index)
    }

    private fun containInDownloadDir(index: Int): Boolean = findImageFile(index) != null

    private fun copyFromCacheToDownloadDir(index: Int): Boolean {
        val dir = imageDir ?: return false
        val key = getImageKey(gid, index)
        return runCatching {
            sCache.read(key) {
                val extension = metadata.toFile().readText()
                val file = dir.findDownloadFileForIndex(index, extension)
                publishLocalDownloadPage(data, file)
            } == true
        }.onFailure {
            logcat(it)
        }.getOrDefault(false)
    }

    private fun publishLocalDownloadPage(source: Path, destination: Path, checkpoint: () -> Unit = {}): Boolean = pageCopyLock.read {
        val marker = destination.parent!! / rescueMarkerName(destination.name)
        if (destination.exists() && !marker.exists()) return@read isReadablePage(destination)
        source.withRescueInput { commitLocalPage(it, destination, checkpoint = checkpoint, downloadPage = true) }
    }

    internal fun hasLocalReadingPage(index: Int) = containInCache(index) || containInDownloadDir(index)

    internal fun localReadingPageCount(serverPages: Int): Int = lock.read {
        if (downloadDir == null && tempDownloadDir == null) return@read serverPages
        fileCache.values.asSequence().mapNotNull { file ->
            val page = parseRescuePageName(file.name) ?: return@mapNotNull null
            (page.index + 1).takeIf { it > serverPages && isReadablePage(file) }
        }.maxOrNull() ?: serverPages
    }

    operator fun contains(index: Int): Boolean = when (mode) {
        SpiderQueen.MODE_READ -> hasLocalReadingPage(index)
        SpiderQueen.MODE_DOWNLOAD -> {
            ensureImageInDownloadDir(index)
        }
        else -> {
            false
        }
    }

    private fun removeFromCache(index: Int): Boolean {
        val key = getImageKey(gid, index)
        return sCache.remove(key)
    }

    private fun removeTempFile(index: Int) = findImageFile(index, temp = true)?.let { file ->
        file.delete()
        lock.write { fileCache.remove(file) }
    }

    fun removeIntermediateFiles(index: Int) {
        removeFromCache(index)
        removeTempFile(index)
    }

    private fun Path.findDownloadFileForIndex(index: Int, extension: String) = with(lock) {
        val name = perFilename(index, extension)
        val file = resolve(name)
        read { fileCache[file] } ?: file.also { write { fileCache[file] = it } }
    }

    suspend fun makeHttpCallAndSaveImage(
        index: Int,
        url: String,
        referer: String?,
        notifyProgress: (Long, Long, Int) -> Unit,
    ) = timeoutBySpeed(
        url,
        { ehRequest(url, referer, builder = it) },
        notifyProgress,
        { resp -> check(saveFromHttpResponse(index, resp)) },
    )

    internal suspend fun saveResponseMeta(
        index: Int,
        ext: String,
        fops: suspend (Path) -> Unit,
    ): Boolean {
        imageDir?.run {
            val tempFile = findDownloadFileForIndex(index, "$ext$TEMP_SUFFIX")
            fops(tempFile)
            val file = resolve(tempFile.name.removeSuffix(TEMP_SUFFIX))
            if ((this / rescueMarkerName(file.name)).exists()) {
                val context = currentCoroutineContext()
                check(publishLocalDownloadPage(tempFile, file, context::ensureActive)) { "Cannot recover incomplete download page: $file" }
                tempFile.delete()
            } else {
                file.delete()
                lock.write { fileCache.remove(file) }
                tempFile moveTo file
            }
            lock.write {
                fileCache.remove(tempFile)
                fileCache[file] = file
            }
            return mode != SpiderQueen.MODE_DOWNLOAD || ensureImageInDownloadDir(index)
        }

        // Read Mode, allow save to cache
        if (mode == SpiderQueen.MODE_READ) {
            val key = getImageKey(gid, index)
            val saved = sCache.suspendEdit(key) {
                metadata.toFile().writeText(ext)
                fops(data)
            }
            return saved && (mode != SpiderQueen.MODE_DOWNLOAD || ensureImageInDownloadDir(index))
        }
        return false
    }

    private suspend fun saveFromHttpResponse(index: Int, response: HttpResponse): Boolean {
        val url = response.request.url.toString()
        val extension = MimeTypeMap.getFileExtensionFromUrl(url).ifEmpty { "jpg" }
        return saveResponseMeta(index, extension) { outFile ->
            response.bodyAsChannel().copyTo(outFile)
            FileHashRegex.find(url)?.let {
                val expected = it.groupValues[1]
                val actual = outFile.sha1()
                check(expected == actual) { "File hash mismatch: expected $expected, but got $actual\nURL: $url" }
            }
        }
    }

    fun saveToPath(index: Int, file: Path): Boolean {
        val key = getImageKey(gid, index)

        // Read from diskCache first
        sCache.read(key) {
            runCatching {
                data sendTo file
                return true
            }.onFailure {
                logcat(it)
                return false
            }
        }

        // Read from download dir
        runCatching {
            requireNotNull(findImageFile(index)) sendTo file
        }.onFailure {
            logcat(it)
            return false
        }.onSuccess {
            return true
        }
        return false
    }

    fun getExtension(index: Int): String? {
        val key = getImageKey(gid, index)
        return sCache.read(key) { metadata.toFile().readText() }
            ?: findImageFile(index)?.name.let { FileUtils.getExtensionFromFilename(it) }
    }

    fun getImageSource(index: Int, localOnly: Boolean = false): PathSource {
        if (mode == SpiderQueen.MODE_READ || localOnly) {
            val key = getImageKey(gid, index)
            val snapshot = sCache.openSnapshot(key)
            if (snapshot != null) {
                return object : PathSource, AutoCloseable by snapshot {
                    override val source = snapshot.data
                    override val type by lazy {
                        snapshot.metadata.toFile().readText()
                    }
                }
            }
        }
        val inDownload = mode == SpiderQueen.MODE_DOWNLOAD && !localOnly
        if (inDownload) check(ensureImageInDownloadDir(index)) { "Source $index is not available in the download target" }
        val source = requireNotNull(findImageFile(index, directory = imageDir.takeIf { inDownload })) { "Source $index not found!" }
        return localImageSource(source)
    }

    private fun localImageSource(file: Path): PathSource = object : PathSource {
        override val source = file
        override val type by lazy { FileUtils.getExtensionFromFilename(file.name)!! }

        override fun close() = Unit
    }

    private data class CommittedArchive(val file: Path, val fingerprint: RescueFingerprint, val pages: Map<Path, RescueFingerprint>)
    private var committedArchive: CommittedArchive? = null

    suspend fun archive(pageCount: Int): Boolean {
        if (!saveAsCbz || mode != SpiderQueen.MODE_DOWNLOAD) return false
        return runSuspendCatching {
            val dir = checkNotNull(downloadDir)
            val destination = dir / archiveName
            val context = currentCoroutineContext()
            val checkpoint = { context.ensureActive() }
            val staging = prepareDownloadArchive(destination)
            try {
                val pageDir = checkNotNull(imageDir)
                // Each page, ComicInfo.xml, then the complete ZIP.
                val measurements = LongArray((pageCount + 2) * 2)
                val sources = archiveTo(staging, pageCount, measurements) { index ->
                    localImageSource(checkNotNull(findImageFile(index, directory = pageDir)))
                }
                fun fingerprint(index: Int) = RescueFingerprint(measurements[index * 2], measurements[index * 2 + 1])
                val expected = fingerprint(pageCount + 1)
                publishDownloadArchive(staging, destination, expected, checkpoint)
                committedArchive = CommittedArchive(destination, expected, sources.indices.associate { sources[it] to fingerprint(it) })
            } finally {
                runCatching { SystemFileSystem.delete(staging) }.onFailure { logcat(it) }
            }
        }.onFailure { logcat(it) }.isFailure
    }

    // This queen has released its readers. Delete only the loose files it actually archived.
    fun postArchive(): Boolean {
        val committed = committedArchive ?: return false
        if (committed.file.parent!!.completedArchive(committed.file.name) == null) return false
        if (runCatching { committed.file.withRescueInput { readRescueBytes(it) } }.getOrNull() != committed.fingerprint) return false
        for ((source, expected) in committed.pages) {
            if (source.parent != committed.file.parent && source.parent != tempDownloadDir) continue
            runCatching {
                if (source.withRescueInput { readRescueBytes(it) } == expected) SystemFileSystem.delete(source)
            }.onFailure { logcat(it) }
        }
        // The temporary download directory is a physical app directory. File.delete only removes an empty directory.
        tempDownloadDir?.toFile()?.delete()
        return true
    }

    suspend fun exportAsCbz(file: Path) {
        val existing = downloadDir!!.completedArchive(archiveName)
        if (existing != null) existing sendTo file else archiveTo(file)
    }

    private suspend fun archiveTo(
        file: Path,
        pageCount: Int? = null,
        measurements: LongArray? = null,
        sourceFor: (Int) -> PathSource = { getImageSource(it) },
    ): List<Path> = resourceScope {
        val comicInfo = closeable {
            val f = downloadDir!! / COMIC_INFO_FILE
            if (!f.exists()) {
                writeComicInfo()
            } else if (info.pages == 0) {
                info.pages = readComicInfo(f)!!.pageCount
            }
            f.openFileDescriptor("r")
        }
        val pages = pageCount ?: info.pages
        check(pages > 0)
        val sources = (0 until pages).parMap { idx ->
            val image = autoCloseable { sourceFor(idx) }
            Triple(closeable { image.source.openFileDescriptor("r") }.fd, perFilename(idx, image.type), image.source)
        }
        val descriptors = sources.map { it.first } + comicInfo.fd
        val names = sources.map { it.second } + COMIC_INFO_FILE
        val arcFd = closeable { file.openFileDescriptor("wt") }
        archiveFdBatch(descriptors.toIntArray(), names.toTypedArray(), arcFd.fd, names.size, measurements)
        if (measurements != null && file.isAbsolute) arcFd.fileDescriptor.sync()
        sources.map { it.third }
    }

    suspend fun initDownloadDirIfExist() {
        downloadDir = getGalleryDownloadDir(info).takeIf { it.isDirectory }
        tempDownloadDir = info.tempDownloadDir?.takeIf { it.isDirectory }
    }

    suspend fun initDownloadDir() {
        downloadDir = getGalleryDownloadDir(info).apply { mkdirs() }
    }

    suspend fun writeComicInfo(fetchMetadata: Boolean = true) {
        downloadDir?.run {
            resolve(COMIC_INFO_FILE).also {
                if (info !is GalleryDetail && fetchMetadata) {
                    EhEngine.fillGalleryListByApi(listOf(info))
                }
                info.getComicInfo().apply {
                    writeComicInfo(this, it)
                    DownloadManager.getDownloadInfo(gid)?.let { downloadInfo ->
                        downloadInfo.artistInfoList = DownloadArtist.from(gid, penciller.orEmpty())
                        EhDB.putDownloadArtist(gid, downloadInfo.artistInfoList)
                    }
                }
            }
        }
    }
}

private const val TEMP_SUFFIX = ".tmp"
private val FileHashRegex = Regex("/h/([0-9a-f]{40})")

fun perFilename(index: Int, extension: String = ""): String = "%08d.%s".format(index + 1, extension)

suspend fun GalleryInfo.downloadDirname(): String {
    var dirname = EhDB.getDownloadDirname(gid)
    if (dirname == null) {
        val title = getSuitableTitle(this)
        dirname = FileUtils.sanitizeFilename("$gid-$title")
        EhDB.putDownloadDirname(gid, dirname)
    }
    return dirname
}

suspend fun getGalleryDownloadDir(info: GalleryInfo): Path {
    val dirname = info.downloadDirname()
    return downloadLocation / dirname
}
