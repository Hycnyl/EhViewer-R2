// Copyright 2026 Hycnyl. SPDX-License-Identifier: GPL-3.0-or-later
package com.hippo.ehviewer.spider

import com.ehviewer.core.model.GalleryPreviewList
import com.ehviewer.core.util.logcat
import com.hippo.ehviewer.client.EhEngine
import com.hippo.ehviewer.client.EhUrl
import com.hippo.ehviewer.client.EhUtils
import moe.tarsin.coroutines.runSuspendCatching

internal data class SpiderInfoFetch(val info: SpiderInfo, val failure: Throwable? = null) {
    val complete get() = info.authoritativePages > 0 && info.pTokenMap.size == info.authoritativePages
}

internal suspend fun fetchSpiderInfo(
    gid: Long,
    token: String,
    preferMpv: Boolean = EhUtils.isMpvAvailable,
    beforeRequest: suspend () -> Unit = {},
    knownPages: Int = 0,
    knownPreviewPerPage: Int = -1,
    preview: suspend (Int) -> GalleryPreviewList = { EhEngine.getPreviewList(EhUrl.getGalleryDetailUrl(gid, token, it)) },
    mpv: suspend () -> List<String> = { EhEngine.getPTokenListFromMpv(gid, token) },
): SpiderInfoFetch {
    require(gid > 0 && token.isNotBlank())
    suspend fun getPreview(page: Int): GalleryPreviewList {
        beforeRequest()
        return preview(page)
    }

    val mpvTokens = if (preferMpv) {
        runSuspendCatching {
            beforeRequest()
            mpv()
        }.onFailure { logcat("SpiderInfoFetch", it) }.getOrNull()
    } else {
        null
    }

    fun fromMpv(total: Int, capacity: Int): SpiderInfo {
        val info = SpiderInfo(gid, token, total, previewPerPage = capacity)
        if (mpvTokens?.size == total) {
            mpvTokens.forEachIndexed { index, value ->
                if (value.isGalleryPageToken()) info.pTokenMap[index] = value
            }
        }
        return info
    }

    val capacity = knownPreviewPerPage.takeIf { it in 1..MAX_RESCUE_PAGES } ?: -1
    val verifiedMpv = knownPages.takeIf { it in 1..MAX_RESCUE_PAGES && mpvTokens?.size == it }?.let { fromMpv(it, capacity) }
    if (verifiedMpv != null && verifiedMpv.pTokenMap.size == knownPages) return SpiderInfoFetch(verifiedMpv)

    val first = runSuspendCatching {
        getPreview(0).also { check(it.total in 1..MAX_RESCUE_PAGES) { "Invalid gallery page count" } }
    }.getOrElse { error ->
        if (verifiedMpv != null && verifiedMpv.pTokenMap.isNotEmpty()) return SpiderInfoFetch(verifiedMpv, error)
        throw error
    }
    val total = first.total
    val info = fromMpv(total, previewPageCapacity(first.previews, 0) ?: capacity)
    if (info.pTokenMap.size == total) return SpiderInfoFetch(info)

    fun addPreviews(batch: GalleryPreviewList) {
        for ((index, entries) in batch.previews.groupBy { it.position }) {
            if (index !in 0 until total) continue
            val value = entries.map { it.pToken }.filter { it.isGalleryPageToken() }.distinct().singleOrNull()
            if (value != null) info.pTokenMap[index] = value
        }
    }
    addPreviews(first)
    var page = 1
    while (info.previewPerPage > 0 && page <= (total - 1) / info.previewPerPage && info.pTokenMap.size < total) {
        val fetched = runSuspendCatching {
            val batch = getPreview(page)
            check(
                batch.total == total && batch.previews.isNotEmpty() &&
                    batch.previews.all { it.position in 1 until total },
            ) { "Gallery preview pagination changed" }
            batch
        }
        fetched.exceptionOrNull()?.let { return SpiderInfoFetch(info, it) }
        val batch = fetched.getOrThrow()
        previewPageCapacity(batch.previews, page)?.let { info.previewPerPage = it }
        addPreviews(batch)
        page++
    }
    return SpiderInfoFetch(info)
}
