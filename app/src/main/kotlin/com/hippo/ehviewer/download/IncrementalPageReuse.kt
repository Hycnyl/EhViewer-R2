// Copyright 2026 Hycnyl. SPDX-License-Identifier: GPL-3.0-or-later
package com.hippo.ehviewer.download

import com.ehviewer.core.files.exists
import com.ehviewer.core.util.logcat
import com.hippo.ehviewer.spider.IncrementalPage
import com.hippo.ehviewer.spider.IncrementalStorage
import com.hippo.ehviewer.spider.IndexedDownloadPages
import com.hippo.ehviewer.spider.RescueFingerprint
import com.hippo.ehviewer.spider.RescuePageName
import com.hippo.ehviewer.spider.SpiderInfo
import com.hippo.ehviewer.spider.authoritativePages
import com.hippo.ehviewer.spider.commitLocalPage
import com.hippo.ehviewer.spider.hasIncrementalCachedPage
import com.hippo.ehviewer.spider.hasIncrementalLoosePage
import com.hippo.ehviewer.spider.indexDownloadPages
import com.hippo.ehviewer.spider.localCandidate
import com.hippo.ehviewer.spider.perFilename
import com.hippo.ehviewer.spider.rescueMarkerName
import com.hippo.ehviewer.spider.withIncrementalArchive
import com.hippo.ehviewer.spider.withIncrementalCachedPage
import com.hippo.ehviewer.spider.withRescueInput
import java.io.InputStream
import logcat.LogPriority
import okio.Path

internal data class IncrementalBook(val metadata: SpiderInfo, val files: IndexedDownloadPages)
internal data class IncrementalCandidate(val gid: Long, val image: IncrementalPage)

internal fun indexReuseCandidates(
    books: List<IncrementalBook>,
    wanted: Set<String>,
    cacheAvailable: (Long, Int) -> Boolean,
): Map<String, List<IncrementalCandidate>> {
    val byFingerprint = linkedMapOf<String, MutableList<IncrementalCandidate>>()
    for ((info, files) in books.sortedBy { it.metadata.gid }) {
        val limit = info.authoritativePages.takeIf { it > 0 } ?: info.cachedPageCount
        for (image in files.pages) {
            val token = info.pTokenMap[image.page.index] ?: continue
            if (image.page.index in 0 until limit && token in wanted) {
                byFingerprint.getOrPut(token, ::mutableListOf).add(IncrementalCandidate(info.gid, image))
            }
        }
        for ((index, token) in info.pTokenMap) {
            if (index in 0 until limit && token in wanted && cacheAvailable(info.gid, index)) {
                val cache = IncrementalPage(RescuePageName(index, ""), IncrementalStorage.Cache)
                byFingerprint.getOrPut(token, ::mutableListOf).add(IncrementalCandidate(info.gid, cache))
            }
        }
    }
    return byFingerprint.mapValues { (_, candidates) -> candidates.sortedWith(compareBy({ it.image.storage }, { it.gid }, { it.image.page.index })) }
}

internal data class IncrementalReusePlan(
    val target: SpiderInfo,
    val existing: Set<Int>,
    val matches: Map<String, List<Int>>,
    val candidates: Map<String, List<IncrementalCandidate>>,
) {
    val matchCount get() = matches.values.sumOf { it.size }
    val sourceIds get() = candidates.values.flatten().mapTo(mutableSetOf()) { it.gid }

    fun countWithout(excluded: Set<Long>): Int = matches.entries.sumOf { (token, pages) ->
        if (candidates.getValue(token).any { it.gid !in excluded }) pages.size else 0
    }

    fun withAvailableLoosePages(exists: (Path) -> Boolean): IncrementalReusePlan {
        val available = candidates.mapValues { (_, pool) -> pool.filter { it.image.path?.let(exists) != false } }
            .filterValues { it.isNotEmpty() }
        return copy(matches = matches.filterKeys(available::containsKey), candidates = available)
    }
}

internal fun findIncrementalTargetPages(target: SpiderInfo, directory: Path?, temporary: Path?, checkpoint: () -> Unit): Set<Int> {
    val total = target.authoritativePages
    val targetFiles = indexDownloadPages(target.gid, directory, temporary, null, checkpoint)
    val existing = targetFiles.pages.asSequence().filter { it.page.index in 0 until total && hasIncrementalLoosePage(it) }
        .mapTo(mutableSetOf()) { it.page.index }
    for (index in 0 until total) {
        checkpoint()
        if (index !in existing && hasIncrementalCachedPage(target.gid, index)) existing += index
    }
    return existing
}

