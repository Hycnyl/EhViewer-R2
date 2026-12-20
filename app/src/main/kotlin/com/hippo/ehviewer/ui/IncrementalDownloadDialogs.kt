// Copyright 2026 Hycnyl. SPDX-License-Identifier: GPL-3.0-or-later
package com.hippo.ehviewer.ui

import android.widget.Toast
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.ehviewer.core.database.model.DownloadInfo
import com.ehviewer.core.i18n.R
import com.ehviewer.core.model.BaseGalleryInfo
import com.ehviewer.core.ui.component.LabeledCheckbox
import com.ehviewer.core.util.logcat
import com.hippo.ehviewer.client.EhUtils
import com.hippo.ehviewer.client.data.GalleryVersionRef
import com.hippo.ehviewer.client.data.IncrementalDiscovery
import com.hippo.ehviewer.client.data.IncrementalDiscoveryIssue
import com.hippo.ehviewer.download.DownloadManager
import com.hippo.ehviewer.download.DownloadService
import com.hippo.ehviewer.download.IncrementalDownload
import com.hippo.ehviewer.download.IncrementalEstimate
import com.hippo.ehviewer.download.IncrementalPhase
import com.hippo.ehviewer.download.IncrementalPreview
import com.hippo.ehviewer.download.IncrementalRequest
import com.hippo.ehviewer.download.IncrementalStatus
import com.hippo.ehviewer.download.IncrementalStep
import com.hippo.ehviewer.download.canAttemptIncrementalDownload
import com.hippo.ehviewer.download.isQueuedDownload
import com.hippo.ehviewer.ui.tools.DialogState
import kotlinx.coroutines.launch

@Composable
internal fun rememberIncrementalDownloadLauncher(
    resolve: suspend (GalleryVersionRef) -> IncrementalDiscovery,
): (BaseGalleryInfo) -> Unit {
    val context = LocalContext.current
    val status by IncrementalDownload.state.collectAsState()
    var shown by remember { mutableStateOf<GalleryVersionRef?>(null) }

    status?.takeIf { GalleryVersionRef(it.target.gid, it.target.token) == shown }?.let { current ->
        IncrementalTaskDialog(current) { shown = null }
    }

    return remember(resolve, context) {
        open@{ target ->
            val ref = GalleryVersionRef(target.gid, target.token)
            val registered = DownloadManager.getDownloadInfo(ref.gid)
            if (!canAttemptIncrementalDownload(ref, registered?.token, registered?.state ?: DownloadInfo.STATE_INVALID)) return@open
            val running = IncrementalDownload.state.value
            if (running?.target?.let { it.gid == ref.gid && it.token == ref.token } == true && running.active ||
                IncrementalDownload.start(IncrementalRequest(target) { resolve(ref) })
            ) {
                shown = ref
            } else {
                Toast.makeText(context, R.string.incremental_task_busy, Toast.LENGTH_SHORT).show()
            }
        }
    }
}

