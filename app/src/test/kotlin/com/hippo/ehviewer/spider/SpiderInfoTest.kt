// Copyright 2026 Hycnyl. SPDX-License-Identifier: GPL-3.0-or-later
package com.hippo.ehviewer.spider

import com.ehviewer.core.model.GalleryPreviewList
import com.ehviewer.core.model.V1GalleryPreview
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SpiderInfoTest {
    private fun token(page: Int) = page.toString(16).padStart(10, '0')

    private fun preview(total: Int, positions: IntRange) = GalleryPreviewList(
        positions.map { V1GalleryPreview("", it, token(it)) },
        total,
    )

    @Test
    fun legacySidecarStillSuppliesPageTokensForReuse() {
        val metadata = requireNotNull(decodeCompatibleSpiderInfo("VERSION 2\n0\n420005\nabcdef1234\n0\n1\n40\n3\n0 0123456789\n".encodeToByteArray()))
        assertEquals(420005L, metadata.gid)
        assertEquals(3, metadata.authoritativePages)
        assertEquals(40, metadata.previewPerPage)
        assertEquals(mapOf(0 to "0123456789"), metadata.pTokenMap)
    }

    @Test
    fun completeMpvListIsVerifiedAgainstTheGalleryTotal() = runBlocking {
        val calls = mutableListOf<String>()
        val result = fetchSpiderInfo(
            gid = 1,
            token = "abcdef1234",
            preferMpv = true,
            mpv = {
                calls += "mpv"
                (0..6).map(::token)
            },
            preview = {
                calls += "preview $it"
                preview(7, 0..2)
            },
        )
        assertTrue(result.complete)
        assertEquals(3, result.info.previewPerPage)
        assertEquals(listOf("mpv", "preview 0"), calls)
        assertEquals(token(6), result.info.pTokenMap[6])
    }

    @Test
    fun trustedMpvCanSkipPreviewAndKeepAvailableTokensWhenPreviewFails() = runBlocking {
        val complete = fetchSpiderInfo(
            1,
            "abcdef1234",
            preferMpv = true,
            knownPages = 3,
            knownPreviewPerPage = 40,
            mpv = { (0..2).map(::token) },
            preview = { error("The MPV result already covers the known page range") },
        )
        assertTrue(complete.complete)
        assertEquals(40, complete.info.previewPerPage)

        val partial = fetchSpiderInfo(
            1,
            "abcdef1234",
            preferMpv = true,
            knownPages = 3,
            mpv = { listOf(token(0), "-", token(2)) },
            preview = { throw IOException("Offline after the MPV response") },
        )
        assertFalse(partial.complete)
        assertEquals(3, partial.info.authoritativePages)
        assertEquals(mapOf(0 to token(0), 2 to token(2)), partial.info.pTokenMap)
        assertTrue(partial.failure is IOException)
    }

    @Test
    fun incompleteMpvFallsBackToAbsolutePreviewPositionsAndActualCapacity() = runBlocking {
        for (capacity in listOf(3, 5)) {
            val pages = mutableListOf<Int>()
            val result = fetchSpiderInfo(
                gid = 2,
                token = "abcdef1234",
                preferMpv = true,
                mpv = { listOf("fffffffffe", "ffffffffff") },
                preview = {
                    pages += it
                    preview(11, it * capacity..minOf(10, (it + 1) * capacity - 1))
                },
            )
            assertTrue(result.complete)
            assertEquals(capacity, result.info.previewPerPage)
            assertEquals((0..10 / capacity).toList(), pages)
            assertEquals((0..10).associateWith(::token), result.info.pTokenMap)
        }
    }

    @Test
    fun previewFailureReturnsOnlyVerifiedPositionsAndCanMergeExistingTokens() = runBlocking {
        val result = fetchSpiderInfo(
            gid = 3,
            token = "abcdef1234",
            preferMpv = false,
            preview = {
                if (it == 2) throw IOException("Offline")
                preview(7, it * 3..it * 3 + 2)
            },
        )
        assertFalse(result.complete)
        assertTrue(result.failure is IOException)
        assertEquals((0..5).toSet(), result.info.pTokenMap.keys)
        val previous = SpiderInfo(3, "abcdef1234", 7, mutableMapOf(0 to "ffffffffff", 6 to "123456789a"))
        val merged = result.info.mergeMissingFrom(listOf(previous))
        assertEquals(token(0), merged.pTokenMap[0])
        assertEquals("123456789a", merged.pTokenMap[6])
    }

    @Test
    fun cancelledNetworkRequestIsPropagated() {
        assertThrows(CancellationException::class.java) {
            runBlocking {
                fetchSpiderInfo(7, "abcdef1234", preferMpv = true, mpv = { throw CancellationException() })
            }
        }
    }

    @Test
    fun preservesRescueBoundsAndDiscardsTokensFromOtherIdentitiesOrTotals() {
        val rescue = SpiderInfo(9, "abcdef1234", 0, mutableMapOf(6 to token(6)), cachedPageCount = 7)
        val copy = decodeSpiderInfo(rescue.mergeMissingFrom(emptyList()).encodeForStorage())
        assertEquals(0, copy.pages)
        assertEquals(7, copy.cachedPageCount)
        assertEquals(rescue.pTokenMap, copy.pTokenMap)

        val other = SpiderInfo(9, "23456789ab", 7, mutableMapOf(1 to token(1)))
        val oldTotal = SpiderInfo(9, "abcdef1234", 6, mutableMapOf(2 to token(2)))
        val fresh = SpiderInfo(9, "abcdef1234", 7, mutableMapOf(0 to token(0)))
        assertEquals(fresh.pTokenMap, fresh.mergeMissingFrom(listOf(other)).pTokenMap)
        assertEquals(fresh.pTokenMap, fresh.mergeMissingFrom(listOf(oldTotal)).pTokenMap)
        val verified = rescue.mergeMissingFrom(listOf(oldTotal))
        assertEquals(6, verified.authoritativePages)
        assertEquals(oldTotal.pTokenMap, verified.pTokenMap)

        val invalid = SpiderInfo(9, "abcdef1234", 7, mutableMapOf(0 to "invalid", 7 to token(7)))
        assertEquals(fresh.pTokenMap, invalid.mergeMissingFrom(listOf(fresh)).pTokenMap)
    }

    @Test
    fun authoritativeTotalAndTokensOutrankLargerRescueMetadata() {
        val rescue = SpiderInfo(9, "abcdef1234", 0, mutableMapOf(0 to "123456789a", 599 to token(599), 649 to token(649)), cachedPageCount = 650)
        val authoritative = SpiderInfo(9, "abcdef1234", 600, mutableMapOf(0 to token(0)), previewPerPage = 40)

        val merged = rescue.mergeMissingFrom(listOf(authoritative))
        assertEquals(600, merged.pages)
        assertEquals(0, merged.cachedPageCount)
        assertEquals(mapOf(0 to token(0), 599 to token(599)), merged.pTokenMap)
        assertEquals(40, merged.previewPerPage)
        assertTrue(merged.sameStoredMetadata(authoritative.mergeMissingFrom(listOf(rescue))))
    }

    @Test
    fun twoRescueCopiesKeepTheUnionAndTheLargerReadingRange() {
        val newer = SpiderInfo(9, "abcdef1234", 54, mutableMapOf(0 to token(0)), cachedPageCount = 54)
        val older = SpiderInfo(9, "abcdef1234", 0, mutableMapOf(0 to "123456789a", 69 to token(69)), cachedPageCount = 70)
        val merged = newer.mergeMissingFrom(listOf(older))
        assertEquals(0, merged.pages)
        assertEquals(70, merged.cachedPageCount)
        assertEquals(mapOf(0 to token(0), 69 to token(69)), merged.pTokenMap)
    }
}
