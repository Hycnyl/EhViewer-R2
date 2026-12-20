// Copyright 2026 Hycnyl. SPDX-License-Identifier: GPL-3.0-or-later
package com.hippo.ehviewer.download

import com.ehviewer.core.database.model.DownloadInfo
import com.ehviewer.core.files.mkdirs
import com.ehviewer.core.util.logcat
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.spider.COMIC_INFO_FILE
import com.hippo.ehviewer.spider.SpiderInfo
import com.hippo.ehviewer.spider.SpiderInfoFetch
import com.hippo.ehviewer.spider.SpiderInfoFile
import com.hippo.ehviewer.spider.SpiderQueen.Companion.SPIDER_INFO_FILENAME
import com.hippo.ehviewer.spider.authoritativePages
import com.hippo.ehviewer.spider.encodeForStorage
import com.hippo.ehviewer.spider.fetchSpiderInfo
import com.hippo.ehviewer.spider.isGalleryPageToken
import com.hippo.ehviewer.spider.mergeMissingFrom
import com.hippo.ehviewer.spider.readCachedSpiderInfo
import com.hippo.ehviewer.spider.readFromCache
import com.hippo.ehviewer.spider.saveToCache
import com.hippo.ehviewer.spider.storedSpiderInfoSources
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import moe.tarsin.coroutines.runSuspendCatching
import okio.Path

internal data class SpiderInfoRefreshTarget(
    val registration: DownloadInfo,
    val token: String,
    val dirname: String?,
    val title: String,
) {
    val gid = registration.gid
}

internal enum class SpiderInfoRefreshProblem {
    Active,
    Directory,
    Identity,
    Request,
    Partial,
    Storage,
    Cache,
}

internal class SpiderInfoRefreshBlocked(val problem: SpiderInfoRefreshProblem) : IllegalStateException()

internal enum class SpiderInfoRefreshResult { Complete, Partial, Unavailable, Deferred }

internal data class SpiderInfoRefreshOutcome(
    val result: SpiderInfoRefreshResult,
    val created: Boolean = false,
    val issue: SpiderInfoRefreshProblem? = null,
)

internal enum class SpiderInfoRefreshPhase { Running, Cancelling, Finished, Cancelled, Failed }

internal data class SpiderInfoRefreshIssue(val gid: Long, val title: String, val reason: SpiderInfoRefreshProblem)

internal data class SpiderInfoRefreshState(
    val phase: SpiderInfoRefreshPhase = SpiderInfoRefreshPhase.Running,
    val total: Int = 0,
    val current: String? = null,
    val processed: Int = 0,
    val complete: Int = 0,
    val created: Int = 0,
    val partial: Int = 0,
    val unavailable: Int = 0,
    val deferred: Int = 0,
    val issues: List<SpiderInfoRefreshIssue> = emptyList(),
) {
    val active get() = phase == SpiderInfoRefreshPhase.Running || phase == SpiderInfoRefreshPhase.Cancelling
}

internal object SpiderInfoRefresh {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var job: Job? = null
    private val mutableState = MutableStateFlow<SpiderInfoRefreshState?>(null)
    val state = mutableState.asStateFlow()

    @Synchronized
    fun start() {
        if (job?.isCompleted == false) return
        mutableState.value = SpiderInfoRefreshState()
        val worker = scope.launch(start = CoroutineStart.LAZY) {
            runSuspendCatching { refreshDownloads() }.onFailure {
                logcat("SpiderInfoRefresh", it)
                mutableState.update { state -> state?.copy(phase = SpiderInfoRefreshPhase.Failed) }
            }
        }
        job = worker
        worker.invokeOnCompletion { cause ->
            synchronized(this) {
                if (job === worker) {
                    mutableState.update { previous ->
                        previous?.copy(
                            phase = when {
                                cause is CancellationException -> SpiderInfoRefreshPhase.Cancelled
                                cause != null || previous.phase == SpiderInfoRefreshPhase.Failed -> SpiderInfoRefreshPhase.Failed
                                else -> SpiderInfoRefreshPhase.Finished
                            },
                            current = null,
                        )
                    }
                    job = null
                }
            }
        }
        worker.start()
    }

