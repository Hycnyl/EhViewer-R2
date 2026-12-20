// Copyright 2026 Hycnyl. SPDX-License-Identifier: GPL-3.0-or-later
package com.hippo.ehviewer.ui

import android.widget.Toast
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.HelpOutline
import androidx.compose.material.icons.filled.QuestionMark
import androidx.compose.material.icons.filled.SubdirectoryArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.ehviewer.core.database.model.DownloadInfo
import com.ehviewer.core.i18n.R
import com.ehviewer.core.model.BaseGalleryInfo
import com.ehviewer.core.model.GalleryInfo.Companion.LOCAL_FAVORITED
import com.ehviewer.core.model.GalleryInfo.Companion.NOT_FAVORITED
import com.ehviewer.core.ui.component.LabeledCheckbox
import com.ehviewer.core.util.logcat
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.client.EhEngine
import com.hippo.ehviewer.client.EhUtils
import com.hippo.ehviewer.client.data.GalleryVersionNode
import com.hippo.ehviewer.client.data.GalleryVersionRef
import com.hippo.ehviewer.client.data.IncrementalDiscovery
import com.hippo.ehviewer.collectAsState
import com.hippo.ehviewer.download.DownloadManager
import com.hippo.ehviewer.download.VersionDownloadSelection
import com.hippo.ehviewer.download.canAttemptIncrementalDownload
import com.hippo.ehviewer.download.downloadLocation
import com.hippo.ehviewer.util.FavouriteStatusRouter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.tarsin.coroutines.runSuspendCatching

internal enum class VersionDownloadStatus { Missing, Incomplete, Complete, Unknown }

internal enum class VersionFavoriteStatus { Absent, Present, Unknown }

internal data class VersionFavorites(val local: Boolean? = null, val cloudSlot: Int? = null) {
    val status get() = when {
        local == true || (cloudSlot != null && cloudSlot in 0..9) -> VersionFavoriteStatus.Present
        local == false && cloudSlot != null -> VersionFavoriteStatus.Absent
        else -> VersionFavoriteStatus.Unknown
    }
}

@Composable
internal fun rememberGalleryVersionActions(
    viewed: BaseGalleryInfo,
    resolve: suspend (GalleryVersionRef) -> IncrementalDiscovery,
): @Composable (GalleryVersionNode) -> Unit {
    val openIncremental = rememberIncrementalDownloadLauncher(resolve)
    val signedIn by Settings.hasSignedIn.collectAsState()
    val viewedRef = GalleryVersionRef(viewed.gid, viewed.token)
    val verified = remember(viewedRef, signedIn) { mutableStateMapOf<GalleryVersionRef, Int>() }
    val updates = remember(viewedRef, signedIn) { mutableStateMapOf<GalleryVersionRef, Int>() }
    var cleanup by remember(viewedRef) { mutableStateOf<VersionCleanupTarget?>(null) }
    LaunchedEffect(updates) {
        FavouriteStatusRouter.collect { info ->
            val ref = GalleryVersionRef(info.gid, info.token)
            updates[ref] = info.favoriteSlot
            if (ref == viewedRef || ref in verified || info.favoriteSlot in 0..9) verified[ref] = cloudSlot(info.favoriteSlot)
        }
    }
    cleanup?.let { target ->
        key(target) {
            VersionCleanupRequest(
                target,
                signedIn = signedIn,
                verifiedCloudSlot = if (signedIn) verified[target.ref] ?: target.cloudSlot else NOT_FAVORITED,
                onCloudVerified = { verified[target.ref] = it },
                dismiss = { cleanup = null },
            )
        }
    }

    return { node ->
        val ref = node.ref
        val registered = key(ref) {
            val state by DownloadManager.collectDownloadState(ref.gid)
            val record = DownloadManager.getDownloadInfo(ref.gid)
            record to state
        }
        val (record, state) = registered
        val gallery by remember(ref) { EhDB.observeGalleryInfo(ref.gid) }.collectAsState(null)
        val local by remember(ref) { EhDB.observeLocalFavorite(ref.gid) }.collectAsState(initial = null)
        val compatible = ref.canRequest && (record == null || record.token == ref.token) && (gallery == null || gallery?.token == ref.token)
        val exactCloud = if (signedIn) verified[ref] ?: (updates[ref] ?: viewed.favoriteSlot).takeIf { ref == viewedRef }?.let(::cloudSlot) else NOT_FAVORITED
        val cachedCloud = (updates[ref] ?: gallery?.favoriteSlot)?.takeIf { signedIn && it in 0..9 }
        val favorite = if (compatible) VersionFavorites(local, exactCloud ?: cachedCloud).status else VersionFavoriteStatus.Unknown
        val download = when {
            !compatible -> VersionDownloadStatus.Unknown
            state == DownloadInfo.STATE_INVALID -> VersionDownloadStatus.Missing
            state == DownloadInfo.STATE_FINISH -> VersionDownloadStatus.Complete
            else -> VersionDownloadStatus.Incomplete
        }
        VersionStatusAction(
            download,
            favorite,
            onIncremental = if (compatible && canAttemptIncrementalDownload(ref, record?.token, state)) {
                { openIncremental(if (ref == viewedRef) viewed else record?.galleryInfo ?: node.baseInfo()) }
            } else {
                null
            },
            onCleanup = if (compatible) {
                (
                    {
                        val live = DownloadManager.getDownloadInfo(ref.gid)
                        if (live == null || live.token == ref.token) {
                            val info = node.baseInfo().apply {
                                title = title ?: live?.title ?: viewed.title.takeIf { ref == viewedRef }
                                titleJpn = titleJpn ?: live?.titleJpn ?: viewed.titleJpn.takeIf { ref == viewedRef }
                            }
                            cleanup = VersionCleanupTarget(ref, info, live?.let { VersionDownloadSelection(ref, it, downloadLocation, it.dirname) }, exactCloud)
                        }
                    }
                    )
            } else {
                null
            },
        )
    }
}

