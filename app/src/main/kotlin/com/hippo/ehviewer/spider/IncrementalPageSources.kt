// Copyright 2026 Hycnyl. SPDX-License-Identifier: GPL-3.0-or-later
package com.hippo.ehviewer.spider

import com.ehviewer.core.files.SystemFileSystem
import com.ehviewer.core.files.exists
import com.ehviewer.core.files.openFileDescriptor
import com.ehviewer.core.util.logcat
import com.hippo.ehviewer.EhApplication.Companion.imageCache
import com.hippo.ehviewer.client.getImageKey
import com.hippo.ehviewer.coil.read
import com.hippo.ehviewer.jni.closeIncrementalZip
import com.hippo.ehviewer.jni.nextIncrementalZipEntry
import com.hippo.ehviewer.jni.openIncrementalZip
import com.hippo.ehviewer.jni.readIncrementalZipEntry
import java.io.File
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import logcat.LogPriority
import okio.Path
import splitties.init.appCtx

internal enum class IncrementalStorage { Loose, Temporary, Archive, Cache }

internal data class IncrementalPage(
    val page: RescuePageName,
    val storage: IncrementalStorage,
    val path: Path? = null,
    val archiveName: String? = null,
)

internal data class IndexedDownloadPages(val gid: Long, val pages: List<IncrementalPage>, val archive: Path?) {
    fun needsTokens(info: SpiderInfo?, limit: Int, checkpoint: () -> Unit): Boolean {
        val bound = info?.authoritativePages?.takeIf { it > 0 } ?: limit
        if (pages.any {
                it.page.index < bound && info?.pTokenMap?.containsKey(it.page.index) != true &&
                    (it.path == null || hasIncrementalLoosePage(it))
            }
        ) {
            return true
        }
        return (0 until bound).any { index ->
            checkpoint()
            info?.pTokenMap?.containsKey(index) != true && hasIncrementalCachedPage(gid, index)
        }
    }
}

internal fun indexDownloadPages(gid: Long, directory: Path?, temporary: Path?, archive: Path?, checkpoint: () -> Unit): IndexedDownloadPages {
    val pages = buildList {
        fun addLoose(parent: Path?, storage: IncrementalStorage) {
            val files = parent?.let(SystemFileSystem::listOrNull).orEmpty().sortedBy { it.name }
            val names = files.mapTo(hashSetOf()) { it.name }
            for (file in files) {
                checkpoint()
                val page = parseRescuePageName(file.name) ?: continue
                if (rescueMarkerName(file.name) !in names) add(IncrementalPage(page, storage, file))
            }
        }
        addLoose(directory, IncrementalStorage.Loose)
        if (temporary != directory) addLoose(temporary, IncrementalStorage.Temporary)
        if (archive != null) addAll(inspectIncrementalArchive(gid, archive, checkpoint))
    }
    return IndexedDownloadPages(gid, pages, archive)
}

private const val ARCHIVE_TAG = "IncrementalArchive"

private fun inspectIncrementalArchive(gid: Long, file: Path, checkpoint: () -> Unit): List<IncrementalPage> {
    val entries = localCandidate(onFailure = { error ->
        logcat(ARCHIVE_TAG, LogPriority.WARN) { "gid=$gid index=failed: ${error.message}" }
    }) {
        file.withIncrementalZip { zip ->
            buildList<String> {
                while (true) {
                    checkpoint()
                    val name = zip.nextEntry() ?: break
                    if (parseRescuePageName(name) != null) add(name)
                }
            }
        }
    } ?: return emptyList()
    val pages = entries.groupingBy { it }.eachCount().mapNotNull { (name, count) ->
        val page = parseRescuePageName(name)?.takeIf { count == 1 } ?: return@mapNotNull null
        IncrementalPage(page, IncrementalStorage.Archive, archiveName = name)
    }
    logcat(ARCHIVE_TAG, LogPriority.DEBUG) { "gid=$gid index=ok imageEntries=${entries.size} indexed=${pages.size}" }
    return pages
}

private class IncrementalZipReader(private val handle: Long) : InputStream() {
    private val singleByte = ByteArray(1)

