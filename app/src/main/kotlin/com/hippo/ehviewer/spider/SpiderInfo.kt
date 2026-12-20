package com.hippo.ehviewer.spider

import com.ehviewer.core.files.metadataOrNull
import com.ehviewer.core.files.read
import com.ehviewer.core.files.write
import com.ehviewer.core.model.GalleryInfo
import com.ehviewer.core.model.GalleryPreview
import com.ehviewer.core.util.logcat
import com.hippo.ehviewer.coil.edit
import com.hippo.ehviewer.coil.existingDataFiles
import com.hippo.ehviewer.coil.read
import com.hippo.ehviewer.ktbuilder.diskCache
import com.hippo.ehviewer.legacy.readLegacySpiderInfo
import kotlinx.io.Buffer
import kotlinx.io.readByteArray
import kotlinx.serialization.Serializable
import kotlinx.serialization.cbor.Cbor
import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.encodeToByteArray
import okio.Path
import okio.Path.Companion.toOkioPath
import splitties.init.appCtx

@Serializable
class SpiderInfo(
    val gid: Long,

    val token: String,

    val pages: Int,

    val pTokenMap: MutableMap<Int, String> = hashMapOf(),

    var previewPerPage: Int = -1,

    // Rescue-only reading range, not an authoritative gallery total. Legacy clients see
    // pages=0 on disk, rather than mistaking this bound for a completed gallery.
    val cachedPageCount: Int = 0,
)

private val cbor = Cbor {
    ignoreUnknownKeys = true
}

internal fun SpiderInfo.encodeForStorage(): ByteArray {
    val stored = if (pages == storedPages) this else SpiderInfo(gid, token, storedPages, pTokenMap, previewPerPage, cachedPageCount)
    return cbor.encodeToByteArray(stored)
}

internal fun decodeSpiderInfo(bytes: ByteArray): SpiderInfo = cbor.decodeFromByteArray(bytes)

fun SpiderInfo.write(file: Path) {
    val bytes = encodeForStorage()
    file.write { write(bytes) }
}

internal val SpiderInfo.authoritativePages: Int
    get() = pages.takeIf { cachedPageCount == 0 && it in 1..MAX_RESCUE_PAGES } ?: 0

private val SpiderInfo.storedPages get() = if (cachedPageCount > 0) 0 else pages

internal fun SpiderInfo.sameStoredMetadata(other: SpiderInfo?): Boolean = other != null &&
    gid == other.gid && token == other.token && storedPages == other.storedPages &&
    cachedPageCount == other.cachedPageCount && previewPerPage == other.previewPerPage && pTokenMap == other.pTokenMap

internal fun SpiderInfo.mergeMissingFrom(older: List<SpiderInfo>): SpiderInfo {
    val sources = listOf(this) + older.filter { it.gid == gid && it.token == token }
    val total = sources.firstOrNull { it.authoritativePages > 0 }?.authoritativePages ?: 0
    val compatible = sources.filter { it.authoritativePages == 0 || it.authoritativePages == total }
        .sortedByDescending { it.authoritativePages > 0 }
    val localRange = if (total > 0) 0 else compatible.maxOf { rescuePageCount(0, it.cachedPageCount) }
    val limit = maxOf(total, localRange).takeIf { it > 0 } ?: MAX_RESCUE_PAGES
    val tokens = hashMapOf<Int, String>()
    for (source in compatible) {
        if (tokens.size == limit) break
        for ((index, pToken) in source.pTokenMap) {
            if (index in 0 until limit && index !in tokens && pToken.isGalleryPageToken()) tokens[index] = pToken
        }
    }
    val previews = compatible.firstOrNull { it.previewPerPage in 1..MAX_RESCUE_PAGES }?.previewPerPage ?: -1
    return SpiderInfo(gid, token, total, tokens, previews, localRange)
}

internal fun SpiderInfo.forLocalReading(info: GalleryInfo): SpiderInfo {
    if (cachedPageCount == 0) return this
    require(cachedPageCount in 1..MAX_RESCUE_PAGES)
    val verified = info.pages.takeIf { it in cachedPageCount..MAX_RESCUE_PAGES }
    return SpiderInfo(gid, token, verified ?: cachedPageCount, pTokenMap, previewPerPage, if (verified == null) cachedPageCount else 0)
}

fun SpiderInfo.saveToCache(): Boolean = saveToCache(null)

internal fun SpiderInfo.saveToCache(encoded: ByteArray?): Boolean = runCatching {
    val bytes = encoded ?: encodeForStorage()
    spiderInfoCache.edit(gid.toString()) {
        data.write { write(bytes) }
    }
}.onFailure { logcat(it) }.getOrDefault(false)

private val spiderInfoCache by lazy {
    diskCache {
        directory(appCtx.cacheDir.toOkioPath() / "spider_info_v2_1")
        maxSizeBytes(1024L * 1024 * 1024)
    }
}

internal fun readCachedSpiderInfo(gid: Long): Pair<SpiderInfo, Long>? = runCatching {
    spiderInfoCache.read(gid.toString()) {
        data.read { decodeSpiderInfo(readByteArray()) } to (data.metadataOrNull()?.lastModifiedAtMillis ?: 0)
    }
}.onFailure { logcat("SpiderInfo", it) }.getOrNull()

fun readFromCache(gid: Long): SpiderInfo? = readCachedSpiderInfo(gid)?.first

internal fun decodeCompatibleSpiderInfo(bytes: ByteArray): SpiderInfo? = runCatching {
    decodeSpiderInfo(bytes)
}.getOrNull() ?: runCatching {
    Buffer().apply { write(bytes) }.readLegacySpiderInfo()
}.getOrNull()

fun readCompatFromPath(file: Path): SpiderInfo? = SpiderInfoFile(file).info

/** Order matching copies before merging. A different authoritative total keeps the download copy first. */
internal fun storedSpiderInfoSources(gid: Long, token: String, file: SpiderInfoFile?, cache: Pair<SpiderInfo, Long>?): List<SpiderInfo> {
    val local = file?.info?.takeIf { it.gid == gid && it.token == token }
    val cached = cache?.first?.takeIf { it.gid == gid && it.token == token }
    if (local == null || cached == null) return listOfNotNull(local, cached)
    val cacheFirst = if (local.authoritativePages == cached.authoritativePages) {
        cache.second > file.lastModifiedAt
    } else {
        local.authoritativePages == 0
    }
    return if (cacheFirst) listOf(cached, local) else listOf(local, cached)
}

internal fun readCachedSpiderPageCounts(checkpoint: () -> Unit): Map<Long, Int> = buildMap {
    for (file in spiderInfoCache.existingDataFiles()) {
        checkpoint()
        val info = runCatching { file.read { cbor.decodeFromByteArray<SpiderInfo>(readByteArray()) } }.getOrNull() ?: continue
        if (info.gid > 0) put(info.gid, maxOf(get(info.gid) ?: 0, rescuePageCount(info.pages, info.cachedPageCount)))
    }
}

internal fun previewPageCapacity(previews: List<GalleryPreview>, page: Int): Int? {
    val positions = previews.mapTo(sortedSetOf()) { it.position }
    val first = positions.firstOrNull() ?: return null
    if (first < 0 || positions.last() - first + 1 != positions.size) return null
    return if (page == 0) {
        positions.size.takeIf { first == 0 }
    } else {
        (first / page).takeIf { first % page == 0 && it >= positions.size }
    }
}

private val galleryPageToken = Regex("[0-9a-f]{10}")

internal fun String.isGalleryPageToken(): Boolean = galleryPageToken.matches(this)
