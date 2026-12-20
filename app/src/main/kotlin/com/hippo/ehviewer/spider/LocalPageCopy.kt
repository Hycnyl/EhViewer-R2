// Copyright 2026 Hycnyl. SPDX-License-Identifier: GPL-3.0-or-later
package com.hippo.ehviewer.spider

import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.OsConstants
import com.ehviewer.core.files.SystemFileSystem
import com.ehviewer.core.files.delete
import com.ehviewer.core.files.exists
import com.ehviewer.core.files.isFile
import com.ehviewer.core.files.moveTo
import com.ehviewer.core.files.openFileDescriptor
import com.hippo.ehviewer.jni.renameIncrementalPageNoReplace
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import kotlinx.coroutines.CancellationException
import moe.tarsin.coroutines.runSuspendCatching
import okio.Path

internal inline fun <T> Path.withRescueInput(block: (java.io.InputStream) -> T): T = ParcelFileDescriptor.AutoCloseInputStream(openFileDescriptor("r")).use(block)

// Write .tmp, close, re-read and verify CRC/length, then publish. The marker also protects
// readers after a crash on SAF providers which cannot rename. SpiderDen ignores marked pages.
internal fun commitRescueFile(source: File, destination: Path, checkpoint: () -> Unit) = commitLocalFile({ source.inputStream() }, destination, checkpoint)

// Used only after an explicit export overwrite choice. Retain the previous file until
// publication succeeds, and restore it if cancellation or an I/O error interrupts the write.
internal fun overwriteRescueFile(source: File, destination: Path, checkpoint: () -> Unit) {
    val previous = destination.parent!! / ".${destination.name}.${UUID.randomUUID()}.previous"
    val marker = destination.parent!! / rescueMarkerName(destination.name)
    val wasIncomplete = marker.exists()
    fun copyExisting(from: Path, to: Path) {
        if (from.withRescueInput { it.read() } == -1) {
            ParcelFileDescriptor.AutoCloseOutputStream(to.openFileDescriptor("wt")).use {}
        } else {
            copyLocalPageSafely(from, to)
        }
    }
    var replacing = false
    var keepPrevious = false
    try {
        copyExisting(destination, previous)
        checkpoint()
        replacing = true
        destination.delete()
        marker.delete()
        commitRescueFile(source, destination, checkpoint)
    } catch (error: Throwable) {
        if (replacing) {
            try {
                destination.delete()
                marker.delete()
                copyExisting(previous, destination)
                if (wasIncomplete) ParcelFileDescriptor.AutoCloseOutputStream(marker.openFileDescriptor("wt")).use { it.write(destination.name.toByteArray()) }
            } catch (restoreError: Throwable) {
                keepPrevious = true
                throw IOException("Previous file retained at $previous after restore failed", restoreError).apply { addSuppressed(error) }
            }
        }
        throw error
    } finally {
        if (!keepPrevious) runCatching { previous.delete() }
    }
}

internal fun copyLocalPageSafely(source: Path, destination: Path) = commitLocalFile(
    { ParcelFileDescriptor.AutoCloseInputStream(source.openFileDescriptor("r")) },
    destination,
    {},
)

internal fun commitLocalFile(openSource: () -> InputStream, destination: Path, checkpoint: () -> Unit) {
    openSource().use { commitLocalPage(it, destination, checkpoint = checkpoint) }
}

private fun downloadMarker(name: String) = ".$name.download-incomplete"

internal fun Path.hasIncompleteDownloadArchive() = (parent!! / downloadMarker(name)).exists()

internal fun Path.completedArchive(name: String): Path? = (this / name).takeIf { it.isFile && !(this / downloadMarker(name)).exists() && !(this / rescueMarkerName(name)).exists() }

internal fun prepareDownloadArchive(destination: Path): Path {
    val parent = destination.parent!!
    val marker = parent / downloadMarker(destination.name)
    check(!(parent / rescueMarkerName(destination.name)).exists()) { "A cache export is incomplete" }
    check(marker.isFile || !destination.exists()) { "Destination already exists: $destination" }
    val temporary = parent / ".${destination.name}.download-staging"
    if (temporary.isFile) SystemFileSystem.delete(temporary)
    check(!temporary.exists()) { "Staging path is occupied: $temporary" }
    return temporary
}

internal fun publishDownloadArchive(temporary: Path, destination: Path, expected: RescueFingerprint, checkpoint: () -> Unit) {
    val parent = destination.parent!!
    val marker = parent / downloadMarker(destination.name)
    check(temporary.withRescueInput { readRescueBytes(it, checkpoint = checkpoint) } == expected) { "Staging verification failed" }
    check(!(parent / rescueMarkerName(destination.name)).exists()) { "A cache export is incomplete" }
    // A verified replacement is available before recovering a previous incomplete publication.
    if (marker.isFile) {
        if (destination.exists()) {
            check(destination.isFile)
            SystemFileSystem.delete(destination)
        }
        SystemFileSystem.delete(marker)
    }
    publishStagedFile(temporary, destination, marker, expected, checkpoint)
}