private fun cloudSlot(slot: Int) = if (slot in 0..9) slot else NOT_FAVORITED

private fun GalleryVersionNode.baseInfo() = BaseGalleryInfo(
    gid = ref.gid,
    token = checkNotNull(ref.token),
    title = title,
    titleJpn = titleJpn,
    thumbKey = thumbKey,
    posted = posted,
    uploader = uploader,
    pages = pages ?: 0,
    category = EhUtils.getCategory(category),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VersionStatusAction(
    download: VersionDownloadStatus,
    favorite: VersionFavoriteStatus,
    onIncremental: (() -> Unit)?,
    onCleanup: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val downloadLabel = stringResource(
        when (download) {
            VersionDownloadStatus.Missing -> R.string.version_download_missing
            VersionDownloadStatus.Incomplete -> R.string.version_download_incomplete
            VersionDownloadStatus.Complete -> R.string.download_state_downloaded
            VersionDownloadStatus.Unknown -> R.string.version_download_unknown
        },
    )
    val favoriteLabel = stringResource(
        when (favorite) {
            VersionFavoriteStatus.Absent -> R.string.version_favorite_absent
            VersionFavoriteStatus.Present -> R.string.version_favorite_present
            VersionFavoriteStatus.Unknown -> R.string.version_favorite_unknown
        },
    )
    val status = stringResource(R.string.version_combined_status, downloadLabel, favoriteLabel)
    val hint = if (onCleanup == null) status else stringResource(R.string.version_status_hint, status)
    val complete = download == VersionDownloadStatus.Complete
    val context = LocalContext.current
    val clickLabel = stringResource(if (complete) R.string.version_already_downloaded else R.string.incremental_download)
    val cleanLabel = stringResource(R.string.version_cleanup)
    val hover = remember { MutableInteractionSource() }
    val hovered by hover.collectIsHoveredAsState()
    val tooltip = rememberTooltipState()
    LaunchedEffect(hovered) {
        if (hovered) tooltip.show() else tooltip.dismiss()
    }
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = { PlainTooltip { Text(hint) } },
        state = tooltip,
        focusable = false,
        enableUserInput = false,
    ) {
        val interaction = if (onIncremental != null || onCleanup != null && complete) {
            Modifier.combinedClickable(
                role = Role.Button,
                onClickLabel = clickLabel,
                onLongClickLabel = cleanLabel,
                onClick = {
                    if (complete) {
                        Toast.makeText(context, clickLabel, Toast.LENGTH_SHORT).show()
                    } else {
                        onIncremental?.invoke()
                    }
                },
                onLongClick = onCleanup,
            )
        } else {
            Modifier.consumeGalleryInfoTaps()
        }
        Box(
            // Reserve only the visible control in the title row. Compose expands touch hit testing.
            modifier.size(32.dp)
                .clip(CircleShape)
                .hoverable(hover)
                .then(interaction)
                .semantics(mergeDescendants = true) { contentDescription = status },
            contentAlignment = Alignment.Center,
        ) {
            VersionStatusGlyph(download, favorite)
        }
    }
}