@Composable
internal fun IncrementalTaskDialog(status: IncrementalStatus, dismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val labelDialog = remember { DialogState() }
    var choosingLabel by remember(status.target, status.decisionId) { mutableStateOf(false) }
    Box { labelDialog.Place() }

    fun submit(ordinary: Boolean, pause: Boolean = false) {
        choosingLabel = true
        scope.launch {
            try {
                val target = status.target
                val registered = DownloadManager.getDownloadInfo(target.gid)
                val label = if (registered == null) with(labelDialog) { selectNewDownloadLabel() } else null
                if (ordinary) {
                    val current = DownloadManager.getDownloadInfo(target.gid)
                    if (current != null && current.token != target.token) {
                        Toast.makeText(context, R.string.incremental_destination_changed, Toast.LENGTH_SHORT).show()
                    } else if (IncrementalDownload.downloadNormally(status)) {
                        if (current?.state == DownloadInfo.STATE_FINISH || current?.state?.isQueuedDownload == true) {
                            dismiss()
                            return@launch
                        }
                        with(context) {
                            if (current == null) {
                                DownloadService.startDownload(target, label)
                            } else {
                                DownloadService.startRangeDownload(longArrayOf(target.gid))
                            }
                        }
                        dismiss()
                    }
                } else if (IncrementalDownload.approve(status, label, pause)) {
                    runCatching { with(context) { DownloadService.keepIncrementalRunning() } }.onFailure { logcat(it) }
                }
            } finally {
                choosingLabel = false
            }
        }
    }

    IncrementalProgressDialog(
        status,
        dismiss = dismiss,
        cancel = { IncrementalDownload.cancel(status) },
        choosingLabel = choosingLabel,
        retry = { IncrementalDownload.retry(status) },
        continueDownload = { submit(ordinary = false, pause = it) },
        normalDownload = { submit(ordinary = true) },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun IncrementalProgressDialog(
    status: IncrementalStatus,
    dismiss: () -> Unit,
    cancel: () -> Unit,
    galleryTitle: String = EhUtils.getSuitableTitle(status.target),
    choosingLabel: Boolean = false,
    retry: () -> Unit = {},
    continueDownload: (Boolean) -> Unit = {},
    normalDownload: () -> Unit,
) {
    var pause by remember(status.target, status.decisionId) { mutableStateOf(false) }
    val preview = status.preview
    val reviewing = status.phase == IncrementalPhase.Review
    val estimate = preview?.estimate(pause)
    val dismissTask = {
        if (status.active && !status.canRunInBackground) cancel()
        dismiss()
    }
    val scroll = rememberScrollState()
    LaunchedEffect(status.phase) { scroll.scrollTo(0) }
    BasicAlertDialog(
        onDismissRequest = dismissTask,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Surface(shape = AlertDialogDefaults.shape, color = AlertDialogDefaults.containerColor) {
            Column(Modifier.fillMaxWidth()) {
                Text(
                    stringResource(R.string.incremental_download),
                    Modifier.padding(start = 24.dp, top = 20.dp, end = 24.dp, bottom = 12.dp),
                    style = MaterialTheme.typography.headlineSmall,
                    color = AlertDialogDefaults.titleContentColor,
                )
                Column(
                    Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(min = 220.dp).verticalScroll(scroll)
                        .padding(start = 24.dp, end = 24.dp, bottom = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    IncrementalStepper(status.step, complete = status.phase == IncrementalPhase.Queued)
                    Text(
                        galleryTitle,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    ProvideTextStyle(MaterialTheme.typography.bodyMedium) {
                        Crossfade(targetState = status.phase, animationSpec = tween(140), label = "Incremental phase") { phase ->
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (status.targetPaused && (phase == IncrementalPhase.Review || phase.step == null && phase != IncrementalPhase.Queued && phase != IncrementalPhase.TargetFinished)) {
                                    Text(stringResource(R.string.incremental_target_paused), style = MaterialTheme.typography.bodySmall)
                                }
                                if (status.pausedSources > 0) {
                                    Text(
                                        stringResource(R.string.incremental_sources_already_paused, status.pausedSources),
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                                if (phase == IncrementalPhase.Review && preview != null && estimate != null) {
                                    IncrementalPreviewContent(preview, estimate, pause, onPauseChange = { pause = it })
                                } else {
                                    IncrementalPhaseContent(status, phase)
                                }
                            }
                        }
                    }
                }
                FlowRow(
                    Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 2.dp, bottom = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
                ) {
                    when {
                        status.canRunInBackground -> {
                            TextButton(onClick = dismiss) { Text(stringResource(R.string.incremental_run_in_background)) }
                            TextButton(onClick = cancel) { Text(stringResource(android.R.string.cancel)) }
                        }
                        reviewing -> {
                            TextButton(onClick = dismissTask) { Text(stringResource(android.R.string.cancel)) }
                            if (estimate?.reuse == 0) {
                                Button(onClick = normalDownload, enabled = !choosingLabel) { Text(stringResource(R.string.incremental_normal)) }
                                TextButton(onClick = { continueDownload(pause) }, enabled = false) { Text(stringResource(R.string.incremental_continue)) }
                            } else {
                                TextButton(onClick = normalDownload, enabled = !choosingLabel) { Text(stringResource(R.string.incremental_normal)) }
                                Button(onClick = { continueDownload(pause) }, enabled = !choosingLabel && estimate != null) {
                                    Text(stringResource(R.string.incremental_continue))
                                }
                            }
                        }
                        status.canDownloadNormally -> {
                            TextButton(onClick = dismissTask) { Text(stringResource(android.R.string.cancel)) }
                            if (status.canRetry) {
                                TextButton(onClick = normalDownload, enabled = !choosingLabel) { Text(stringResource(R.string.incremental_normal)) }
                                Button(onClick = retry, enabled = !choosingLabel) { Text(stringResource(R.string.action_retry)) }
                            } else {
                                Button(onClick = normalDownload, enabled = !choosingLabel) { Text(stringResource(R.string.incremental_normal)) }
                            }
                        }
                        status.active -> TextButton(onClick = if (status.step == IncrementalStep.Execute) cancel else dismissTask) {
                            Text(stringResource(android.R.string.cancel))
                        }
                        else -> TextButton(onClick = dismiss) { Text(stringResource(android.R.string.ok)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun IncrementalPhaseContent(status: IncrementalStatus, phase: IncrementalPhase) {
    Text(
        when (phase) {
            IncrementalPhase.Versions -> stringResource(R.string.incremental_versions)
            IncrementalPhase.DiscoveryFailed -> stringResource(
                if (status.discoveryIssue == IncrementalDiscoveryIssue.First) R.string.incremental_discovery_first else R.string.incremental_discovery_gnd,
            )
            IncrementalPhase.Matching, IncrementalPhase.Review -> stringResource(R.string.incremental_matching)
            IncrementalPhase.AnalysisFailed -> stringResource(R.string.incremental_analysis_failed)
            IncrementalPhase.Rechecking -> stringResource(R.string.incremental_rechecking)
            IncrementalPhase.Copying -> stringResource(R.string.incremental_copying, status.reused, status.planned)
            IncrementalPhase.Queueing, IncrementalPhase.Queued -> stringResource(R.string.incremental_summary, status.reused, status.remaining)
            IncrementalPhase.NoSource -> stringResource(R.string.incremental_no_source)
            IncrementalPhase.TargetFinished -> stringResource(R.string.incremental_target_finished)
            IncrementalPhase.OrdinaryDownload -> stringResource(R.string.incremental_normal)
            IncrementalPhase.Cancelled -> stringResource(R.string.incremental_cancelled, status.reused)
            IncrementalPhase.Busy -> stringResource(R.string.incremental_busy)
            IncrementalPhase.Failed -> stringResource(R.string.incremental_failed)
        },
    )
    when (phase) {
        IncrementalPhase.Copying -> LinearProgressIndicator(
            progress = { if (status.planned == 0) 0f else status.reused.toFloat() / status.planned },
            modifier = Modifier.fillMaxWidth(),
        )
        IncrementalPhase.Versions, IncrementalPhase.Matching, IncrementalPhase.Rechecking -> LinearProgressIndicator(Modifier.fillMaxWidth())
        else -> Unit
    }
    if (phase == IncrementalPhase.Failed) {
        status.detail?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable
private fun IncrementalStepper(current: IncrementalStep, complete: Boolean) {
    val labelHeight = MaterialTheme.typography.labelLarge.lineHeight
    val diameter = with(LocalDensity.current) { maxOf(30.dp, labelHeight.toDp() + 4.dp) }
    val colors = MaterialTheme.colorScheme
    val finishedLabel = stringResource(R.string.download_state_finish)
    val steps = IncrementalStep.entries
    Box(Modifier.fillMaxWidth()) {
        Canvas(Modifier.fillMaxWidth().height(diameter)) {
            val cell = size.width / steps.size
            val radius = diameter.toPx() / 2
            val direction = if (layoutDirection == LayoutDirection.Ltr) 1f else -1f
            val start = if (direction > 0) 0f else size.width
            for (i in 0 until steps.lastIndex) {
                val from = cell * (i + 0.5f) + radius
                val to = cell * (i + 1.5f) - radius
                if (to > from) {
                    drawLine(
                        if (i < current.ordinal) colors.primary else colors.outlineVariant,
                        Offset(start + direction * from, size.height / 2),
                        Offset(start + direction * to, size.height / 2),
                        strokeWidth = 2.dp.toPx(),
                    )
                }
            }
        }
        Row(Modifier.fillMaxWidth()) {
            for (step in steps) {
                val active = step == current
                val finished = complete || step < current
                val highlighted = active || finished
                Column(
                    Modifier.weight(1f).semantics(mergeDescendants = true) {
                        selected = active
                        if (finished) stateDescription = finishedLabel
                    },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Surface(
                        modifier = Modifier.size(diameter),
                        shape = CircleShape,
                        color = if (highlighted) colors.primary else colors.surfaceContainerHighest,
                        contentColor = if (highlighted) colors.onPrimary else colors.onSurfaceVariant,
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            if (finished) {
                                Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                            } else {
                                Text((step.ordinal + 1).toString(), style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    }
                    Text(
                        stringResource(
                            when (step) {
                                IncrementalStep.Prepare -> R.string.incremental_step_prepare
                                IncrementalStep.Preview -> R.string.incremental_step_preview
                                IncrementalStep.Execute -> R.string.incremental_step_execute
                            },
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (active) colors.primary else colors.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

@Composable
private fun IncrementalPreviewContent(preview: IncrementalPreview, estimate: IncrementalEstimate, pause: Boolean, onPauseChange: (Boolean) -> Unit) {
    if (preview.planChanged) {
        Text(stringResource(R.string.incremental_plan_changed), color = MaterialTheme.colorScheme.primary)
    }
    IncrementalPageStatistics(estimate)
    if (preview.incompleteDiscovery) Text(stringResource(R.string.incremental_discovery_partial), style = MaterialTheme.typography.bodySmall)
    if (preview.incompleteAnalysis) Text(stringResource(R.string.incremental_analysis_partial), style = MaterialTheme.typography.bodySmall)

    when {
        estimate.existing == estimate.total -> Text(stringResource(R.string.incremental_all_local), style = MaterialTheme.typography.bodySmall)
        preview.planned == 0 -> Text(stringResource(R.string.incremental_no_match), style = MaterialTheme.typography.bodySmall)
    }
    Text(stringResource(R.string.incremental_reuse_sources, preview.sources.size), style = MaterialTheme.typography.titleSmall)
    if (preview.sourcesNeedingPause.isNotEmpty()) {
        LabeledCheckbox(
            modifier = Modifier.fillMaxWidth(),
            checked = pause,
            onCheckedChange = onPauseChange,
            label = stringResource(R.string.incremental_pause_sources),
        )
    }
    if (preview.sources.isNotEmpty()) {
        Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Column(Modifier.fillMaxWidth()) {
                preview.sources.forEachIndexed { index, source ->
                    if (index > 0) HorizontalDivider(Modifier.padding(horizontal = 12.dp), color = MaterialTheme.colorScheme.outlineVariant)
                    val state = stringResource(
                        when (source.state) {
                            DownloadInfo.STATE_FINISH -> R.string.download_state_finish
                            DownloadInfo.STATE_WAIT -> R.string.download_state_wait
                            DownloadInfo.STATE_DOWNLOAD -> R.string.download_state_downloading
                            DownloadInfo.STATE_FAILED -> R.string.download_state_failed
                            else -> R.string.download_state_none
                        },
                    )
                    Column(
                        Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(source.title, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(
                            if (source.state.isQueuedDownload) stringResource(R.string.incremental_source_needs_pause, state) else state,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun IncrementalPageStatistics(estimate: IncrementalEstimate) {
    val colors = MaterialTheme.colorScheme
    val statistics = listOf(
        Triple(R.string.incremental_preview_existing, estimate.existing, colors.secondary),
        Triple(R.string.incremental_preview_reuse, estimate.reuse, colors.primary),
        Triple(R.string.incremental_preview_remaining, estimate.download, colors.outline),
    )
    Surface(shape = MaterialTheme.shapes.medium, color = colors.surfaceContainerHighest) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.incremental_preview_total, estimate.total), style = MaterialTheme.typography.titleMedium)
            Row(Modifier.fillMaxWidth().height(8.dp).clip(CircleShape)) {
                for ((_, count, color) in statistics) {
                    if (count > 0) Spacer(Modifier.weight(count.toFloat()).fillMaxHeight().background(color))
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((label, count, color) in statistics) {
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Spacer(Modifier.size(6.dp).clip(CircleShape).background(color))
                            Text(count.toString(), style = MaterialTheme.typography.titleMedium)
                        }
                        Text(stringResource(label), style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                    }
                }
            }
        }
    }
}