internal fun commitLocalPage(
    source: InputStream,
    destination: Path,
    extension: String? = null,
    archiveFingerprint: RescueFingerprint? = null,
    checkpoint: () -> Unit,
    beforePublish: () -> Unit = checkpoint,
    downloadPage: Boolean = false,
): Boolean {
    val parent = destination.parent!!
    val marker = parent / rescueMarkerName(destination.name)
    val occupied = destination.exists()
    val guarded = marker.exists()
    val interrupted = if (downloadPage && guarded) marker.readPageCopyMarker(destination.name, allowEmpty = !occupied) else null
    if (interrupted == null && (occupied || guarded)) {
        if (downloadPage) return false
        error("Destination already exists: $destination")
    }
    val temporary = parent / ".${destination.name}.${UUID.randomUUID()}.tmp"
    check(!temporary.exists()) { "Staging already exists: $temporary" }
    try {
        val raw = destinationOperation { ParcelFileDescriptor.AutoCloseOutputStream(temporary.openFileDescriptor("wt")) }
        val expected = object : OutputStream() {
            override fun write(value: Int) = destinationOperation { raw.write(value) }
            override fun write(bytes: ByteArray, offset: Int, length: Int) = destinationOperation { raw.write(bytes, offset, length) }
            override fun close() = destinationOperation { raw.close() }
        }.use { output -> readRescueBytes(source, output, extension, checkpoint) }
        check(archiveFingerprint == null || archiveFingerprint == expected) { "Archive entry verification failed" }
        val verifyStaging = !downloadPage || destination.isAbsolute || interrupted != null
        if (verifyStaging) {
            destinationOperation {
                check(temporary.withRescueInput { readRescueBytes(it, checkpoint = checkpoint) } == expected) { "Staging verification failed" }
            }
        }
        beforePublish()
        return destinationOperation {
            if (downloadPage && interrupted == null && destination.isAbsolute && !marker.exists()) {
                tryPublishPhysicalPage(temporary, destination)?.let { return@destinationOperation it }
            }
            publishStagedFile(temporary, destination, marker, expected, checkpoint, downloadPage, interrupted)
            true
        }
    } finally {
        runCatching { SystemFileSystem.delete(temporary) }
    }
}

internal class LocalPageDestinationException(cause: Exception) : IOException(cause.localizedMessage, cause)

private inline fun <T> destinationOperation(block: () -> T): T = try {
    block()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (error: IOException) {
    throw LocalPageDestinationException(error)
} catch (error: IllegalStateException) {
    throw LocalPageDestinationException(error)
}

private fun tryPublishPhysicalPage(staging: Path, destination: Path): Boolean? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
    return when (val error = renameIncrementalPageNoReplace(staging.toString().encodeToByteArray(), destination.toString().encodeToByteArray())) {
        0 -> true
        OsConstants.EEXIST -> false
        OsConstants.EINVAL, OsConstants.EOPNOTSUPP, OsConstants.ENOSYS, OsConstants.EPERM -> null
        else -> throw IOException(ErrnoException("renameat2", error))
    }
}

private fun publishStagedFile(
    temporary: Path,
    destination: Path,
    marker: Path,
    expected: RescueFingerprint,
    checkpoint: () -> Unit,
    downloadPage: Boolean = false,
    interrupted: PageCopyMarker? = null,
) {
    var ownsDestination = false
    var ownsMarker = false
    var verified = false
    var committed = false
    try {
        checkpoint()
        if (interrupted != null) {
            check(marker.readPageCopyMarker(destination.name, allowEmpty = !destination.exists()) == interrupted) { "Incomplete page changed: $destination" }
            if (destination.exists()) {
                if (destination.matchesCopy(expected, checkpoint)) {
                    clearPageCopyMarker(marker)
                    return
                }
                // A verified replacement is staged before discarding a guarded, incomplete page.
                check(destination.isFile) { "Incomplete page path is occupied: $destination" }
                SystemFileSystem.delete(destination)
            }
        } else {
            check(!destination.exists() && !marker.exists()) { "Destination appeared during export: $destination" }
            ownsMarker = true
            val record = if (downloadPage) {
                "1\n${destination.name}\n${expected.size}\n${expected.crc}\n${temporary.name}"
            } else {
                destination.name
            }
            ParcelFileDescriptor.AutoCloseOutputStream(marker.openFileDescriptor("wt")).use { it.write(record.encodeToByteArray()) }
        }
        check(!destination.exists()) { "Destination appeared during export: $destination" }
        ownsDestination = true
        val moved = runSuspendCatching { temporary moveTo destination }.isSuccess && destination.exists()
        if (!moved && !destination.exists()) {
            val copied = temporary.withRescueInput { input ->
                ParcelFileDescriptor.AutoCloseOutputStream(destination.openFileDescriptor("wt")).use { readRescueBytes(input, it, checkpoint = checkpoint) }
            }
            check(copied == expected) { "Staging verification failed during publication" }
        }
        // A physical rename preserves the already-verified staging file. Verify SAF output
        // while the marker still keeps it out of the reader and the download index.
        if (!(downloadPage && moved && destination.isAbsolute)) {
            check(destination.withRescueInput { readRescueBytes(it, checkpoint = checkpoint) } == expected) { "Destination verification failed" }
        }
        verified = true
        clearPageCopyMarker(marker)
        committed = true
    } finally {
        val recoverable = downloadPage && verified
        if (!committed && !recoverable && ownsDestination) runCatching { SystemFileSystem.delete(destination) }
        // If cleanup cannot remove the incomplete destination, retain its reader guard.
        if (!committed && !recoverable && ownsMarker && (!ownsDestination || !destination.exists())) runCatching { SystemFileSystem.delete(marker) }
    }
}

