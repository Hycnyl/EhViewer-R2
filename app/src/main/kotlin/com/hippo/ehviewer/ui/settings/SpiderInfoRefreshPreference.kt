// Copyright 2026 Hycnyl. SPDX-License-Identifier: GPL-3.0-or-later
package com.hippo.ehviewer.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ehviewer.core.i18n.R
import com.hippo.ehviewer.download.SpiderInfoRefresh
import com.hippo.ehviewer.download.SpiderInfoRefreshPhase
import com.hippo.ehviewer.download.SpiderInfoRefreshProblem
import com.hippo.ehviewer.download.SpiderInfoRefreshState

@Composable
internal fun SpiderInfoRefreshPreference() {
    val refresh by SpiderInfoRefresh.state.collectAsState()
    var confirming by rememberSaveable { mutableStateOf(false) }
    var details by rememberSaveable { mutableStateOf(false) }
    val title = stringResource(R.string.spider_info_refresh)
    Preference(
        title = title,
        summary = refresh?.takeIf { it.active && it.total > 0 }?.let {
            stringResource(R.string.spider_info_refresh_progress, it.processed, it.total, it.total - it.processed)
        } ?: stringResource(R.string.spider_info_refresh_summary),
        onClick = {
            if (refresh == null) confirming = true else details = true
        },
    )

    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text(title) },
            text = { Text(stringResource(R.string.spider_info_refresh_confirm)) },
            confirmButton = {
                TextButton(onClick = {
                    confirming = false
                    details = true
                    SpiderInfoRefresh.start()
                }) { Text(title) }
            },
            dismissButton = {
                TextButton(onClick = { confirming = false }) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }

    val status = refresh
    if (details && status != null) {
        AlertDialog(
            onDismissRequest = { details = false },
            title = { Text(title) },
            text = { SpiderInfoRefreshDetails(status) },
            confirmButton = {
                if (status.active) {
                    TextButton(onClick = SpiderInfoRefresh::cancel, enabled = status.phase == SpiderInfoRefreshPhase.Running) {
                        Text(stringResource(R.string.spider_info_refresh_cancel))
                    }
                } else {
                    TextButton(onClick = {
                        details = false
                        confirming = true
                    }) { Text(stringResource(R.string.spider_info_refresh_again)) }
                }
            },
            dismissButton = {
                TextButton(onClick = { details = false }) { Text(stringResource(R.string.spider_info_refresh_close)) }
            },
        )
    }
}

@Composable
private fun SpiderInfoRefreshDetails(state: SpiderInfoRefreshState) {
    LazyColumn(
        modifier = Modifier.fillMaxWidth().heightIn(max = 400.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (state.active) {
                    if (state.total > 0) {
                        LinearProgressIndicator(progress = { state.processed.toFloat() / state.total }, modifier = Modifier.fillMaxWidth())
                    } else {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                }
                Text(stringResource(R.string.spider_info_refresh_progress, state.processed, state.total, state.total - state.processed))
                val status = when (state.phase) {
                    SpiderInfoRefreshPhase.Cancelling -> R.string.spider_info_refresh_cancelling
                    SpiderInfoRefreshPhase.Cancelled -> R.string.spider_info_refresh_cancelled
                    SpiderInfoRefreshPhase.Failed -> R.string.spider_info_refresh_failed
                    else -> null
                }
                status?.let { Text(stringResource(it)) }
                if (state.active) {
                    state.current?.let { Text(it, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall) }
                }
                Text(stringResource(R.string.spider_info_refresh_counts, state.complete, state.created, state.partial, state.unavailable, state.deferred))
            }
        }
        items(state.issues, key = { it.gid }) { issue ->
            Column {
                Text(issue.title.ifBlank { issue.gid.toString() }, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    stringResource(
                        when (issue.reason) {
                            SpiderInfoRefreshProblem.Active -> R.string.spider_info_refresh_active
                            SpiderInfoRefreshProblem.Directory -> R.string.spider_info_refresh_directory
                            SpiderInfoRefreshProblem.Identity -> R.string.spider_info_refresh_identity
                            SpiderInfoRefreshProblem.Request -> R.string.spider_info_refresh_request
                            SpiderInfoRefreshProblem.Partial -> R.string.spider_info_refresh_incomplete
                            SpiderInfoRefreshProblem.Storage -> R.string.spider_info_refresh_storage
                            SpiderInfoRefreshProblem.Cache -> R.string.spider_info_refresh_cache
                        },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