    @Synchronized
    fun cancel() {
        job?.takeIf { it.isActive }?.let {
            mutableState.update { previous -> previous?.copy(phase = SpiderInfoRefreshPhase.Cancelling) }
            it.cancel()
        }
    }

    private suspend fun refreshDownloads() {
        val (root, targets) = DownloadManager.snapshotSpiderInfoRefresh()
        mutableState.update { it?.copy(total = targets.size) }
        val interval = maxOf(1.seconds, Settings.downloadDelay.value.milliseconds)
        var lastRequest: TimeMark? = null
        val postponed = mutableListOf<SpiderInfoRefreshTarget>()

        suspend fun handle(target: SpiderInfoRefreshTarget, allowPostpone: Boolean) {
            currentCoroutineContext().ensureActive()
            mutableState.update { it?.copy(current = target.title.ifBlank { target.gid.toString() }) }
            val outcome = refreshSpiderInfoDownload(root, target, allowPostpone) { gid, token ->
                fetchSpiderInfo(gid, token, beforeRequest = {
                    lastRequest?.let { delay(interval - it.elapsedNow()) }
                    lastRequest = TimeSource.Monotonic.markNow()
                })
            }
            if (outcome == null) {
                postponed += target
            } else {
                mutableState.update { it?.withOutcome(target, outcome) }
            }
        }

        targets.forEach { handle(it, allowPostpone = true) }
        postponed.forEach { handle(it, allowPostpone = false) }
    }
}

private fun SpiderInfoRefreshState.withOutcome(target: SpiderInfoRefreshTarget, outcome: SpiderInfoRefreshOutcome): SpiderInfoRefreshState = copy(
    processed = processed + 1,
    complete = complete + if (outcome.result == SpiderInfoRefreshResult.Complete) 1 else 0,
    created = created + if (outcome.created) 1 else 0,
    partial = partial + if (outcome.result == SpiderInfoRefreshResult.Partial) 1 else 0,
    unavailable = unavailable + if (outcome.result == SpiderInfoRefreshResult.Unavailable) 1 else 0,
    deferred = deferred + if (outcome.result == SpiderInfoRefreshResult.Deferred) 1 else 0,
    issues = outcome.issue?.let { issues + SpiderInfoRefreshIssue(target.gid, target.title, it) } ?: issues,
)

