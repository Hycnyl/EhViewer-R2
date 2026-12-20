/*
 * Copyright 2016 Hippo Seven
 * Rewrite with Kotlin coroutines, Tarsin Norbin 2023
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.hippo.ehviewer.spider

import androidx.annotation.IntDef
import arrow.core.Either
import arrow.core.getOrElse
import arrow.core.partially1
import com.ehviewer.core.files.isDirectory
import com.ehviewer.core.files.isFile
import com.ehviewer.core.i18n.R
import com.ehviewer.core.model.GalleryInfo
import com.ehviewer.core.model.GalleryPreview
import com.ehviewer.core.util.logcat
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.client.EhEngine
import com.hippo.ehviewer.client.EhUrl
import com.hippo.ehviewer.client.EhUrl.getGalleryDetailUrl
import com.hippo.ehviewer.client.EhUrl.referer
import com.hippo.ehviewer.client.EhUtils
import com.hippo.ehviewer.client.exception.FatalException
import com.hippo.ehviewer.client.exception.QuotaExceededException
import com.hippo.ehviewer.download.galleryWorkGate
import com.hippo.ehviewer.util.displayString
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.decrementAndFetch
import kotlin.concurrent.atomics.incrementAndFetch
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import moe.tarsin.coroutines.runSuspendCatching
import okio.FileNotFoundException
import okio.Path
import splitties.init.appCtx

class SpiderQueen private constructor(val galleryInfo: GalleryInfo) : CoroutineScope {
    override val coroutineContext = Dispatchers.IO + Job()

    @Volatile
    lateinit var pageStates: IntArray
    lateinit var spiderInfo: SpiderInfo

    val spiderDen: SpiderDen = SpiderDen(galleryInfo)
    private val mPageStateLock = Any()
    private val mDownloadedPages = AtomicInt(0)
    private val mFinishedPages = AtomicInt(0)
    private val mSpiderListeners: MutableList<OnSpiderListener> = ArrayList()

    @Volatile
    private var mReadReference = 0
    private var mDownloadReference = 0

    fun addOnSpiderListener(listener: OnSpiderListener) {
        synchronized(mSpiderListeners) { mSpiderListeners.add(listener) }
    }

    fun removeOnSpiderListener(listener: OnSpiderListener) {
        synchronized(mSpiderListeners) { mSpiderListeners.remove(listener) }
    }

    private fun notifyGetPages(pages: Int) {
        synchronized(mSpiderListeners) {
            mSpiderListeners.forEach { it.onGetPages(pages) }
        }
    }

    fun notifyFatal(error: FatalException) {
        synchronized(mSpiderListeners) {
            mSpiderListeners.forEach { it.onFatal(error) }
        }
    }

    fun notifyPageDownload(index: Int, contentLength: Long, receivedSize: Long, bytesRead: Int) {
        synchronized(mSpiderListeners) {
            mSpiderListeners.forEach {
                it.onPageDownload(
                    index,
                    contentLength,
                    receivedSize,
                    bytesRead,
                )
            }
        }
    }

    private fun notifyPageSuccess(index: Int) {
        synchronized(mSpiderListeners) {
            mSpiderListeners.forEach {
                it.onPageSuccess(
                    index,
                    mFinishedPages.load(),
                    mDownloadedPages.load(),
                    downloadPageCount,
                )
            }
        }
    }

    private fun notifyPageFailure(index: Int, error: String?) {
        synchronized(mSpiderListeners) {
            mSpiderListeners.forEach {
                it.onPageFailure(
                    index,
                    error,
                    mFinishedPages.load(),
                    mDownloadedPages.load(),
                    downloadPageCount,
                )
            }
        }
    }

    private fun notifyAllPageDownloaded(attempt: Job, failed: Boolean) {
        synchronized(mSpiderListeners) {
            if (downloadAttempt !== attempt) return
            mSpiderListeners.forEach {
                it.onFinish(
                    mFinishedPages.load(),
                    mDownloadedPages.load(),
                    if (this::pageStates.isInitialized) downloadPageCount else galleryInfo.pages,
                    failed,
                )
            }
        }
    }

    private fun notifyPageReady(index: Int) {
        synchronized(mSpiderListeners) {
            mSpiderListeners.forEach {
                it.onPageReady(index)
            }
        }
    }

    private val isReady
        get() = this::spiderInfo.isInitialized && this::pageStates.isInitialized

    private val updateLock = Mutex()
    private val spiderInfoLock = Any()
    private val spiderInfoWriteLock = Mutex()
    private val checkpointRequests = Channel<Unit>(Channel.CONFLATED)
    private var spiderInfoRevision = 0L
    private var cachedRevision = -1L
    private var writtenDirectory: Path? = null
    private var writtenRevision = -1L
    private var sidecarDisabled = false
    private var downloadPageCount = 0

    @Volatile
    private var downloadAttempt: Job? = null

    @Volatile
    private var appliedAttempt: Job? = null

    fun startDownload() {
        val attempt = launch(start = CoroutineStart.LAZY) {
            val failed = mFinishedPages.load() != downloadPageCount || spiderDen.archive(downloadPageCount)
            writeSpiderInfoToLocal(checkSidecar = true)
            notifyAllPageDownloaded(coroutineContext.job, failed)
        }
        downloadAttempt = attempt
        launch {
            updateMode().onFailure { error ->
                logcat(error)
                writeSpiderInfoToLocal()
                notifyAllPageDownloaded(attempt, failed = true)
            }
        }
    }

    private suspend fun updateMode() = runSuspendCatching {
        awaitReady()
        updateLock.withLock {
            if (appliedAttempt === downloadAttempt && (appliedAttempt != null || spiderDen.mode == MODE_READ)) return@withLock
            val previous = appliedAttempt
            appliedAttempt = null
            previous?.cancelAndJoin()
            mWorkerScope.leaveDownloadMode()
            if (previous != null || spiderDen.mode == MODE_DOWNLOAD) writeSpiderInfoToLocal()

            val attempt = downloadAttempt
            val previousDirectory = spiderDen.downloadDir
            spiderDen.setMode(if (attempt == null) MODE_READ else MODE_DOWNLOAD)
            if (attempt != null) {
                val unsynced = spiderInfoWriteLock.withLock {
                    sidecarDisabled = false
                    writtenRevision < 0
                }
                if (spiderDen.downloadDir != previousDirectory || unsynced) checkpointRequests.trySend(Unit)
            }
            if (attempt != null && attempt === downloadAttempt) {
                synchronized(mPageStateLock) {
                    val states = pageStates
                    for (i in states.indices) {
                        if (states[i] != STATE_DOWNLOADING) states[i] = STATE_NONE
                    }
                    mDownloadedPages.store(0)
                    mFinishedPages.store(0)
                    appliedAttempt = attempt
                }
                mWorkerScope.enterDownloadMode()
            }
        }
    }

    private fun setMode(@Mode mode: Int) {
        when (mode) {
            MODE_READ -> mReadReference++
            MODE_DOWNLOAD -> mDownloadReference++
        }
        check(mDownloadReference <= 1) { "mDownloadReference can't more than 1" }
    }

    private fun clearMode(@Mode mode: Int) {
        when (mode) {
            MODE_READ -> mReadReference--
            MODE_DOWNLOAD -> {
                val attempt = downloadAttempt
                downloadAttempt = null
                attempt?.cancel()
                mDownloadReference--
            }
        }
        check(!(mReadReference < 0 || mDownloadReference < 0)) { "Mode reference < 0" }
    }

    private val prepareScope = CoroutineScope(coroutineContext + SupervisorJob(coroutineContext.job))
    private val prepareJob = prepareScope.async { doPrepare() }

    private suspend fun doPrepare() {
        spiderDen.initDownloadDirIfExist()
        val pages = Either.catch {
            val directory = spiderDen.downloadDir
            val sidecar = directory?.resolve(SPIDER_INFO_FILENAME)?.let(::SpiderInfoFile)
            val cache = readCachedSpiderInfo(galleryInfo.gid)
            val sources = storedSpiderInfoSources(galleryInfo.gid, galleryInfo.token, sidecar, cache)
            val local = sources.firstOrNull()?.mergeMissingFrom(sources.drop(1))
            val info = local?.forLocalReading(galleryInfo)?.takeIf { it.pages > 0 }
                ?: readSpiderInfoFromInternet().mergeMissingFrom(sources)
            synchronized(spiderInfoLock) {
                spiderInfo = info
                if (info.sameStoredMetadata(cache?.first)) cachedRevision = spiderInfoRevision
                if (sidecar != null && !sidecar.interrupted && info.sameStoredMetadata(sidecar.info)) {
                    writtenDirectory = directory
                    writtenRevision = spiderInfoRevision
                }
                if (cachedRevision != spiderInfoRevision || (directory != null && writtenRevision != spiderInfoRevision)) {
                    checkpointRequests.trySend(Unit)
                }
            }
            info.pages
        }.getOrElse {
            logcat(it)
            galleryInfo.pages
        }
        check(pages > 0)
        downloadPageCount = pages
        pageStates = IntArray(spiderDen.localReadingPageCount(pages))
        notifyGetPages(pages)
    }

    suspend fun awaitReady() = prepareJob.await()

    private fun stop() {
        val queenScope = this
        launch {
            try {
                updateLock.withLock {
                    appliedAttempt?.join()
                    val wasDownloading = mWorkerScope.isDownloadMode
                    mWorkerScope.stop()
                    prepareJob.cancelAndJoin()
                    writeSpiderInfoToLocal()
                    if (!spiderDen.postArchive() && wasDownloading) {
                        runSuspendCatching { spiderDen.writeComicInfo() }.onFailure { logcat(it) }
                    }
                }
            } finally {
                queenScope.cancel()
            }
        }
    }

    val size
        get() = pageStates.size

    fun isOfflinePage(index: Int) = index >= downloadPageCount

    val error: String?
        get() = null

    private fun getPageState(index: Int): Int {
        synchronized(mPageStateLock) {
            return if (index >= 0 && index < pageStates.size) {
                pageStates[index]
            } else {
                STATE_NONE
            }
        }
    }

    fun preloadPages(pages: List<Int>, pair: IntRange) {
        mWorkerScope.updateRAList(pages, pair)
    }

    fun request(index: Int, force: Boolean, orgImg: Boolean = false) {
        // Get page state
        val state = getPageState(index)

        // Fix state for force
        if (force && state == STATE_FINISHED || state == STATE_FAILED) {
            // Update state to none at once
            updatePageState(index, STATE_NONE)
        }
        mWorkerScope.launch(index, force, orgImg)
    }

    fun save(index: Int, file: Path): Boolean {
        val state = getPageState(index)
        return if (STATE_FINISHED != state) {
            false
        } else {
            spiderDen.saveToPath(index, file)
        }
    }

    fun getExtension(index: Int): String? {
        val state = getPageState(index)
        return if (STATE_FINISHED != state) {
            null
        } else {
            spiderDen.getExtension(index)
        }
    }

    private fun readPreviews(previews: List<GalleryPreview>, index: Int, info: SpiderInfo): Boolean {
        var changed = false
        previewPageCapacity(previews, index)?.let { capacity ->
            if (capacity != info.previewPerPage) {
                info.previewPerPage = capacity
                changed = true
            }
        }
        previews.forEach { preview ->
            if (preview.position in 0 until info.pages && preview.pToken.isGalleryPageToken() &&
                info.pTokenMap.put(preview.position, preview.pToken) != preview.pToken
            ) {
                changed = true
            }
        }
        return changed
    }

    private suspend fun readSpiderInfoFromInternet() = EhEngine.getPreviewList(
        getGalleryDetailUrl(galleryInfo.gid, galleryInfo.token),
    ).run {
        val spiderInfo = SpiderInfo(galleryInfo.gid, galleryInfo.token, total)
        readPreviews(previews, 0, spiderInfo)
        spiderInfo
    }

    private val isMpvAvailable = EhUtils.isMpvAvailable

    suspend fun getPTokenFromMultiPageViewer(index: Int): String? {
        if (!isMpvAvailable) return null
        return runSuspendCatching {
            val tokens = EhEngine.getPTokenListFromMpv(galleryInfo.gid, galleryInfo.token)
            synchronized(spiderInfoLock) {
                var changed = false
                for ((page, token) in tokens.withIndex()) {
                    if (page < spiderInfo.pages && token.isGalleryPageToken() && spiderInfo.pTokenMap.put(page, token) != token) {
                        changed = true
                    }
                }
                if (changed) markSpiderInfoChanged()
                spiderInfo.pTokenMap[index]
            }
        }.getOrElse {
            logcat(it)
            null
        }
    }

    suspend fun getPTokenFromInternet(index: Int): String? {
        val previewIndex = synchronized(spiderInfoLock) {
            spiderInfo.previewPerPage.takeIf { it > 0 }?.let { index / it } ?: 0
        }
        val url = getGalleryDetailUrl(galleryInfo.gid, galleryInfo.token, previewIndex)
        return runSuspendCatching {
            val result = EhEngine.getPreviewList(url)
            readPreviewToken(result.previews, previewIndex, index)
        }.getOrElse {
            logcat(it)
            null
        }
    }

    internal fun readPreviewToken(previews: List<GalleryPreview>, previewIndex: Int, index: Int): String? = synchronized(spiderInfoLock) {
        if (readPreviews(previews, previewIndex, spiderInfo)) markSpiderInfoChanged()
        spiderInfo.pTokenMap[index]
    }

    // Called with spiderInfoLock held. A conflated request bounds writes during fast downloads.
    private fun markSpiderInfoChanged() {
        spiderInfoRevision++
        checkpointRequests.trySend(Unit)
    }

    private suspend fun writeSpiderInfoToLocal(checkSidecar: Boolean = false) {
        spiderInfoWriteLock.withLock {
            val directory = spiderDen.downloadDir
            val file = directory?.takeUnless { sidecarDisabled }?.resolve(SPIDER_INFO_FILENAME)
            // A held reader can outlive the removal of a sidecar between download attempts.
            val missingSidecar = checkSidecar && directory == writtenDirectory && file?.isFile == false
            fun needsSidecar(revision: Long) = writtenDirectory != directory || writtenRevision != revision || missingSidecar

            val (snapshot, revision) = synchronized(spiderInfoLock) {
                if (!this::spiderInfo.isInitialized) return@withLock
                val revision = spiderInfoRevision
                if (cachedRevision == revision && (file == null || !needsSidecar(revision))) return@withLock
                with(spiderInfo) { SpiderInfo(gid, token, pages, HashMap(pTokenMap), previewPerPage, cachedPageCount) } to revision
            }
            val bytes = runCatching { snapshot.encodeForStorage() }.getOrElse {
                logcat(it)
                return@withLock
            }
            if (file != null && needsSidecar(revision)) {
                runSuspendCatching {
                    check(directory.isDirectory) { "Download directory is unavailable" }
                    SpiderInfoFile(file).writeSafely(snapshot, bytes)
                }.onSuccess {
                    writtenDirectory = directory
                    writtenRevision = revision
                }.onFailure { logcat(it) }
            }
            if (cachedRevision != revision && snapshot.saveToCache(bytes)) cachedRevision = revision
        }
    }

    private fun isStateDone(state: Int): Boolean = state == STATE_FINISHED || state == STATE_FAILED

    fun updatePageState(index: Int, @State state: Int, error: String? = null) {
        val completion = synchronized(mPageStateLock) {
            val oldState = pageStates[index]
            pageStates[index] = state
            if (isOfflinePage(index)) return@synchronized null
            if (!isStateDone(oldState) && isStateDone(state)) {
                mDownloadedPages.incrementAndFetch()
            } else if (isStateDone(oldState) && !isStateDone(state)) {
                mDownloadedPages.decrementAndFetch()
            }
            if (oldState != STATE_FINISHED && state == STATE_FINISHED) {
                mFinishedPages.incrementAndFetch()
            } else if (oldState == STATE_FINISHED && state != STATE_FINISHED) {
                mFinishedPages.decrementAndFetch()
            }
            appliedAttempt?.takeIf { it === downloadAttempt && mDownloadedPages.load() == downloadPageCount }
        }

        // Notify listeners
        if (state == STATE_FAILED) {
            notifyPageFailure(index, error)
        } else if (state == STATE_FINISHED) {
            notifyPageSuccess(index)
        }
        completion?.start()
    }

    @IntDef(MODE_READ, MODE_DOWNLOAD)
    @Retention
    annotation class Mode

    @IntDef(STATE_NONE, STATE_DOWNLOADING, STATE_FINISHED, STATE_FAILED)
    @Retention(AnnotationRetention.SOURCE)
    annotation class State
    interface OnSpiderListener {
        fun onGetPages(pages: Int) {}
        fun onFatal(error: FatalException) {}
        fun onPageDownload(index: Int, contentLength: Long, receivedSize: Long, bytesRead: Int) {}
        fun onPageSuccess(index: Int, finished: Int, downloaded: Int, total: Int) {}
        fun onPageFailure(index: Int, error: String?, finished: Int, downloaded: Int, total: Int) {}
        fun onFinish(finished: Int, downloaded: Int, total: Int, failed: Boolean) {}
        fun onPageReady(index: Int) {}
    }

    companion object {
        const val MODE_READ = 0
        const val MODE_DOWNLOAD = 1
        const val STATE_NONE = 0
        const val STATE_DOWNLOADING = 1
        const val STATE_FINISHED = 2
        const val STATE_FAILED = 3
        const val SPIDER_INFO_FILENAME = ".ehviewer"
        private val sQueenMap = mutableMapOf<Long, SpiderQueen>()

        private val retiring = mutableMapOf<Long, Job>()

        internal suspend fun awaitRetired(gid: Long) {
            synchronized(sQueenMap) { retiring[gid] }?.join()
        }

        internal suspend fun stopSidecarWrites(gid: Long) {
            awaitRetired(gid)
            val reader = synchronized(sQueenMap) { sQueenMap[gid] } ?: return
            reader.spiderInfoWriteLock.withLock {
                reader.sidecarDisabled = true
                reader.writtenRevision = -1
            }
        }

        suspend fun obtainSpiderQueen(galleryInfo: GalleryInfo, @Mode mode: Int): SpiderQueen {
            while (true) {
                var waiting: Job? = null
                val acquire = {
                    synchronized(sQueenMap) {
                        val previous = retiring[galleryInfo.gid]
                        if (previous != null && !previous.isCompleted) {
                            waiting = previous
                            null
                        } else {
                            obtain(galleryInfo, mode)
                        }
                    }
                }
                val queen = if (mode == MODE_READ) galleryWorkGate.withReader(galleryInfo.gid, acquire) else acquire()
                if (queen != null) return queen
                checkNotNull(waiting).join()
            }
        }

        // Caller holds sQueenMap. A retiring instance must finish file I/O before reuse of this GID.
        private fun obtain(galleryInfo: GalleryInfo, @Mode mode: Int): SpiderQueen {
            val gid = galleryInfo.gid
            return (sQueenMap.getOrPut(gid) { SpiderQueen(galleryInfo) }).apply {
                // Keep the job registered even after release removes this queen from the
                // map. Cancellation is not completion: its final file writes must finish.
                galleryWorkGate.observe(gid, coroutineContext.job)
                setMode(mode)
                if (mode == MODE_READ) launch { updateMode() }
            }
        }

        fun releaseSpiderQueen(queen: SpiderQueen, @Mode mode: Int) = synchronized(sQueenMap) {
            queen.run {
                clearMode(mode)
                if (mReadReference == 0 && mDownloadReference == 0) {
                    val gid = galleryInfo.gid
                    val cleanup = coroutineContext.job
                    stop()
                    retiring[gid] = cleanup
                    cleanup.invokeOnCompletion {
                        synchronized(sQueenMap) { retiring.remove(gid, cleanup) }
                    }
                    sQueenMap.remove(gid)
                } else {
                    launch { updateMode() }
                }
            }
        }
    }

    private val mWorkerScope = object {
        private val jobs = hashMapOf<Int, Job>()
        private var stopped = false
        private val semaphore = Semaphore(Settings.multiThreadDownload.value)
        private val pTokenLock = Mutex()
        private var showKey: String? = null
        private val showKeyLock = Mutex()
        private val downloadDelay = Settings.downloadDelay.value.milliseconds
        private var lastRequestTime = TimeSource.Monotonic.markNow()

        @Volatile
        private var downloadWorkers: Job? = null

        val isDownloadMode get() = downloadWorkers != null

        fun enterDownloadMode() = synchronized(jobs) {
            downloadWorkers = Job(this@SpiderQueen.coroutineContext.job)
            for (index in 0 until downloadPageCount) {
                if (getPageState(index) != STATE_FINISHED && jobs[index]?.isActive != true) {
                    doLaunchDownloadJob(index, false)
                }
            }
        }

        suspend fun leaveDownloadMode() {
            val workers = synchronized(jobs) { downloadWorkers }
            workers?.cancelAndJoin()
            synchronized(jobs) { downloadWorkers = null }
        }

        suspend fun stop() {
            val pending = synchronized(jobs) {
                stopped = true
                jobs.values.toList().also { jobs.clear() }
            }
            pending.forEach { it.cancel() }
            leaveDownloadMode()
            pending.joinAll()
        }

        fun updateRAList(list: List<Int>, aliveBound: IntRange = 0..Int.MAX_VALUE) = synchronized(jobs) {
            if (isDownloadMode) return@synchronized
            jobs.forEach { (i, job) ->
                if (i !in aliveBound) {
                    job.cancel()
                }
            }
            list.forEach {
                if (getPageState(it) != STATE_FINISHED && jobs[it]?.isActive != true) {
                    doLaunchDownloadJob(it, false)
                }
            }
        }

        private fun doLaunchDownloadJob(index: Int, force: Boolean, orgImg: Boolean = false) {
            if (stopped) return
            val currentJob = jobs[index]
            val skipHath = force && !orgImg && currentJob?.isActive == true
            if (force) currentJob?.cancel(CancellationException(FORCE_RETRY))
            if (currentJob?.isActive != true) {
                jobs[index] = launch(downloadWorkers ?: EmptyCoroutineContext) {
                    runCatching {
                        semaphore.withPermit {
                            doInJob(index, force, orgImg, skipHath)
                        }
                    }.onFailure {
                        if (it is CancellationException) {
                            if (mReadReference > 0) {
                                logcat(WORKER_DEBUG_TAG) { "Download image $index cancelled" }
                                if (it.message != FORCE_RETRY) {
                                    updatePageState(index, STATE_FAILED, "Cancelled")
                                }
                            }
                            throw it
                        }
                        updatePageState(index, STATE_FAILED, it.displayString())
                    }
                }
            }
        }

        fun launch(index: Int, force: Boolean = false, orgImg: Boolean) {
            check(index in 0 until size)
            val state = pageStates[index]
            if (!force && state == STATE_FINISHED) return notifyPageReady(index)
            val worker = synchronized(jobs) {
                if (!isDownloadMode || isOfflinePage(index)) doLaunchDownloadJob(index, force, orgImg)
                jobs[index]
            }
            launch {
                worker?.join()
                if (getPageState(index) == STATE_FINISHED) notifyPageReady(index)
            }
        }

        private suspend fun doInJob(index: Int, force: Boolean, orgImg: Boolean, skipHath: Boolean) {
            if (isOfflinePage(index)) {
                val state = if (spiderDen.hasLocalReadingPage(index)) STATE_FINISHED else STATE_FAILED
                return updatePageState(index, state)
            }
            suspend fun getPToken(index: Int): String? {
                if (!isReady || index !in 0 until size) return null
                return synchronized(spiderInfoLock) { spiderInfo.pTokenMap[index] }
                    ?: getPTokenFromMultiPageViewer(index)
                    ?: getPTokenFromInternet(index)
                    // Preview size may changed, so try to get pToken twice
                    ?: getPTokenFromInternet(index)
            }
            val previousPToken: String?
            val pToken: String
            pTokenLock.withLock {
                if (!force && index in spiderDen) {
                    return updatePageState(index, STATE_FINISHED)
                }
                pToken = getPToken(index) ?: return updatePageState(index, STATE_FAILED, pTokenFailedMessage)
                previousPToken = getPToken(index - 1)

                // The lock for delay should be acquired before anything else to maintain FIFO order
                delay(downloadDelay - lastRequestTime.elapsedNow())
                lastRequestTime = TimeSource.Monotonic.markNow()
            }
            updatePageState(index, STATE_DOWNLOADING)

            var skipHathKey: String? = null
            var originImageUrl: String? = null
            var error: String? = null
            var forceHtml = false
            val original = Settings.downloadOriginImage.value || orgImg
            runSuspendCatching {
                repeat(3) { retries ->
                    var imageUrl: String? = null
                    var localShowKey: String?

                    showKeyLock.withLock {
                        localShowKey = showKey
                        if (localShowKey == null || forceHtml) {
                            // Skipping H@H costs 50 points, only use it as last resort
                            val pageUrl = EhUrl.getPageUrl(galleryInfo.gid, index, pToken, skipHathKey)
                            EhEngine.getGalleryPage(pageUrl, galleryInfo.gid, galleryInfo.token)
                                .let { result ->
                                    check509(result.imageUrl)
                                    imageUrl = result.imageUrl
                                    skipHathKey = result.skipHathKey
                                    originImageUrl = result.originImageUrl
                                    localShowKey = result.showKey
                                    showKey = result.showKey
                                }
                        }
                    }

                    if (imageUrl == null) {
                        runSuspendCatching {
                            EhEngine.getGalleryPageApi(
                                galleryInfo.gid,
                                index,
                                pToken,
                                localShowKey,
                                previousPToken,
                            )
                        }.getOrElse {
                            forceHtml = true
                            return@repeat
                        }.let {
                            check509(it.imageUrl)
                            imageUrl = it.imageUrl
                            skipHathKey = it.skipHathKey
                            originImageUrl = it.originImageUrl
                        }
                    }

                    if (retries == 0 && skipHath) {
                        forceHtml = true
                        return@repeat
                    }

                    val (targetImageUrl, referer) = if (original && originImageUrl != null) {
                        if (retries == 1 && skipHathKey != null) {
                            originImageUrl += "?nl=$skipHathKey"
                        }
                        val pageUrl = EhUrl.getPageUrl(galleryInfo.gid, index, pToken)
                        EhEngine.getOriginalImageUrl(originImageUrl!!, pageUrl) to referer
                    } else {
                        // Original image url won't change, so only set forceHtml in this case
                        forceHtml = true
                        imageUrl to null
                    }
                    checkNotNull(targetImageUrl)

                    runCatching {
                        logcat(WORKER_DEBUG_TAG) { "Start download image $index" }
                        spiderDen.makeHttpCallAndSaveImage(
                            index,
                            targetImageUrl,
                            referer,
                            this@SpiderQueen::notifyPageDownload.partially1(index),
                        )
                        logcat(WORKER_DEBUG_TAG) { "Download image $index succeed" }
                        updatePageState(index, STATE_FINISHED)
                        return
                    }.onFailure {
                        spiderDen.removeIntermediateFiles(index)
                        logcat(WORKER_DEBUG_TAG) { "Download image $index failed" }
                        when (it) {
                            is CancellationException, is FileNotFoundException -> throw it
                        }
                        error = it.displayString()
                    }
                }
            }.onFailure {
                if (it is FatalException) notifyFatal(it)
                error = it.displayString()
                if (error == "Invalid page.") {
                    synchronized(spiderInfoLock) {
                        if (spiderInfo.pTokenMap[index] == pToken) {
                            spiderInfo.pTokenMap.remove(index)
                            markSpiderInfoChanged()
                        }
                    }
                }
            }
            updatePageState(index, STATE_FAILED, error)
        }
    }
    private val pTokenFailedMessage = appCtx.getString(R.string.error_get_ptoken_error)

    init {
        launch {
            while (true) {
                checkpointRequests.receive()
                delay(8_000)
                writeSpiderInfoToLocal()
            }
        }
    }
}

private val Url509Regex = Regex("https://(?:ehgt\\.org/|exhentai\\.org/im)g/509s?\\.gif")
private const val FORCE_RETRY = "Force retry"
private const val WORKER_DEBUG_TAG = "SpiderQueenWorker"

private fun check509(url: String) {
    if (Url509Regex.matches(url)) throw QuotaExceededException()
}