/** Preview only reads local files and cache entries. It needs no destination or work lease. */
internal fun buildReusePlan(
    target: SpiderInfo,
    existing: Set<Int>,
    books: List<IncrementalBook>,
    cacheAvailable: (Long, Int) -> Boolean,
    approvedPages: Map<String, List<Int>>? = null,
): IncrementalReusePlan {
    val matches = if (approvedPages == null) {
        target.pTokenMap.entries.filter { (index, _) -> index in 0 until target.authoritativePages && index !in existing }
            .groupBy({ it.value }, { it.key })
    } else {
        approvedPages.mapValues { (token, pages) ->
            pages.filter { it !in existing && target.pTokenMap[it] == token }
        }.filterValues { it.isNotEmpty() }
    }
    val candidates = indexReuseCandidates(books, matches.keys, cacheAvailable)
    return IncrementalReusePlan(target, existing, matches.filterKeys(candidates::containsKey), candidates)
}

internal data class IncrementalCopyResult(val reused: Int, val existing: Int, val total: Int) {
    val remaining get() = total - existing - reused
}

/** Each destination is committed independently. A failed candidate leaves the next one eligible. */
internal fun executeReusePlan(
    plan: IncrementalReusePlan,
    output: Path,
    books: List<IncrementalBook>,
    checkpoint: () -> Unit,
    validateTarget: () -> Unit,
    progress: (Int, Int) -> Unit,
): IncrementalCopyResult {
    val (target, existing, matches, candidates) = plan
    val planned = plan.matchCount
    logcat("IncrementalDownload", LogPriority.DEBUG) { "gid=${target.gid} pTokenMatches=$planned fingerprints=${candidates.size}" }
    val copied = mutableSetOf<Int>()
    progress(0, planned)

    fun copy(index: Int, extension: String, input: InputStream, fingerprint: RescueFingerprint? = null) {
        if (index in copied) return
        checkpoint()
        val destination = output / perFilename(index, extension)
        if (commitLocalPage(input, destination, extension, fingerprint, checkpoint, beforePublish = validateTarget, downloadPage = true)) {
            copied += index
            progress(copied.size, planned)
        }
    }

    for ((token, pool) in candidates) {
        for (index in matches.getValue(token)) {
            for (source in pool) {
                val path = source.image.path ?: break
                if (index in copied) break
                checkpoint()
                localCandidate {
                    if (!(path.parent!! / rescueMarkerName(path.name)).exists()) {
                        path.withRescueInput { copy(index, source.image.page.extension, it) }
                    }
                }
            }
        }
    }

    val archiveRequests = mutableMapOf<Long, MutableMap<String, MutableList<Int>>>()
    for ((fingerprint, pool) in candidates) {
        val pending = matches.getValue(fingerprint).filterNot { it in copied }
        if (pending.isEmpty()) continue
        for (source in pool) {
            val name = source.image.archiveName ?: continue
            archiveRequests.getOrPut(source.gid, ::linkedMapOf).getOrPut(name, ::mutableListOf).addAll(pending)
        }
    }
    for (book in books.sortedBy { it.metadata.gid }) {
        val archive = book.files.archive ?: continue
        val request = archiveRequests[book.metadata.gid] ?: continue
        val matched = request.values.asSequence().flatten().filterNot(copied::contains).toSet().size
        if (matched == 0) continue
        val before = copied.size
        val gid = book.metadata.gid
        withIncrementalArchive(gid, archive, request, checkpoint, stillNeeded = { it !in copied }) { input, extension, fingerprint, targetIndex ->
            copy(targetIndex, extension, input, fingerprint)
        }
        logcat("IncrementalArchive", LogPriority.DEBUG) { "gid=$gid matchedPages=$matched copied=${copied.size - before}" }
    }

    for ((token, pool) in candidates) {
        for (index in matches.getValue(token)) {
            for (source in pool) {
                if (index in copied) break
                if (source.image.storage != IncrementalStorage.Cache) continue
                checkpoint()
                localCandidate {
                    withIncrementalCachedPage(source.gid, source.image.page.index) { extension, input -> copy(index, extension, input) }
                }
            }
        }
    }
    logcat("IncrementalDownload", LogPriority.DEBUG) { "gid=${target.gid} reuseFinished matched=$planned copied=${copied.size}" }
    return IncrementalCopyResult(copied.size, existing.size, target.authoritativePages)
}