@Composable
private fun VersionStatusGlyph(download: VersionDownloadStatus, favorite: VersionFavoriteStatus) {
    val colors = MaterialTheme.colorScheme
    val neutral = colors.onSurfaceVariant
    val badgeSize = 13.dp
    Box(Modifier.size(24.dp)) {
        // Cut only the download layer so the real card color shows through the badge.
        Box(
            Modifier.matchParentSize().drawWithCache {
                val radius = badgeSize.toPx() / 2
                val center = Offset(size.width - radius, size.height - radius)
                val cutout = Path().apply { addOval(Rect(center, radius + 0.5.dp.toPx())) }
                val stroke = 1.25.dp.toPx()
                val dial = Offset(9.dp.toPx(), 9.dp.toPx())
                onDrawWithContent {
                    clipPath(cutout, ClipOp.Difference) {
                        drawCircle(neutral, dial.x - stroke / 2, dial, style = Stroke(stroke))
                        if (download == VersionDownloadStatus.Incomplete) {
                            drawLine(neutral, dial, dial + Offset(0f, -4.dp.toPx()), stroke, StrokeCap.Round)
                            drawLine(neutral, dial, dial + Offset(3.dp.toPx(), 2.dp.toPx()), stroke, StrokeCap.Round)
                        }
                        this@onDrawWithContent.drawContent()
                    }
                }
            },
            contentAlignment = AbsoluteAlignment.TopLeft,
        ) {
            val symbol = when (download) {
                VersionDownloadStatus.Missing -> Icons.Default.Download
                VersionDownloadStatus.Incomplete -> null
                VersionDownloadStatus.Complete -> Icons.Default.DownloadDone
                VersionDownloadStatus.Unknown -> Icons.Default.QuestionMark
            }
            if (symbol != null) Icon(symbol, contentDescription = null, modifier = Modifier.padding(2.dp).size(14.dp), tint = neutral)
        }
        Icon(
            when (favorite) {
                VersionFavoriteStatus.Absent -> Icons.Default.FavoriteBorder
                VersionFavoriteStatus.Present -> Icons.Default.Favorite
                VersionFavoriteStatus.Unknown -> Icons.Default.HelpOutline
            },
            contentDescription = null,
            modifier = Modifier.align(AbsoluteAlignment.BottomRight).size(badgeSize),
            tint = if (favorite == VersionFavoriteStatus.Present) colors.primary else neutral,
        )
    }
}

internal data class VersionCleanupChoice(val removeDownload: Boolean, val deleteFiles: Boolean, val removeFavorite: Boolean)

internal data class VersionCleanupTarget(
    val ref: GalleryVersionRef,
    val gallery: BaseGalleryInfo,
    val download: VersionDownloadSelection?,
    val cloudSlot: Int? = null,
)

private enum class VersionCleanupOperation(val label: Int) {
    Download(R.string.version_remove_download),
    Files(R.string.download_remove_dialog_check_text),
    LocalFavorite(R.string.version_remove_local_favorite),
    CloudFavorite(R.string.version_remove_cloud_favorite),
}

internal data class VersionCleanupResult(val succeeded: List<Int>, val failed: List<Int>)

