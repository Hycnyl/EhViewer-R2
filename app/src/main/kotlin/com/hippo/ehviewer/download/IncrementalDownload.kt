// Copyright 2026 Hycnyl. SPDX-License-Identifier: GPL-3.0-or-later
package com.hippo.ehviewer.download

import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.ehviewer.core.database.model.DownloadInfo
import com.ehviewer.core.files.exists
import com.ehviewer.core.files.isDirectory
import com.ehviewer.core.files.metadataOrNull
import com.ehviewer.core.files.mkdirs
import com.ehviewer.core.i18n.R
import com.ehviewer.core.model.BaseGalleryInfo
import com.ehviewer.core.util.logcat
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.client.EhUtils
import com.hippo.ehviewer.client.data.GalleryVersionNode
import com.hippo.ehviewer.client.data.GalleryVersionRef
import com.hippo.ehviewer.client.data.IncrementalDiscovery
import com.hippo.ehviewer.client.data.IncrementalDiscoveryIssue
import com.hippo.ehviewer.client.data.IncrementalDiscoveryOutcome
import com.hippo.ehviewer.spider.COMIC_INFO_FILE
import com.hippo.ehviewer.spider.IndexedDownloadPages
import com.hippo.ehviewer.spider.MAX_RESCUE_PAGES
import com.hippo.ehviewer.spider.SpiderDen
import com.hippo.ehviewer.spider.SpiderInfo
import com.hippo.ehviewer.spider.SpiderInfoFetch
import com.hippo.ehviewer.spider.SpiderInfoFile
import com.hippo.ehviewer.spider.SpiderQueen.Companion.SPIDER_INFO_FILENAME
import com.hippo.ehviewer.spider.authoritativePages
import com.hippo.ehviewer.spider.encodeForStorage
import com.hippo.ehviewer.spider.fetchSpiderInfo
import com.hippo.ehviewer.spider.hasIncrementalCachedPage
import com.hippo.ehviewer.spider.indexDownloadPages
import com.hippo.ehviewer.spider.localCandidate
import com.hippo.ehviewer.spider.mergeMissingFrom
import com.hippo.ehviewer.spider.readCachedSpiderInfo
import com.hippo.ehviewer.spider.recoverDownloadPageCopies
import com.hippo.ehviewer.spider.sameStoredMetadata
import com.hippo.ehviewer.spider.saveToCache
import com.hippo.ehviewer.spider.storedSpiderInfoSources
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import moe.tarsin.coroutines.runSuspendCatching
import okio.Path
import splitties.init.appCtx

internal enum class IncrementalStep { Prepare, Preview, Execute }

internal enum class IncrementalPhase(val step: IncrementalStep? = null) {
    Versions(IncrementalStep.Prepare),
    DiscoveryFailed(IncrementalStep.Prepare),
    NoSource(IncrementalStep.Prepare),
    Matching(IncrementalStep.Preview),
    AnalysisFailed(IncrementalStep.Preview),
    Review(IncrementalStep.Preview),
    Rechecking(IncrementalStep.Execute),
    Copying(IncrementalStep.Execute),
    Queueing(IncrementalStep.Execute),
    Queued,
    TargetFinished,
    OrdinaryDownload,
    Cancelled,
    Busy,
    Failed,
}

internal data class IncrementalSourcePreview(val ref: GalleryVersionRef, val title: String, val state: Int)

internal data class IncrementalEstimate(val total: Int, val existing: Int, val reuse: Int) {
    val download get() = total - existing - reuse

    fun needsReview(current: IncrementalEstimate): Boolean {
        if (current.existing == current.total) return false
        // Gaining pages locally can replace planned copies without adding network work.
        val lostReuse = reuse - current.reuse - (current.existing - existing).coerceAtLeast(0)
        val extraDownload = current.download - download
        return (reuse > 0 && current.reuse == 0) ||
            lostReuse >= reviewThreshold(reuse) || extraDownload >= reviewThreshold(download)
    }

    private fun reviewThreshold(pages: Int) = maxOf(3, (pages + 4) / 5)
}

