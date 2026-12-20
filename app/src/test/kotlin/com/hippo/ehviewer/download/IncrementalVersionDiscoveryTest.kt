// Copyright 2026 Hycnyl. SPDX-License-Identifier: GPL-3.0-or-later
package com.hippo.ehviewer.download

import com.hippo.ehviewer.client.data.GalleryVersionCandidates
import com.hippo.ehviewer.client.data.GalleryVersionData
import com.hippo.ehviewer.client.data.GalleryVersionLink
import com.hippo.ehviewer.client.data.GalleryVersionMetadata
import com.hippo.ehviewer.client.data.GalleryVersionNode
import com.hippo.ehviewer.client.data.GalleryVersionRef
import com.hippo.ehviewer.client.data.GalleryVersionSeed
import com.hippo.ehviewer.client.data.IncrementalDiscoveryIssue
import com.hippo.ehviewer.client.data.IncrementalDiscoveryOutcome
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class IncrementalVersionDiscoveryTest {
    private val first = GalleryVersionRef(11, "1111111111")
    private val middle = GalleryVersionRef(22, "2222222222")
    private val latest = GalleryVersionRef(33, "3333333333")

    @Test
    fun coldDiscoveryRequestsOnlyTheTargetMetadataAndFirstHtml() = runBlocking {
        val apiCalls = mutableListOf<List<GalleryVersionRef>>()
        val htmlCalls = mutableListOf<GalleryVersionRef>()
        val data = GalleryVersionData(
            GalleryVersionSeed(GalleryVersionNode(latest)),
            referer = null,
            requestMetadata = { refs ->
                apiCalls += refs
                listOf(GalleryVersionMetadata(latest.gid, GalleryVersionNode(latest), first = GalleryVersionLink.to(first)))
            },
            requestGnd = { ref ->
                htmlCalls += ref
                GalleryVersionCandidates(true, listOf(GalleryVersionNode(middle), GalleryVersionNode(latest)))
            },
        )

        assertEquals(listOf(first, middle), data.incrementalCandidates(latest).candidates.map { it.ref })
        assertEquals(listOf(middle, latest), data.incrementalCandidates(first).candidates.map { it.ref })
        assertEquals(listOf(first, latest), data.incrementalCandidates(middle).candidates.map { it.ref })
        assertEquals(listOf(listOf(latest)), apiCalls)
        assertEquals(listOf(first), htmlCalls)
    }

    @Test
    fun discoveryReusesFactsFromTheSheetAndIgnoresAmbiguousIdentities() = runBlocking {
        val target = GalleryVersionNode(middle, pages = 12)
        val apiCalls = mutableListOf<List<GalleryVersionRef>>()
        var htmlCalls = 0
        val data = GalleryVersionData(
            GalleryVersionSeed(target),
            referer = null,
            requestMetadata = { refs ->
                apiCalls += refs
                listOf(GalleryVersionMetadata(middle.gid, target, first = GalleryVersionLink.to(first)))
            },
            requestGnd = {
                htmlCalls++
                GalleryVersionCandidates(
                    true,
                    listOf(target, GalleryVersionNode(latest), GalleryVersionNode(latest.copy(token = "aaaaaaaaaa")), GalleryVersionNode(GalleryVersionRef(44, null))),
                )
            },
        )

        data.metadata(listOf(middle))
        data.gnd(first)
        assertEquals(listOf(first), data.incrementalCandidates(middle).candidates.map { it.ref })
        assertEquals(listOf(listOf(middle)), apiCalls)
        assertEquals(1, htmlCalls)
    }

    @Test
    fun aDifferentApiTokenCannotProveTheTargetsFirstGallery() = runBlocking {
        val data = GalleryVersionData(
            GalleryVersionSeed(GalleryVersionNode(middle)),
            referer = null,
            requestMetadata = {
                listOf(GalleryVersionMetadata(middle.gid, GalleryVersionNode(middle.copy(token = "aaaaaaaaaa")), first = GalleryVersionLink.to(first)))
            },
            requestGnd = { error("A source list requires a verified First") },
        )
        val failure = data.incrementalCandidates(middle)
        assertEquals(IncrementalDiscoveryOutcome.Failed, failure.outcome)
        assertEquals(IncrementalDiscoveryIssue.First, failure.issue)
    }

    @Test
    fun aFailedOrMissingGndKeepsVerifiedCandidatesAndCanBeRetried() = runBlocking {
        var calls = 0
        val data = GalleryVersionData(
            GalleryVersionSeed(GalleryVersionNode(middle)),
            referer = null,
            requestMetadata = {
                listOf(GalleryVersionMetadata(middle.gid, GalleryVersionNode(middle), first = GalleryVersionLink.to(first)))
            },
            requestGnd = {
                when (++calls) {
                    1 -> throw IOException("Fixture network failure")
                    2 -> GalleryVersionCandidates(found = false)
                    3 -> GalleryVersionCandidates(found = true)
                    else -> GalleryVersionCandidates(true, listOf(GalleryVersionNode(middle)))
                }
            },
        )
        repeat(3) {
            val partial = data.incrementalCandidates(middle)
            assertEquals(IncrementalDiscoveryOutcome.Partial, partial.outcome)
            assertEquals(IncrementalDiscoveryIssue.Gnd, partial.issue)
            assertEquals(listOf(first), partial.candidates.map { it.ref })
            assertEquals(IncrementalDiscoveryOutcome.Failed, partial.copy(candidates = emptyList()).outcome)
        }

        val complete = data.incrementalCandidates(middle)
        assertEquals(IncrementalDiscoveryOutcome.Complete, complete.outcome)
        assertEquals(IncrementalDiscoveryOutcome.Empty, complete.copy(candidates = emptyList()).outcome)
    }

    @Test
    fun aSingleVerifiedVersionDoesNotNeedAListing() = runBlocking {
        val data = GalleryVersionData(
            GalleryVersionSeed(GalleryVersionNode(first)),
            referer = null,
            requestMetadata = {
                listOf(GalleryVersionMetadata(first.gid, GalleryVersionNode(first), GalleryVersionLink.to(first), GalleryVersionLink.to(first)))
            },
            requestGnd = { error("There are no other versions") },
        )
        assertEquals(IncrementalDiscoveryOutcome.Empty, data.incrementalCandidates(first).outcome)
    }

    @Test
    fun cancellationDuringGndRemainsCancellation() {
        val data = GalleryVersionData(
            GalleryVersionSeed(GalleryVersionNode(middle)),
            referer = null,
            requestMetadata = {
                listOf(GalleryVersionMetadata(middle.gid, GalleryVersionNode(middle), first = GalleryVersionLink.to(first)))
            },
            requestGnd = { throw CancellationException("Cancelled by the fixture") },
        )
        assertThrows(CancellationException::class.java) { runBlocking { data.incrementalCandidates(middle) } }
    }
}