internal suspend fun cleanVersion(
    target: VersionCleanupTarget,
    favorites: VersionFavorites,
    choice: VersionCleanupChoice,
    removeCloud: suspend (BaseGalleryInfo) -> Unit = { removeFromFavorites(it) },
): VersionCleanupResult {
    val completed = mutableListOf<Int>()
    val incomplete = mutableListOf<Int>()
    fun result(operation: VersionCleanupOperation, success: Boolean) {
        (if (success) completed else incomplete).add(operation.label)
    }
    suspend fun compatible() = target.ref.canRequest && target.gallery.gid == target.ref.gid && target.gallery.token == target.ref.token &&
        DownloadManager.getDownloadInfo(target.ref.gid)?.let { it.token == target.ref.token } != false &&
        EhDB.findGalleryInfo(target.ref.gid)?.let { it.token == target.ref.token } != false

    if (choice.removeDownload) {
        val removed = runSuspendCatching {
            target.download?.takeIf { compatible() }?.let { DownloadManager.removeVersionDownload(it, choice.deleteFiles) }
        }.onFailure { logcat("GalleryVersionCleanup", it) }.getOrNull()
        result(VersionCleanupOperation.Download, removed?.removed == true)
        if (choice.deleteFiles) result(VersionCleanupOperation.Files, removed?.filesRemoved == true)
    }
    if (choice.removeFavorite) {
        target.gallery.favoriteSlot = favorites.cloudSlot?.takeIf { it in 0..9 } ?: if (favorites.local == true) LOCAL_FAVORITED else NOT_FAVORITED
        if (favorites.cloudSlot != null && favorites.cloudSlot in 0..9) {
            val success = runSuspendCatching {
                check(compatible() && Settings.hasSignedIn.value)
                removeCloud(target.gallery)
            }.onFailure { logcat("GalleryVersionCleanup", it) }.isSuccess
            result(VersionCleanupOperation.CloudFavorite, success)
        }
        if (favorites.local == true) {
            val success = runSuspendCatching { compatible() && EhDB.removeVersionLocalFavorite(target.gallery) }.onFailure { logcat("GalleryVersionCleanup", it) }.getOrDefault(false)
            if (success) {
                if (target.gallery.favoriteSlot == LOCAL_FAVORITED) target.gallery.favoriteSlot = NOT_FAVORITED
                FavouriteStatusRouter.notify(target.gallery)
            }
            result(VersionCleanupOperation.LocalFavorite, success)
        }
    }
    return VersionCleanupResult(completed, incomplete)
}