internal data class IncrementalPreview(
    val sources: List<IncrementalSourcePreview>,
    val existing: Int,
    val planned: Int,
    val plannedWithoutPausing: Int,
    val total: Int,
    val incompleteDiscovery: Boolean = false,
    val incompleteAnalysis: Boolean = false,
    val planChanged: Boolean = false,
) {
    val sourcesNeedingPause get() = sources.filter { it.state.isQueuedDownload }.mapTo(mutableSetOf()) { it.ref }
    fun estimate(pauseSources: Boolean) = IncrementalEstimate(total, existing, if (pauseSources) planned else plannedWithoutPausing)
}

internal data class IncrementalStatus(
    val target: BaseGalleryInfo,
    val phase: IncrementalPhase = IncrementalPhase.Versions,
    val step: IncrementalStep = phase.step ?: IncrementalStep.Prepare,
    val preview: IncrementalPreview? = null,
    val planned: Int = 0,
    val reused: Int = 0,
    val remaining: Int = 0,
    val detail: String? = null,
    val discoveryIssue: IncrementalDiscoveryIssue? = null,
    val pausedSources: Int = 0,
    val targetPaused: Boolean = false,
    val decisionId: Int = 0,
) {
    val active get() = phase.step != null
    val canRunInBackground get() = phase == IncrementalPhase.Copying || phase == IncrementalPhase.Queueing
    val canRetry get() = phase == IncrementalPhase.DiscoveryFailed || phase == IncrementalPhase.AnalysisFailed
    val canDownloadNormally get() = canRetry || phase == IncrementalPhase.NoSource || phase == IncrementalPhase.Review
}

internal data class IncrementalRequest(
    val target: BaseGalleryInfo,
    val candidates: suspend () -> IncrementalDiscovery,
)

private sealed interface IncrementalDecision {
    data object Retry : IncrementalDecision
    data object Ordinary : IncrementalDecision
    data class Approve(val label: String?, val pause: Set<GalleryVersionRef>, val estimate: IncrementalEstimate) : IncrementalDecision
}

internal typealias IncrementalMetadataRequest = suspend (Long, String, Int, Int, suspend () -> Unit) -> SpiderInfoFetch
private typealias IncrementalFetch = suspend (Long, String, Int, Int) -> SpiderInfoFetch?

internal object IncrementalDownload {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val mutableState = MutableStateFlow<IncrementalStatus?>(null)
    val state = mutableState.asStateFlow()

    private var worker: Job? = null
    private var decision: CompletableDeferred<IncrementalDecision>? = null
    private var participants = emptySet<Long>()
    val active get() = state.value?.active == true

