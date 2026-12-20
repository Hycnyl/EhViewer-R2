// Copyright 2026 Hycnyl. SPDX-License-Identifier: GPL-3.0-or-later
package com.hippo.ehviewer.download

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job

// The monitor protects bookkeeping only. No I/O, queue callback or suspension runs under
// it. Queue requests for other GIDs never wait for a long export; readers of the same
// gallery wait until its export completes. A cancelling job remains busy until completed.
internal class GalleryWorkGate {
    private class Entry {
        var users = 0
        var idleUsers: CompletableDeferred<Unit>? = null
        var export: CompletableDeferred<Unit>? = null
        val jobs = mutableSetOf<Job>()
    }

    private val entries = mutableMapOf<Long, Entry>()

    private fun cleanup(gid: Long, entry: Entry) {
        if (entry.users == 0 && entry.export == null && entry.jobs.isEmpty()) entries.remove(gid)
    }

    fun observe(gid: Long, job: Job) {
        val entry = synchronized(entries) {
            entries.getOrPut(gid, ::Entry).also { if (!it.jobs.add(job)) return }
        }
        job.invokeOnCompletion {
            synchronized(entries) {
                entry.jobs.remove(job)
                cleanup(gid, entry)
            }
        }
    }

    private fun leave(gid: Long, entry: Entry) {
        val idle = synchronized(entries) {
            entry.users--
            val idle = if (entry.users == 0) entry.idleUsers.also { entry.idleUsers = null } else null
            cleanup(gid, entry)
            idle
        }
        idle?.complete(Unit)
    }

    suspend fun withDownload(gid: Long, action: suspend () -> Unit): Boolean {
        val entry = synchronized(entries) {
            val entry = entries.getOrPut(gid, ::Entry)
            if (entry.export != null) return false
            entry.users++
            entry
        }
        try {
            action()
            return true
        } finally {
            leave(gid, entry)
        }
    }

    suspend fun <T> withReader(gid: Long, action: () -> T): T {
        while (true) {
            val (entry, pending) = synchronized(entries) {
                val entry = entries.getOrPut(gid, ::Entry)
                val pending = entry.export
                if (pending == null) entry.users++
                entry to pending
            }
            if (pending != null) {
                pending.await()
                continue
            }
            try {
                return action()
            } finally {
                leave(gid, entry)
            }
        }
    }

    suspend fun <T> withAvailableExports(
        gids: Collection<Long>,
        isIdle: suspend (Long) -> Boolean,
        action: suspend (Set<Long>) -> T,
    ): T {
        val claims = synchronized(entries) {
            gids.distinct().sorted().mapNotNull { gid ->
                val entry = entries.getOrPut(gid, ::Entry)
                if (entry.export != null || entry.users != 0 || entry.jobs.any { !it.isCompleted }) null else gid to reserve(entry)
            }
        }
        try {
            val idle = claims.map { it.first }.filter { isIdle(it) }.toSet()
            val quiet = synchronized(entries) { idle.filterTo(mutableSetOf()) { gid -> entries.getValue(gid).jobs.none { !it.isCompleted } } }
            return action(quiet)
        } finally {
            release(claims)
        }
    }

    // Removal may stop a live download. Wait only for other exclusive operations,
    // then block new readers and queue requests until the selected files are removed.
    suspend fun <T> withRemoval(gids: Collection<Long>, action: suspend () -> T): T {
        val sorted = gids.distinct().sorted()
        while (true) {
            val (waiting, claims) = synchronized(entries) {
                val waiting = sorted.mapNotNull { entries[it]?.export }
                waiting to if (waiting.isEmpty()) sorted.map { it to reserve(entries.getOrPut(it, ::Entry)) } else emptyList()
            }
            if (waiting.isNotEmpty()) {
                waiting.forEach { it.await() }
                continue
            }
            try {
                val entering = synchronized(entries) {
                    sorted.mapNotNull { gid ->
                        val entry = entries.getValue(gid)
                        if (entry.users == 0) null else entry.idleUsers ?: CompletableDeferred<Unit>().also { entry.idleUsers = it }
                    }
                }
                entering.forEach { it.await() }
                return action()
            } finally {
                release(claims)
            }
        }
    }

    private fun reserve(entry: Entry) = CompletableDeferred<Unit>().also { entry.export = it }

    private fun release(claims: List<Pair<Long, CompletableDeferred<Unit>>>) {
        synchronized(entries) {
            claims.forEach { (gid, _) ->
                val entry = entries.getValue(gid)
                entry.export = null
                cleanup(gid, entry)
            }
        }
        claims.forEach { (_, claim) -> claim.complete(Unit) }
    }

    suspend fun <T> withExport(gid: Long, busyMessage: String, isIdle: suspend () -> Boolean, action: suspend () -> T): T {
        val claim = synchronized(entries) {
            val entry = entries.getOrPut(gid, ::Entry)
            if (entry.export != null || entry.users != 0 || entry.jobs.any { !it.isCompleted }) throw GalleryBusyException(busyMessage)
            reserve(entry)
        }
        try {
            if (!isIdle()) throw GalleryBusyException(busyMessage)
            synchronized(entries) { if (entries.getValue(gid).jobs.any { !it.isCompleted }) throw GalleryBusyException(busyMessage) }
            return action()
        } finally {
            release(listOf(gid to claim))
        }
    }
}

internal class GalleryBusyException(message: String) : IllegalStateException(message)

internal val galleryWorkGate = GalleryWorkGate()
