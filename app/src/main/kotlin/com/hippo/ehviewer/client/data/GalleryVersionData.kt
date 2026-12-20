// Copyright 2026 Hycnyl. SPDX-License-Identifier: GPL-3.0-or-later
package com.hippo.ehviewer.client.data

import com.ehviewer.core.util.logcat
import com.hippo.ehviewer.client.EhEngine
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import moe.tarsin.coroutines.runSuspendCatching

internal enum class IncrementalDiscoveryIssue { First, Gnd }

internal enum class IncrementalDiscoveryOutcome { Complete, Empty, Partial, Failed }

internal data class IncrementalDiscovery(
    val candidates: List<GalleryVersionNode> = emptyList(),
    val issue: IncrementalDiscoveryIssue? = null,
) {
    val outcome: IncrementalDiscoveryOutcome
        get() = when {
            issue == null && candidates.isNotEmpty() -> IncrementalDiscoveryOutcome.Complete
            issue == null -> IncrementalDiscoveryOutcome.Empty
            candidates.isNotEmpty() -> IncrementalDiscoveryOutcome.Partial
            else -> IncrementalDiscoveryOutcome.Failed
        }
}

/** The two readers share facts for an open sheet, without sharing chain expansion. */
internal class GalleryVersionData(
    private val seed: GalleryVersionSeed,
    referer: String?,
    private val requestMetadata: suspend (List<GalleryVersionRef>) -> List<GalleryVersionMetadata> = { EhEngine.getGalleryVersionMetadata(it, referer) },
    private val requestGnd: suspend (GalleryVersionRef) -> GalleryVersionCandidates = { EhEngine.getGalleryVersionCandidates(it, referer) },
) {
    private val rows = ConcurrentHashMap<GalleryVersionRef, GalleryVersionMetadata>()
    private val lists = ConcurrentHashMap<GalleryVersionRef, GalleryVersionCandidates>()
    private val gndLock = Mutex()

    suspend fun metadata(refs: List<GalleryVersionRef>): List<GalleryVersionMetadata> = requestMetadata(refs).also { result ->
        result.forEach { row ->
            val ref = row.node?.ref ?: return@forEach
            if (ref.canRequest && ref in refs && row.rowStatus == GalleryVersionRowStatus.VALID) rows[ref] = row
        }
    }

    suspend fun gnd(first: GalleryVersionRef): GalleryVersionCandidates = gndLock.withLock {
        lists[first]?.let { return@withLock it }
        requestGnd(first).also { if (it.found) lists[first] = it }
    }

    private fun firstOf(ref: GalleryVersionRef): GalleryVersionRef? {
        val first = rows[ref]?.first?.ref ?: return null
        return first.takeIf { it.canRequest }
            ?: sequenceOf(seed.viewed.ref, ref).plus(rows.keys.asSequence()).filter { it.gid == first.gid && it.canRequest }.distinct().singleOrNull()
    }

    private fun knownFirst(target: GalleryVersionRef): GalleryVersionRef? {
        firstOf(target)?.let { return it }
        val viewed = seed.viewed.ref
        val first = firstOf(viewed) ?: return null
        val viewedRow = rows[viewed]
        return first.takeIf {
            target == first || target == viewed || target == viewedRow?.latest?.ref || target == viewedRow?.node?.parent?.ref ||
                seed.newer.any { node -> node.ref == target } || lists[first]?.items?.any { node -> node.ref == target } == true
        }
    }

    suspend fun incrementalCandidates(target: GalleryVersionRef): IncrementalDiscovery {
        if (!target.canRequest) return IncrementalDiscovery(issue = IncrementalDiscoveryIssue.First)
        val first = knownFirst(target) ?: run {
            runSuspendCatching { metadata(listOf(target)) }.onFailure { logcat("IncrementalDownload", it) }
            knownFirst(target)
        }
        if (first == null) {
            val viewed = seed.viewed
            val known = if (target == viewed.ref || seed.newer.any { it.ref == target }) listOf(viewed) + seed.newer else emptyList()
            return incrementalDiscovery(target, known, IncrementalDiscoveryIssue.First)
        }

        if (first == seed.viewed.ref && seed.newer.isNotEmpty()) {
            return incrementalDiscovery(target, listOf(GalleryVersionNode(first)) + seed.newer)
        }
        // A complete API row can prove this is the only version without fetching a GND section.
        val latest = rows[first]?.latest?.ref
        if (target == first && latest == first) return IncrementalDiscovery()

        val listing = runSuspendCatching { gnd(first) }.onFailure { logcat("IncrementalDownload", it) }.getOrNull()
        val listed = listing?.items.orEmpty()
        val expected = listOfNotNull(target.takeUnless { it == first }, latest?.takeUnless { it.gid == first.gid })
        val complete = listing?.found == true && expected.all { ref ->
            listed.any { it.ref.gid == ref.gid && (!ref.canRequest || it.ref == ref) }
        }
        val known = if (complete) {
            emptyList()
        } else {
            rows.values.mapNotNull { row ->
                row.node?.takeIf { firstOf(it.ref) == first }
            }
        }
        return incrementalDiscovery(
            target,
            listOf(GalleryVersionNode(first)) + listed + known,
            if (complete) null else IncrementalDiscoveryIssue.Gnd,
        ).also { discovery ->
            if (discovery.issue != null && listing?.found == true) lists.remove(first, listing)
        }
    }

    private fun incrementalDiscovery(
        target: GalleryVersionRef,
        nodes: List<GalleryVersionNode>,
        issue: IncrementalDiscoveryIssue? = null,
    ): IncrementalDiscovery {
        val byGid = nodes.filter { it.ref.gid != target.gid }.groupBy { it.ref.gid }
        val candidates = byGid.values.mapNotNull { versions ->
            val node = versions.distinctBy { it.ref }.singleOrNull()?.takeIf { it.ref.canRequest } ?: return@mapNotNull null
            rows[node.ref]?.node ?: node
        }
        val problems = issue ?: IncrementalDiscoveryIssue.Gnd.takeIf { candidates.size != byGid.size }
        return IncrementalDiscovery(candidates, problems)
    }
}