    @Synchronized
    fun start(
        request: IncrementalRequest,
        metadataRequest: IncrementalMetadataRequest = { gid, token, pages, previews, beforeRequest ->
            fetchSpiderInfo(gid, token, knownPages = pages, knownPreviewPerPage = previews, beforeRequest = beforeRequest)
        },
    ): Boolean {
        if (worker?.isCompleted == false) return false
        val target = request.target
        val registered = DownloadManager.getDownloadInfo(target.gid)
        if (!canAttemptIncrementalDownload(GalleryVersionRef(target.gid, target.token), registered?.token, registered?.state ?: DownloadInfo.STATE_INVALID)) return false
        mutableState.value = IncrementalStatus(target)
        participants = setOf(request.target.gid)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                prepare(request, metadataRequest)
            } catch (_: IncrementalTargetFinished) {
                update(IncrementalPhase.TargetFinished)
            } catch (_: IncrementalDestinationChanged) {
                update(IncrementalPhase.Failed, appCtx.getString(R.string.incremental_destination_changed))
            } catch (cancelled: CancellationException) {
                update(IncrementalPhase.Cancelled)
                throw cancelled
            } catch (_: GalleryBusyException) {
                update(if (target.downloadFinished()) IncrementalPhase.TargetFinished else IncrementalPhase.Busy)
            } catch (error: Exception) {
                logcat("IncrementalDownload", error)
                update(IncrementalPhase.Failed, error.localizedMessage)
            }
        }
        worker = job
        job.invokeOnCompletion {
            synchronized(this) {
                if (worker === job) {
                    if (active) update(IncrementalPhase.Cancelled)
                    worker = null
                    decision = null
                    participants = emptySet()
                }
            }
        }
        job.start()
        return true
    }

    @Synchronized
    fun cancel() {
        worker?.cancel()
    }

    @Synchronized
    fun approve(status: IncrementalStatus, label: String?, pauseSources: Boolean): Boolean {
        if (state.value !== status || status.phase != IncrementalPhase.Review) return false
        val preview = checkNotNull(status.preview)
        val estimate = preview.estimate(pauseSources)
        if (estimate.reuse == 0) return false
        val authorized = if (pauseSources) preview.sourcesNeedingPause else emptySet()
        return decision?.complete(IncrementalDecision.Approve(label, authorized, estimate)) == true
    }

    @Synchronized
    fun retry(status: IncrementalStatus): Boolean = state.value === status && status.canRetry &&
        decision?.complete(IncrementalDecision.Retry) == true

    @Synchronized
    fun downloadNormally(status: IncrementalStatus): Boolean = state.value === status && status.canDownloadNormally &&
        decision?.complete(IncrementalDecision.Ordinary) == true

    @Synchronized
    fun cancel(status: IncrementalStatus) {
        if (state.value?.target === status.target) worker?.cancel()
    }

    suspend fun cancelFor(gids: Set<Long>) {
        val job = synchronized(this) { worker?.takeIf { participants.any { it in gids } } }
        job?.cancelAndJoin()
    }

    suspend fun awaitCompletion() {
        synchronized(this) { worker }?.join()
    }

    private fun update(phase: IncrementalPhase, detail: String? = null) {
        mutableState.update { it?.copy(phase = phase, step = phase.step ?: it.step, detail = detail) }
    }

    private suspend fun awaitDecision(
        phase: IncrementalPhase,
        preview: IncrementalPreview? = null,
        issue: IncrementalDiscoveryIssue? = null,
    ): IncrementalDecision {
        val choice = CompletableDeferred<IncrementalDecision>()
        val target = synchronized(this) {
            val current = checkNotNull(state.value)
            if (current.target.downloadFinished()) throw IncrementalTargetFinished()
            participants = setOf(current.target.gid)
            decision = choice
            mutableState.value = current.copy(
                phase = phase,
                step = checkNotNull(phase.step),
                preview = preview,
                discoveryIssue = issue,
                decisionId = current.decisionId + 1,
            )
            current.target
        }
        return coroutineScope {
            val finished = async(start = CoroutineStart.UNDISPATCHED) {
                DownloadManager.notifyFlow.onSubscription {
                    DownloadManager.getDownloadInfo(target.gid)?.let { emit(it) }
                }.first { it.gid == target.gid && target.downloadFinished() }
            }
            try {
                select {
                    finished.onAwait { throw IncrementalTargetFinished() }
                    choice.onAwait { it }
                }
            } finally {
                finished.cancel()
            }
        }
    }

    private suspend fun findSources(request: IncrementalRequest): IncrementalDiscovery? {
        while (true) {
            update(IncrementalPhase.Versions)
            val versionData = request.candidates()
            val local = versionData.candidates.filter { node ->
                val registered = DownloadManager.getDownloadInfo(node.ref.gid)
                node.ref.canRequest && node.ref.gid != request.target.gid && registered != null && registered.token == node.ref.token &&
                    registered.state != DownloadInfo.STATE_INVALID
            }.distinctBy { it.ref.gid }.sortedBy { it.ref.gid }
            val discovery = versionData.copy(candidates = local)
            when (discovery.outcome) {
                IncrementalDiscoveryOutcome.Complete, IncrementalDiscoveryOutcome.Partial -> return discovery
                IncrementalDiscoveryOutcome.Empty -> awaitDecision(IncrementalPhase.NoSource)
                IncrementalDiscoveryOutcome.Failed -> {
                    if (awaitDecision(IncrementalPhase.DiscoveryFailed, issue = discovery.issue) == IncrementalDecision.Retry) continue
                }
            }
            update(IncrementalPhase.OrdinaryDownload)
            return null
        }
    }

    private suspend fun prepare(request: IncrementalRequest, metadataRequest: IncrementalMetadataRequest) {
        val target = request.target
        val context = currentCoroutineContext()
        val checkpoint = { context.ensureActive() }
        val root = downloadLocation
        val rateLimit = maxOf(1.seconds, Settings.downloadDelay.value.milliseconds)
        var lastRequest: TimeMark? = null

        suspend fun fetch(gid: Long, token: String, pages: Int, previews: Int): SpiderInfoFetch? = runSuspendCatching {
            metadataRequest(gid, token, pages, previews) {
                lastRequest?.let { delay(rateLimit - it.elapsedNow()) }
                lastRequest = TimeSource.Monotonic.markNow()
            }
        }.onFailure { logcat("IncrementalDownload", it) }.getOrNull()

        val discovery = findSources(request) ?: return
        val paused = mutableSetOf<GalleryVersionRef>()
        while (true) {
            update(IncrementalPhase.Matching)
            var prepared = analyze(target, root, discovery.candidates, ::fetch, checkpoint)
            var planChanged = false
            while (prepared != null) {
                val incomplete = prepared.analysisIncomplete(checkpoint)
                if (prepared.plan.matchCount == 0 && incomplete) break
                val preview = prepared.preview(discovery.issue != null, incomplete, planChanged)
                val approval = awaitDecision(IncrementalPhase.Review, preview) as? IncrementalDecision.Approve
                if (approval == null) {
                    update(IncrementalPhase.OrdinaryDownload)
                    return
                }
                checkpoint()
                update(IncrementalPhase.Rechecking)
                val outcome = recheckAndCopy(target, root, prepared, preview, approval, checkpoint) { items ->
                    items.mapTo(paused) { GalleryVersionRef(it.gid, it.token) }
                    mutableState.update { it?.copy(pausedSources = paused.size) }
                }
                when (outcome) {
                    is IncrementalExecution.Review -> {
                        prepared = outcome.prepared
                        planChanged = true
                    }
                    is IncrementalExecution.Copied -> {
                        queueCopy(root, outcome)
                        return
                    }
                }
            }

            if (awaitDecision(IncrementalPhase.AnalysisFailed) != IncrementalDecision.Retry) {
                update(IncrementalPhase.OrdinaryDownload)
                return
            }
        }
    }

    private suspend fun analyze(
        target: BaseGalleryInfo,
        root: Path,
        local: List<GalleryVersionNode>,
        fetch: IncrementalFetch,
        checkpoint: () -> Unit,
    ): IncrementalPreparation? {
        val destination = inspectTarget(target, root)
        val directory = destination.second
        val targetLocal = readIncrementalMetadata(target.gid, target.token, directory.takeIf { it.isDirectory })
        val knownPages = targetLocal.merged?.authoritativePages?.takeIf { it > 0 } ?: target.pages
        val targetRemote = if (targetLocal.merged?.pTokenMap?.size == knownPages && knownPages > 0 && targetLocal.merged.authoritativePages > 0) {
            null
        } else {
            fetch(target.gid, target.token, knownPages, targetLocal.merged?.previewPerPage ?: -1)
        }
        val info = mergeIncrementalMetadata(target.gid, target.token, knownPages, targetLocal, targetRemote) ?: return null
        if (info.authoritativePages == 0) return null
        val existing = findIncrementalTargetPages(info, directory, target.tempDownloadDir, checkpoint)
        val sources = if (existing.size == info.authoritativePages) {
            emptyList()
        } else {
            local.mapNotNull { node ->
                val snapshot = indexSource(root, node, checkpoint) ?: return@mapNotNull null
                val online = if (snapshot.needsTokens(snapshot.metadata.merged, checkpoint)) {
                    fetch(snapshot.entry.gid, snapshot.entry.token, snapshot.knownPages, snapshot.metadata.merged?.previewPerPage ?: -1)
                } else {
                    null
                }
                IncrementalSourceBook(snapshot, online, mergeIncrementalMetadata(snapshot.entry.gid, snapshot.entry.token, snapshot.knownPages, snapshot.metadata, online))
            }
        }
        return IncrementalPreparation(destination, targetLocal, sources, makePlan(info, existing, sources, checkpoint))
    }

    private suspend fun recheckAndCopy(
        target: BaseGalleryInfo,
        root: Path,
        prepared: IncrementalPreparation,
        preview: IncrementalPreview,
        approval: IncrementalDecision.Approve,
        checkpoint: () -> Unit,
        onPaused: (List<DownloadInfo>) -> Unit,
    ): IncrementalExecution {
        val destination = inspectTarget(target, root)
        val (expected, expectedDirectory) = prepared.destination
        val entry = destination.first
        if (destination.second != expectedDirectory || (expected != null && expected !== entry)) throw IncrementalDestinationChanged()
        if (entry != null) {
            // The confirmation permits pausing this exact target, including a download started during review.
            DownloadManager.pauseForIncrementalDownload(setOf(GalleryVersionRef(target.gid, target.token)), expectedTarget = entry) {
                mutableState.update { status -> status?.copy(targetPaused = true) }
            }
        }

        return DownloadManager.withCachedPageExport(target.gid, "Incremental target is in use") targetClaim@{
            val (currentRecord, directory) = inspectTarget(target, root)
            if (currentRecord !== entry || directory != destination.second) throw IncrementalDestinationChanged()
            val temporary = target.tempDownloadDir
            val targetLocal = readIncrementalMetadata(target.gid, target.token, directory.takeIf { it.isDirectory })
            val oldInfo = prepared.plan.target
            val liveInfo = targetLocal.merged
            val info = if (liveInfo != null && !liveInfo.sameStoredMetadata(prepared.targetLocal.merged)) {
                liveInfo.mergeMissingFrom(listOf(oldInfo))
            } else {
                oldInfo
            }
            if (info.authoritativePages != oldInfo.authoritativePages) throw IncrementalDestinationChanged()

            val presentPaths = mutableMapOf<Path, Boolean>()
            val filePresent: (Path) -> Boolean = { path ->
                presentPaths.getOrPut(path) {
                    checkpoint()
                    localCandidate { path.exists() } == true
                }
            }
            val existing = findIncrementalTargetPages(info, directory, temporary, checkpoint)
            val sources = refreshSources(root, prepared.sources, checkpoint)
            val plan = makePlan(info, existing, sources, checkpoint, filePresent)
            val checked = prepared.copy(destination = destination, targetLocal = targetLocal, sources = sources, plan = plan)
            val matched = plan.sourceIds
            val newlyQueued = sources.asSequence().map { it.snapshot }.filter { it.entry.gid in matched && it.entry.state.isQueuedDownload }
                .mapTo(mutableSetOf()) { it.node.ref }
            val unapproved = newlyQueued - approval.pause
            val excluded = unapproved.mapTo(mutableSetOf()) { it.gid }
            val estimate = IncrementalEstimate(info.authoritativePages, existing.size, plan.countWithout(excluded))
            val previouslyQueued = preview.sourcesNeedingPause
            if ((newlyQueued - previouslyQueued).isNotEmpty() || approval.estimate.needsReview(estimate)) {
                return@targetClaim IncrementalExecution.Review(checked)
            }

            if (root != downloadLocation) throw IncrementalDestinationChanged()
            val usable = matched - excluded
            val selected = sources.filter { it.snapshot.entry.gid in usable }
            DownloadManager.pauseForIncrementalDownload(approval.pause.filterTo(mutableSetOf()) { it.gid in usable }, onPaused = onPaused)
            DownloadManager.withIncrementalSources(usable) sourceClaim@{ held ->
                val claimed = refreshSources(root, selected.filter { it.snapshot.entry.gid in held }, checkpoint)
                val claimedExisting = if (newlyQueued.any { it in approval.pause }) {
                    findIncrementalTargetPages(info, directory, temporary, checkpoint)
                } else {
                    existing
                }
                val securedPlan = makePlan(info, claimedExisting, claimed, checkpoint, filePresent)
                // An identity can enter the queue between the read-only check and its lease.
                val queued = sources.filter { source ->
                    val snapshot = source.snapshot
                    snapshot.entry.gid !in held && DownloadManager.getDownloadInfo(snapshot.entry.gid) === snapshot.entry && snapshot.entry.state.isQueuedDownload
                }
                val needsNewAuthority = queued.any { it.snapshot.entry.gid in usable && it.snapshot.node.ref !in previouslyQueued }
                val securedEstimate = IncrementalEstimate(info.authoritativePages, claimedExisting.size, securedPlan.matchCount)
                if (needsNewAuthority || approval.estimate.needsReview(securedEstimate)) {
                    val offeredSources = claimed + queued
                    val offeredPlan = makePlan(info, claimedExisting, offeredSources, checkpoint, filePresent)
                    return@sourceClaim IncrementalExecution.Review(checked.copy(sources = offeredSources, plan = offeredPlan))
                }

                synchronized(this) { participants = claimed.mapTo(mutableSetOf(target.gid)) { it.snapshot.entry.gid } }
                val entry = DownloadManager.registerIncrementalTarget(target, approval.label, root, destination)
                val name = directory.name
                val validateTarget = {
                    checkpoint()
                    if (root != downloadLocation || DownloadManager.getDownloadInfo(target.gid) !== entry || entry.dirname != name) {
                        throw IncrementalDestinationChanged()
                    }
                }
                val output = if (Settings.saveAsCbz.value) checkNotNull(entry.tempDownloadDir) else directory
                validateTarget()
                if (!directory.isDirectory) throw IncrementalDestinationChanged()
                val storage = if (targetLocal.file != null) targetLocal else readIncrementalMetadata(target.gid, target.token, directory)
                storage.save(info, checkpoint = validateTarget, requireSidecar = true)
                DownloadManager.noteIncrementalTargetPages(entry, info.authoritativePages)
                if (!(directory / COMIC_INFO_FILE).exists()) SpiderDen(entry, directory).writeComicInfo(fetchMetadata = false)
                if (!output.isDirectory) output.mkdirs()
                check(output.isDirectory) { "Incremental image directory is unavailable" }
                for (source in claimed) {
                    if (source.online != null && source.info != null) source.snapshot.metadata.save(source.info, validateTarget)
                }
                for (dir in listOfNotNull(directory, temporary).distinct()) recoverDownloadPageCopies(dir, checkpoint)

                val ready = findIncrementalTargetPages(info, directory, temporary, checkpoint)
                val books = claimed.mapNotNull { it.book }
                val executionPlan = if (ready == securedPlan.existing) {
                    securedPlan
                } else {
                    buildReusePlan(
                        info,
                        ready,
                        books,
                        cacheAvailable = { gid, page ->
                            checkpoint()
                            hasIncrementalCachedPage(gid, page)
                        },
                        approvedPages = securedPlan.matches,
                    ).withAvailableLoosePages(filePresent)
                }
                val copy = if (executionPlan.matchCount == 0) {
                    IncrementalCopyResult(0, ready.size, info.authoritativePages)
                } else {
                    mutableState.update {
                        it?.copy(phase = IncrementalPhase.Copying, planned = executionPlan.matchCount, remaining = info.authoritativePages - ready.size)
                    }
                    executeReusePlan(executionPlan, output, books, checkpoint, validateTarget) { reused, planned ->
                        mutableState.update { it?.copy(reused = reused, planned = planned, remaining = info.authoritativePages - ready.size - reused) }
                    }
                }
                validateTarget()
                if (!directory.isDirectory) throw IncrementalDestinationChanged()
                IncrementalExecution.Copied(entry, copy)
            }
        }
    }

    private suspend fun queueCopy(root: Path, execution: IncrementalExecution.Copied) {
        val (entry, copy) = execution
        mutableState.update { it?.copy(phase = IncrementalPhase.Queueing, reused = copy.reused, remaining = copy.remaining) }
        currentCoroutineContext().ensureActive()
        if (root != downloadLocation || !DownloadManager.queueIncrementalTarget(entry)) throw IncrementalDestinationChanged()
        update(IncrementalPhase.Queued)
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(appCtx, appCtx.getString(R.string.incremental_summary, copy.reused, copy.remaining), Toast.LENGTH_SHORT).show()
        }
    }
}