@Composable
private fun VersionCleanupRequest(
    target: VersionCleanupTarget,
    signedIn: Boolean,
    verifiedCloudSlot: Int?,
    onCloudVerified: (Int) -> Unit,
    dismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var onlineSlot by remember(target.ref, signedIn) { mutableStateOf(verifiedCloudSlot) }
    var checking by remember(target.ref, signedIn) { mutableStateOf(signedIn && verifiedCloudSlot == null) }
    var working by remember { mutableStateOf(false) }
    val local by remember(target.ref) { EhDB.observeLocalFavorite(target.ref.gid) }.collectAsState(initial = null)
    val gallery by remember(target.ref) { EhDB.observeGalleryInfo(target.ref.gid) }.collectAsState(null)
    val downloadState by DownloadManager.collectDownloadState(target.ref.gid)
    val live = DownloadManager.getDownloadInfo(target.ref.gid)
    val hasDownload = downloadState != DownloadInfo.STATE_INVALID && target.download?.entry === live && live?.token == target.ref.token
    val compatible = (gallery == null || gallery?.token == target.ref.token) && (live == null || live.token == target.ref.token)
    LaunchedEffect(target.ref, signedIn) {
        if (checking) {
            val slot = withContext(Dispatchers.IO) {
                runSuspendCatching {
                    val detail = EhEngine.getGalleryDetail(checkNotNull(target.ref.galleryUrl()))
                    check(detail.gid == target.ref.gid && detail.token == target.ref.token)
                    cloudSlot(detail.favoriteSlot)
                }.onFailure { logcat("GalleryVersionCleanup", it) }.getOrNull()
            }
            onlineSlot = slot
            if (slot != null) onCloudVerified(slot)
            checking = false
        }
    }
    val favorites = VersionFavorites(local, if (signedIn) onlineSlot else NOT_FAVORITED)
    VersionCleanupDialog(
        title = EhUtils.getSuitableTitle(target.gallery),
        hasDownload = hasDownload && compatible,
        hasFavorite = compatible && favorites.status == VersionFavoriteStatus.Present && !checking,
        favoriteUnknown = compatible && favorites.cloudSlot == null,
        checkingFavorite = checking,
        working = working,
        dismiss = dismiss,
        confirm = { choice ->
            working = true
            scope.launch {
                val outcome = withContext(Dispatchers.IO) { cleanVersion(target, favorites, choice) }
                if (R.string.version_remove_cloud_favorite in outcome.succeeded) onCloudVerified(NOT_FAVORITED)
                val message = buildList {
                    if (outcome.succeeded.isNotEmpty()) {
                        add(context.getString(R.string.version_cleanup_success, outcome.succeeded.joinToString(" · ") { context.getString(it) }))
                    }
                    if (outcome.failed.isNotEmpty()) {
                        add(context.getString(R.string.version_cleanup_failure, outcome.failed.joinToString(" · ") { context.getString(it) }))
                    }
                }.joinToString("\n")
                if (message.isNotEmpty()) Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                dismiss()
            }
        },
    )
}

@Composable
internal fun VersionCleanupDialog(
    title: String,
    hasDownload: Boolean,
    hasFavorite: Boolean,
    favoriteUnknown: Boolean = false,
    checkingFavorite: Boolean = false,
    working: Boolean = false,
    dismiss: () -> Unit,
    confirm: (VersionCleanupChoice) -> Unit,
) {
    var removeDownload by remember(hasDownload) { mutableStateOf(false) }
    var deleteFiles by remember(hasDownload) { mutableStateOf(false) }
    var removeFavorite by remember(hasFavorite) { mutableStateOf(false) }
    val download = hasDownload && removeDownload
    val favorite = hasFavorite && removeFavorite
    AlertDialog(
        onDismissRequest = { if (!working) dismiss() },
        title = { Text(stringResource(R.string.version_cleanup)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                    Column {
                        LabeledCheckbox(Modifier.fillMaxWidth(), download, {
                            removeDownload = it
                            if (!it) deleteFiles = false
                        }, stringResource(R.string.version_remove_download), enabled = hasDownload && !working)
                        Row(Modifier.padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Default.SubdirectoryArrowRight,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.outline,
                            )
                            LabeledCheckbox(
                                Modifier.fillMaxWidth(),
                                checked = download && deleteFiles,
                                onCheckedChange = { deleteFiles = it },
                                label = stringResource(R.string.download_remove_dialog_check_text),
                                enabled = download && !working,
                            )
                        }
                    }
                }
                LabeledCheckbox(
                    Modifier.fillMaxWidth(),
                    checked = favorite,
                    onCheckedChange = { removeFavorite = it },
                    label = stringResource(if (favoriteUnknown && hasFavorite) R.string.version_remove_local_favorite else R.string.remove_from_favourites),
                    enabled = hasFavorite && !working,
                )
                if (checkingFavorite) {
                    Text(stringResource(R.string.version_checking_favorite), style = MaterialTheme.typography.bodySmall)
                } else if (favoriteUnknown) {
                    Text(stringResource(R.string.version_favorite_unknown), style = MaterialTheme.typography.bodySmall)
                }
                if (checkingFavorite || working) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        dismissButton = { TextButton(onClick = dismiss, enabled = !working) { Text(stringResource(android.R.string.cancel)) } },
        confirmButton = {
            Button(
                onClick = { confirm(VersionCleanupChoice(download, download && deleteFiles, favorite)) },
                enabled = !working && (download || favorite),
            ) { Text(stringResource(android.R.string.ok)) }
        },
    )
}