    fun nextEntry() = nextIncrementalZipEntry(handle)

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (offset < 0 || length < 0 || offset > buffer.size - length) throw IndexOutOfBoundsException()
        if (length == 0) return 0
        return readIncrementalZipEntry(handle, buffer, offset, length)
    }

    override fun read(): Int = if (read(singleByte, 0, 1) == -1) -1 else singleByte[0].toInt() and 0xff
}

// libarchive selects ZIP central-directory access on seekable descriptors and its
// streaming reader on pipes. The provider's descriptor stays open for both modes.
private inline fun <T> Path.withIncrementalZip(block: (IncrementalZipReader) -> T): T = openFileDescriptor("r").use { descriptor ->
    val handle = openIncrementalZip(descriptor.fd)
    try {
        block(IncrementalZipReader(handle))
    } finally {
        closeIncrementalZip(handle)
    }
}

internal fun hasIncrementalCachedPage(gid: Long, index: Int): Boolean = localCandidate {
    imageCache.read(getImageKey(gid, index)) {
        parseRescuePageName(perFilename(index, metadata.toFile().readText().trim())) != null &&
            data.withRescueInput { it.read() != -1 }
    }
} == true

internal fun hasIncrementalLoosePage(page: IncrementalPage): Boolean = localCandidate {
    val file = requireNotNull(page.path)
    !(file.parent!! / rescueMarkerName(file.name)).exists() && file.withRescueInput { it.read() != -1 }
} == true

internal fun <T> withIncrementalCachedPage(gid: Long, index: Int, block: (String, InputStream) -> T): T? = imageCache.read(getImageKey(gid, index)) {
    val name = parseRescuePageName(perFilename(index, metadata.toFile().readText().trim())) ?: return@read null
    data.withRescueInput { block(name.extension, it) }
}

internal fun withIncrementalArchive(
    gid: Long,
    archive: Path,
    pending: Map<String, List<Int>>,
    checkpoint: () -> Unit,
    stillNeeded: (Int) -> Boolean,
    copy: (InputStream, String, RescueFingerprint?, Int) -> Unit,
) {
    if (pending.isEmpty()) return
    val failed = { error: Exception ->
        logcat(ARCHIVE_TAG, LogPriority.WARN) { "gid=$gid extraction=failed: ${error.message}" }
    }
    localCandidate(onFailure = failed) {
        archive.withIncrementalZip { zip ->
            var scannedMatches = 0
            val wantedEntries = pending.keys.toMutableSet()
            while (wantedEntries.isNotEmpty()) {
                checkpoint()
                val name = zip.nextEntry() ?: break
                if (!wantedEntries.remove(name)) continue
                val targets = pending.getValue(name).filter(stillNeeded)
                val page = parseRescuePageName(name) ?: continue
                if (targets.isEmpty()) continue
                scannedMatches++
                localCandidate(onFailure = failed) {
                    if (targets.size == 1) {
                        copy(zip, page.extension, null, targets.single())
                    } else {
                        // A sequential reader sees each entry once. Only duplicate target
                        // pages need one page of temporary storage.
                        val staged = File.createTempFile("incremental-page-", ".tmp", appCtx.cacheDir)
                        try {
                            val fingerprint = staged.outputStream().use { readRescueBytes(zip, it, page.extension, checkpoint) }
                            for (target in targets) {
                                localCandidate(onFailure = failed) {
                                    staged.inputStream().use { copy(it, page.extension, fingerprint, target) }
                                }
                            }
                        } finally {
                            staged.delete()
                        }
                    }
                }
            }
            logcat(ARCHIVE_TAG, LogPriority.DEBUG) {
                "gid=$gid extraction matchedEntries=$scannedMatches missingEntries=${wantedEntries.size}"
            }
        }
    }
}

internal inline fun <T> localCandidate(
    onFailure: (Exception) -> Unit = {},
    block: () -> T,
): T? = try {
    block()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (writeFailure: LocalPageDestinationException) {
    throw writeFailure
} catch (error: Exception) {
    logcat("IncrementalDownload", error)
    onFailure(error)
    null
}