private class IncrementalDestinationChanged : CancellationException()
private class IncrementalTargetFinished : CancellationException()

internal fun canAttemptIncrementalDownload(ref: GalleryVersionRef, registeredToken: String?, state: Int): Boolean = ref.canRequest && (registeredToken == null || registeredToken == ref.token) && state != DownloadInfo.STATE_FINISH

private fun BaseGalleryInfo.downloadFinished(): Boolean = DownloadManager.getDownloadInfo(gid)?.let { it.token == token && it.state == DownloadInfo.STATE_FINISH } == true

private suspend fun inspectTarget(target: BaseGalleryInfo, root: Path): Pair<DownloadInfo?, Path> {
    if (target.downloadFinished()) throw IncrementalTargetFinished()
    try {
        return DownloadManager.inspectIncrementalTarget(target, root)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: IllegalStateException) {
        if (target.downloadFinished()) throw IncrementalTargetFinished()
        throw IncrementalDestinationChanged()
    }
}

private sealed interface IncrementalExecution {
    data class Review(val prepared: IncrementalPreparation) : IncrementalExecution
    data class Copied(val entry: DownloadInfo, val result: IncrementalCopyResult) : IncrementalExecution
}

private data class IncrementalSourceBook(val snapshot: IncrementalSource, val online: SpiderInfoFetch?, val info: SpiderInfo?) {
    val book get() = info?.let { IncrementalBook(it, snapshot.files) }
}