internal suspend fun refreshSpiderInfoDownload(
    root: Path,
    target: SpiderInfoRefreshTarget,
    postponeIfBusy: Boolean = false,
    fetch: suspend (Long, String) -> SpiderInfoFetch,
): SpiderInfoRefreshOutcome? {
    val token = runSuspendCatching {
        DownloadManager.withSpiderInfoRefreshTarget(root, target) { directory, _ ->
            resolveRefreshIdentity(
                directory,
                target,
                local = { SpiderInfoFile(directory / SPIDER_INFO_FILENAME).info },
                cached = { readFromCache(target.gid) },
            ).token
        }
    }.getOrElse {
        if (postponeIfBusy && it is GalleryBusyException) return null
        return deferredRefresh(it)
    }

    val remote = runSuspendCatching { fetch(target.gid, token) }.getOrElse {
        logcat("SpiderInfoRefresh", it)
        return SpiderInfoRefreshOutcome(SpiderInfoRefreshResult.Unavailable, issue = SpiderInfoRefreshProblem.Request)
    }
    remote.failure?.let { logcat("SpiderInfoRefresh", it) }
    val incoming = remote.info
    if (incoming.gid != target.gid || incoming.token != token || incoming.authoritativePages == 0 || incoming.pTokenMap.isEmpty()) {
        return SpiderInfoRefreshOutcome(
            SpiderInfoRefreshResult.Unavailable,
            issue = if (remote.failure == null) SpiderInfoRefreshProblem.Partial else SpiderInfoRefreshProblem.Request,
        )
    }

    val context = currentCoroutineContext()
    val checkpoint = {
        context.ensureActive()
        if (root != downloadLocation) throw SpiderInfoRefreshBlocked(SpiderInfoRefreshProblem.Directory)
    }
    return runSuspendCatching {
        DownloadManager.withSpiderInfoRefreshTarget(root, target) { directory, directoryExists ->
            checkpoint()
            val file = SpiderInfoFile(directory / SPIDER_INFO_FILENAME)
            val cache by lazy(LazyThreadSafetyMode.NONE) { readCachedSpiderInfo(target.gid) }
            val identity = resolveRefreshIdentity(directory, target, local = { file.info }, cached = { cache?.first })
            if (token != identity.token) throw SpiderInfoRefreshBlocked(SpiderInfoRefreshProblem.Identity)

            val complete = remote.complete
            val updated = if (complete) {
                incoming
            } else {
                val sources = storedSpiderInfoSources(target.gid, token, file, cache)
                val previousTotal = sources.firstOrNull()?.authoritativePages ?: 0
                if (previousTotal != 0 && previousTotal != incoming.authoritativePages) {
                    return@withSpiderInfoRefreshTarget SpiderInfoRefreshOutcome(
                        SpiderInfoRefreshResult.Unavailable,
                        issue = SpiderInfoRefreshProblem.Partial,
                    )
                }
                incoming.mergeMissingFrom(sources)
            }
            val bytes = updated.encodeForStorage()
            val created = !file.existed
            checkpoint()
            val wroteFile = runSuspendCatching {
                if (!directoryExists) directory.mkdirs()
                file.writeSafely(updated, bytes, repairIdentity = complete && identity.canRepair, checkpoint = checkpoint)
            }.onFailure { logcat("SpiderInfoRefresh", it) }.isSuccess
            val cached = updated.saveToCache(bytes)
            if (!wroteFile) {
                SpiderInfoRefreshOutcome(SpiderInfoRefreshResult.Deferred, issue = SpiderInfoRefreshProblem.Storage)
            } else if (complete) {
                SpiderInfoRefreshOutcome(
                    SpiderInfoRefreshResult.Complete,
                    created = created,
                    issue = SpiderInfoRefreshProblem.Cache.takeUnless { cached },
                )
            } else {
                SpiderInfoRefreshOutcome(SpiderInfoRefreshResult.Partial, created = created, issue = SpiderInfoRefreshProblem.Partial)
            }
        }
    }.getOrElse(::deferredRefresh)
}

private data class RefreshIdentity(val token: String, val canRepair: Boolean)

private suspend fun resolveRefreshIdentity(
    directory: Path,
    target: SpiderInfoRefreshTarget,
    local: () -> SpiderInfo?,
    cached: () -> SpiderInfo?,
): RefreshIdentity {
    val folderGid = directory.name.substringBefore('-').toLongOrNull()
    val comic = readDirectoryIdentity(null, directory / COMIC_INFO_FILE)
    val registered = target.token.takeIf { it.isGalleryPageToken() }
    val linked = comic?.token
    if ((folderGid != null && folderGid != target.gid) || (comic != null && comic.gid != target.gid) ||
        (registered != null && linked != null && linked != registered)
    ) {
        throw SpiderInfoRefreshBlocked(SpiderInfoRefreshProblem.Identity)
    }
    val known = registered ?: linked
    if (known != null) return RefreshIdentity(known, registered != null && linked == registered)
    if (folderGid != target.gid) throw SpiderInfoRefreshBlocked(SpiderInfoRefreshProblem.Identity)

    val sidecarToken = local()?.takeIf { it.gid == target.gid && it.token.isGalleryPageToken() }?.token
    val cachedToken = cached()?.takeIf { it.gid == target.gid && it.token.isGalleryPageToken() }?.token
    if (sidecarToken != null && cachedToken != null && sidecarToken != cachedToken) {
        throw SpiderInfoRefreshBlocked(SpiderInfoRefreshProblem.Identity)
    }
    val token = sidecarToken ?: cachedToken ?: throw SpiderInfoRefreshBlocked(SpiderInfoRefreshProblem.Identity)
    return RefreshIdentity(token, canRepair = false)
}

private fun deferredRefresh(error: Throwable): SpiderInfoRefreshOutcome {
    val issue = when (error) {
        is GalleryBusyException -> SpiderInfoRefreshProblem.Active
        is SpiderInfoRefreshBlocked -> error.problem
        else -> {
            logcat("SpiderInfoRefresh", error)
            SpiderInfoRefreshProblem.Storage
        }
    }
    return SpiderInfoRefreshOutcome(SpiderInfoRefreshResult.Deferred, issue = issue)
}
