package com.hippo.ehviewer.ui.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import com.ehviewer.core.database.model.DownloadInfo
import com.ehviewer.core.i18n.R
import com.ehviewer.core.ui.component.IconTooltip
import com.hippo.ehviewer.client.data.GalleryVersionRef

@Composable
internal fun GalleryDownloadButton(
    state: Int,
    canAdd: Boolean,
    onAdd: () -> Unit,
    onResume: () -> Unit,
    onPause: () -> Unit,
    onRead: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
    incremental: Boolean = false,
    onOpenIncremental: (() -> Unit)? = null,
    onToggleMode: (() -> Unit)? = null,
) {
    val (status, action, onClick) = when (state) {
        DownloadInfo.STATE_INVALID -> Triple(R.string.download, R.string.download, onAdd)
        DownloadInfo.STATE_NONE -> Triple(R.string.download_state_none, R.string.tooltip_start_download, onResume)
        DownloadInfo.STATE_WAIT -> Triple(R.string.download_state_wait, R.string.tooltip_pause_download, onPause)
        DownloadInfo.STATE_DOWNLOAD -> Triple(R.string.download_state_downloading, R.string.tooltip_pause_download, onPause)
        DownloadInfo.STATE_FAILED -> Triple(R.string.download_state_failed, R.string.tooltip_start_download, onResume)
        DownloadInfo.STATE_FINISH -> Triple(R.string.download_state_downloaded, R.string.read, onRead)
        else -> error("Unknown download state $state")
    }
    val existing = state != DownloadInfo.STATE_INVALID
    val split = state != DownloadInfo.STATE_FINISH && onOpenIncremental != null && onToggleMode != null
    val incrementalMode = split && incremental
    val enabled = existing || canAdd || incrementalMode
    val colors = ButtonDefaults.filledTonalButtonColors()
    Surface(
        modifier = modifier.minimumInteractiveComponentSize(),
        shape = ButtonDefaults.shape,
        color = if (enabled) colors.containerColor else colors.disabledContainerColor,
        contentColor = if (enabled) colors.contentColor else colors.disabledContentColor,
    ) {
        val toggleWidth = 48.dp
        val circleSize = 28.dp
        val labelPlacement = if (split) {
            Modifier.padding(vertical = 2.dp).layout { measurable, constraints ->
                // Center on the whole capsule, reserving the visible circle symmetrically.
                val reserve = circleSize.roundToPx()
                val label = measurable.measure(constraints.copy(minWidth = 0, maxWidth = (constraints.maxWidth - reserve).coerceAtLeast(0)))
                val width = if (constraints.hasBoundedWidth) constraints.maxWidth else constraints.constrainWidth(label.width + reserve)
                layout(width, label.height) {
                    label.placeRelative((width + toggleWidth.roundToPx() - label.width) / 2, 0)
                }
            }
        } else {
            Modifier.padding(ButtonDefaults.ContentPadding)
        }
        val primary: @Composable (Modifier) -> Unit = { placement ->
            Box(
                modifier = placement
                    .combinedClickable(
                        enabled = enabled,
                        role = Role.Button,
                        onClickLabel = stringResource(if (incrementalMode) R.string.incremental_download else action),
                        onLongClickLabel = if (existing) stringResource(R.string.download_remove_dialog_title) else null,
                        onLongClick = if (existing) onRemove else null,
                        onClick = if (incrementalMode) checkNotNull(onOpenIncremental) else onClick,
                    )
                    .defaultMinSize(minWidth = ButtonDefaults.MinWidth, minHeight = ButtonDefaults.MinHeight)
                    .then(labelPlacement),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    stringResource(if (incrementalMode) R.string.incremental_download else status),
                    style = MaterialTheme.typography.labelLarge,
                    textAlign = TextAlign.Center,
                    overflow = TextOverflow.Ellipsis,
                    maxLines = if (incrementalMode) 2 else 1,
                )
            }
        }
        if (split) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                primary(Modifier.weight(1f))
                val label = stringResource(if (incrementalMode) R.string.gallery_switch_to_normal else R.string.gallery_switch_to_incremental)
                IconTooltip(label) {
                    IconButton(
                        onClick = checkNotNull(onToggleMode),
                        modifier = Modifier.size(width = toggleWidth, height = ButtonDefaults.MinHeight),
                    ) {
                        Box(
                            Modifier.size(circleSize).background(LocalContentColor.current.copy(alpha = 0.10f), CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Default.Repeat, contentDescription = label, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        } else {
            primary(Modifier)
        }
    }
}

@Composable
internal fun rememberGalleryIncrementalMode(ref: GalleryVersionRef, available: Boolean) = remember(ref, available) { mutableStateOf(false) }

@Composable
internal fun GalleryDetailPrimaryActions(
    expanded: Boolean,
    readText: String,
    onRead: () -> Unit,
    download: @Composable (Modifier) -> Unit,
    modifier: Modifier = Modifier,
) {
    val read: @Composable (Modifier) -> Unit = { placement ->
        Button(onClick = onRead, shapes = ButtonDefaults.shapes(), modifier = placement) {
            Text(readText, overflow = TextOverflow.Ellipsis, maxLines = 1)
        }
    }
    if (expanded) {
        Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(16.dp))
            read(Modifier.height(56.dp).padding(horizontal = 16.dp).width(192.dp))
            Spacer(Modifier.height(24.dp))
            download(Modifier.height(56.dp).padding(horizontal = 16.dp).width(192.dp))
        }
    } else {
        Row(modifier, verticalAlignment = Alignment.CenterVertically) {
            download(Modifier.padding(horizontal = 4.dp).weight(1f))
            read(Modifier.padding(horizontal = 4.dp).weight(1f))
        }
    }
}