private data class IncrementalPreparation(
    val destination: Pair<DownloadInfo?, Path>,
    val targetLocal: IncrementalMetadata,
    val sources: List<IncrementalSourceBook>,
    val plan: IncrementalReusePlan,
) {
    fun analysisIncomplete(checkpoint: () -> Unit): Boolean {
        val total = plan.target.authoritativePages
        if (plan.existing.size == total || sources.isEmpty()) return false
        val knownMissing = plan.target.pTokenMap.keys.count { it in 0 until total && it !in plan.existing }
        return knownMissing + plan.existing.size < total || sources.any { it.snapshot.needsTokens(it.info, checkpoint) }
    }

    fun sourcePreviews(): List<IncrementalSourcePreview> {
        val matching = plan.sourceIds
        return sources.mapNotNull {
            val (node, entry) = it.snapshot
            if (entry.gid in matching) IncrementalSourcePreview(node.ref, EhUtils.getSuitableTitle(entry), entry.state) else null
        }
    }

    fun preview(incompleteDiscovery: Boolean, incompleteAnalysis: Boolean, planChanged: Boolean): IncrementalPreview {
        val previews = sourcePreviews()
        val queued = previews.filter { it.state.isQueuedDownload }.mapTo(mutableSetOf()) { it.ref.gid }
        return IncrementalPreview(
            previews,
            plan.existing.size,
            plan.matchCount,
            plan.countWithout(queued),
            plan.target.authoritativePages,
            incompleteDiscovery,
            incompleteAnalysis,
            planChanged,
        )
    }
}

