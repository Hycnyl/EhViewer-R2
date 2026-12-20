// Copyright 2026 Hycnyl. SPDX-License-Identifier: GPL-3.0-or-later
package com.hippo.ehviewer.spider

import android.os.ParcelFileDescriptor
import com.ehviewer.core.files.SystemFileSystem
import com.ehviewer.core.files.exists
import com.ehviewer.core.files.isFile
import com.ehviewer.core.files.metadataOrNull
import com.ehviewer.core.files.moveTo
import com.ehviewer.core.files.openFileDescriptor
import com.ehviewer.core.files.read
import com.ehviewer.core.files.write
import com.ehviewer.core.util.logcat
import com.hippo.ehviewer.spider.SpiderQueen.Companion.SPIDER_INFO_FILENAME
import kotlinx.io.readByteArray
import okio.Path

/** Read a sidecar once, keeping its bytes available for SAF backup and rollback. */
internal class SpiderInfoFile(private val path: Path) {
    private val marker get() = path.parent!! / ".ehviewer.writing"
    private val backup get() = path.parent!! / ".ehviewer.previous"

    val interrupted = path.name == SPIDER_INFO_FILENAME && !path.isAbsolute && path.parent != null && marker.exists()
    private val source = if (interrupted) backup else path
    private val contents = runCatching { source.read { readByteArray() } }

    val info by lazy(LazyThreadSafetyMode.NONE) { contents.getOrNull()?.let(::decodeCompatibleSpiderInfo) }
    val existed by lazy(LazyThreadSafetyMode.NONE) { contents.isSuccess || source.exists() }
    val lastModifiedAt get() = source.metadataOrNull()?.lastModifiedAtMillis ?: 0L

    /** The caller serializes access to the gallery and provides the encoded replacement. */
    fun writeSafely(replacement: SpiderInfo, bytes: ByteArray, repairIdentity: Boolean = false, checkpoint: () -> Unit = {}) {
        require(path.name == SPIDER_INFO_FILENAME)
        val directory = checkNotNull(path.parent)
        if (!repairIdentity) {
            val existing = info
            check(existing == null || (existing.gid == replacement.gid && (existing.token == replacement.token || existing.token.isEmpty()))) {
                "SpiderInfo belongs to a different gallery"
            }
        }
        check(!(directory / rescueMarkerName(path.name)).exists()) { "SpiderInfo export is incomplete" }
        val previous = contents.getOrElse { if (existed) throw it else null }
        checkpoint()
        if (path.isAbsolute) {
            val stage = directory / ".ehviewer.staging"
            try {
                writeVerifiedMetadata(stage, bytes)
                checkpoint()
                stage moveTo path
            } catch (error: Throwable) {
                removeMetadataFile(stage)
                throw error
            }
        } else {
            publishSafMetadata(bytes, previous, checkpoint)
        }
    }

    private fun publishSafMetadata(bytes: ByteArray, previous: ByteArray?, checkpoint: () -> Unit) {
        if (!interrupted) {
            if (previous != null) {
                writeVerifiedMetadata(backup, previous)
            } else {
                SystemFileSystem.delete(backup)
            }
            checkpoint()
            marker.write { writeByte(1) }
            check(marker.exists()) { "SpiderInfo transaction marker could not be created" }
        }
        try {
            checkpoint()
            writeVerifiedMetadata(path, bytes)
            SystemFileSystem.delete(marker, mustExist = true)
        } catch (error: Throwable) {
            // Keep the backup readable through the marker if restoring the destination fails.
            runCatching {
                if (previous != null) writeVerifiedMetadata(path, previous) else SystemFileSystem.delete(path)
                SystemFileSystem.delete(marker, mustExist = true)
            }.onSuccess {
                removeMetadataFile(backup)
            }.onFailure { error.addSuppressed(it) }
            throw error
        }
        removeMetadataFile(backup)
    }
}

internal fun SpiderInfo.writeSafely(file: Path, checkpoint: () -> Unit = {}) = SpiderInfoFile(file).writeSafely(this, encodeForStorage(), checkpoint = checkpoint)

private fun writeVerifiedMetadata(file: Path, bytes: ByteArray) {
    ParcelFileDescriptor.AutoCloseOutputStream(file.openFileDescriptor("wt")).use {
        it.write(bytes)
        if (file.isAbsolute) it.fd.sync()
    }
    check(file.read { readByteArray().contentEquals(bytes) }) { "SpiderInfo verification failed" }
}

private fun removeMetadataFile(file: Path) {
    if (file.isFile) runCatching { SystemFileSystem.delete(file) }.onFailure { logcat("SpiderInfo", it) }
}