private data class PageCopyMarker(val expected: RescueFingerprint? = null, val staging: String? = null)

private val pageStagingName = Regex("^\\.(.+)\\.[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}\\.tmp$")

private fun Path.readPageCopyMarker(name: String, allowEmpty: Boolean = false): PageCopyMarker? = localCandidate {
    val record = withRescueInput { input ->
        val bytes = ByteArray(192)
        var size = 0
        while (size < bytes.size) {
            val count = input.read(bytes, size, bytes.size - size)
            if (count == -1) break
            size += count
        }
        if (size == bytes.size) null else bytes.decodeToString(endIndex = size)
    } ?: return@localCandidate null
    if (record == name || (allowEmpty && record.isEmpty())) return@localCandidate PageCopyMarker()
    val fields = record.split('\n')
    if (fields.size != 5 || fields[0] != "1" || fields[1] != name) return@localCandidate null
    val size = fields[2].toLongOrNull()?.takeIf { it > 0 } ?: return@localCandidate null
    val crc = fields[3].toLongOrNull()?.takeIf { it in 0..0xffff_ffffL } ?: return@localCandidate null
    val staging = fields[4].takeIf { pageStagingName.matchEntire(it)?.groupValues?.get(1) == name } ?: return@localCandidate null
    PageCopyMarker(RescueFingerprint(size, crc), staging)
}

private fun Path.matchesCopy(expected: RescueFingerprint, checkpoint: () -> Unit) = localCandidate {
    withRescueInput { readRescueBytes(it, checkpoint = checkpoint) } == expected
} == true

private fun clearPageCopyMarker(marker: Path) {
    marker.delete()
    check(!marker.exists()) { "Cannot remove incomplete marker: $marker" }
}

/** Recover interrupted page publications before examining which downloads still need pages. */
internal fun recoverDownloadPageCopies(directory: Path, checkpoint: () -> Unit): List<Path> {
    val files = SystemFileSystem.listOrNull(directory)?.associateBy { it.name } ?: return emptyList()
    val protectedStaging = mutableSetOf<String>()
    val restored = mutableListOf<Path>()
    for ((name, marker) in files) {
        checkpoint()
        if (!name.startsWith('.') || !name.endsWith(RESCUE_MARKER_SUFFIX)) continue
        val pageName = name.removePrefix(".").removeSuffix(RESCUE_MARKER_SUFFIX)
        if (parseRescuePageName(pageName) == null) continue
        val file = directory / pageName
        val present = pageName in files
        val state = marker.readPageCopyMarker(pageName, allowEmpty = !present) ?: continue
        val expected = state.expected
        val staging = state.staging?.let(files::get)
        if (staging != null) protectedStaging += staging.name
        localCandidate {
            when {
                present && expected != null && file.matchesCopy(expected, checkpoint) -> {
                    clearPageCopyMarker(marker)
                    restored += file
                }
                staging != null && expected != null && staging.matchesCopy(expected, checkpoint) -> {
                    publishStagedFile(staging, file, marker, expected, checkpoint, downloadPage = true, interrupted = state)
                    restored += file
                }
                !present -> clearPageCopyMarker(marker)
                // A legacy guard has no digest. Keep its data protected until retry supplies
                // a verified replacement, or the existing bytes match that replacement.
                else -> return@localCandidate
            }
            if (staging != null) protectedStaging -= staging.name
        }
    }
    for ((name, path) in files) {
        checkpoint()
        if (name in protectedStaging) continue
        val page = pageStagingName.matchEntire(name)?.groupValues?.get(1) ?: continue
        if (parseRescuePageName(page) != null && path.isFile) path.delete()
    }
    return restored
}