private fun makePlan(
    info: SpiderInfo,
    existing: Set<Int>,
    sources: List<IncrementalSourceBook>,
    checkpoint: () -> Unit,
    filePresent: ((Path) -> Boolean)? = null,
): IncrementalReusePlan {
    val plan = buildReusePlan(info, existing, sources.mapNotNull { it.book }, cacheAvailable = { gid, page ->
        checkpoint()
        hasIncrementalCachedPage(gid, page)
    })
    return if (filePresent != null) plan.withAvailableLoosePages(filePresent) else plan
}

private suspend fun refreshSources(root: Path, sources: List<IncrementalSourceBook>, checkpoint: () -> Unit): List<IncrementalSourceBook> = sources.mapNotNull { book ->
    val previous = book.snapshot
    val current = indexSource(root, previous.node, checkpoint, previous) ?: return@mapNotNull null
    val live = current.metadata.merged
    val info = if (live != null && !live.sameStoredMetadata(previous.metadata.merged)) {
        live.mergeMissingFrom(listOfNotNull(book.online?.info))
    } else {
        book.info
    }
    IncrementalSourceBook(current, book.online, info)
}

private data class IncrementalSource(
    val node: GalleryVersionNode,
    val entry: DownloadInfo,
    val dirname: String?,
    val archiveModifiedAt: Long?,
    val metadata: IncrementalMetadata,
    val files: IndexedDownloadPages,
    val knownPages: Int,
) {
    fun needsTokens(info: SpiderInfo?, checkpoint: () -> Unit): Boolean {
        val authoritative = info?.authoritativePages ?: 0
        if (authoritative > 0 && info?.pTokenMap?.size == authoritative) return false
        val bound = if (knownPages > 0) knownPages else info?.cachedPageCount ?: 0
        return (bound == 0 && files.pages.isNotEmpty()) || files.needsTokens(info, bound, checkpoint)
    }
}

private suspend fun indexSource(
    root: Path,
    node: GalleryVersionNode,
    checkpoint: () -> Unit,
    previous: IncrementalSource? = null,
): IncrementalSource? {
    val entry = DownloadManager.incrementalSource(node.ref, root) ?: return null
    val dirname = entry.dirname
    if (previous != null && (entry !== previous.entry || dirname != previous.dirname)) return null
    val directory = dirname?.let { root / it }?.takeIf { it.isDirectory }
    val metadata = readIncrementalMetadata(entry.gid, entry.token, directory)
    if (directory != null) {
        val comic = readDirectoryIdentity(null, directory / COMIC_INFO_FILE)
        val sidecar = metadata.file?.info
        if (comic != null && (comic.gid != entry.gid || comic.token != entry.token)) return null
        if (comic == null && sidecar != null && (sidecar.gid != entry.gid || sidecar.token != entry.token)) return null
    }
    val archive = entry.archiveFile
    val lastModified = archive?.metadataOrNull()?.lastModifiedAtMillis?.takeIf { it > 0 }
    val files = if (previous != null && previous.files.archive == archive && (archive == null || lastModified != null && lastModified == previous.archiveModifiedAt)) {
        previous.files
    } else {
        indexDownloadPages(entry.gid, directory, entry.tempDownloadDir, archive, checkpoint)
    }
    val total = metadata.merged?.authoritativePages?.takeIf { it > 0 } ?: node.pages?.takeIf { it in 1..MAX_RESCUE_PAGES }
        ?: entry.pages.coerceIn(0, MAX_RESCUE_PAGES)
    return IncrementalSource(node, entry, dirname, lastModified, metadata, files, total)
}

private data class IncrementalMetadata(
    val file: SpiderInfoFile?,
    val cached: SpiderInfo?,
    val merged: SpiderInfo?,
) {
    fun save(info: SpiderInfo, checkpoint: () -> Unit, requireSidecar: Boolean = false) {
        val writeFile = file != null && (file.interrupted || !info.sameStoredMetadata(file.info))
        val writeCache = !info.sameStoredMetadata(cached)
        if (!writeFile && !writeCache) return
        checkpoint()
        val encoded = info.encodeForStorage()
        if (writeFile) {
            if (requireSidecar) {
                checkNotNull(file).writeSafely(info, encoded, checkpoint = checkpoint)
            } else {
                localCandidate { checkNotNull(file).writeSafely(info, encoded, checkpoint = checkpoint) }
            }
        }
        if (writeCache) info.saveToCache(encoded)
    }
}

private fun readIncrementalMetadata(gid: Long, token: String, directory: Path?): IncrementalMetadata {
    val file = directory?.resolve(SPIDER_INFO_FILENAME)?.let(::SpiderInfoFile)
    val cached = readCachedSpiderInfo(gid)
    val stored = storedSpiderInfoSources(gid, token, file, cached)
    return IncrementalMetadata(file, cached?.first, stored.firstOrNull()?.mergeMissingFrom(stored.drop(1)))
}

private fun mergeIncrementalMetadata(gid: Long, token: String, knownPages: Int, local: IncrementalMetadata, online: SpiderInfoFetch?): SpiderInfo? {
    val response = online?.info
    val older = listOfNotNull(local.merged)
    if (response != null) return if (online.complete) response else response.mergeMissingFrom(older)
    if (local.merged?.authoritativePages?.let { it > 0 } == true) return local.merged
    return if (knownPages in 1..MAX_RESCUE_PAGES) SpiderInfo(gid, token, knownPages).mergeMissingFrom(older) else local.merged
}
