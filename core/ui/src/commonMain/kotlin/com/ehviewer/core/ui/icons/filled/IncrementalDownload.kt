// Copyright 2026 Hycnyl. SPDX-License-Identifier: GPL-3.0-or-later
package com.ehviewer.core.ui.icons.filled

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp
import com.ehviewer.core.ui.icons.EhIcons

private val incrementalDownloadIcon = ImageVector.Builder("IncrementalDownload", 24.dp, 24.dp, 24f, 24f).apply {
    path(fill = SolidColor(Color.Black)) {
        moveTo(3f, 2f)
        lineTo(15f, 2f)
        lineTo(15f, 4f)
        lineTo(5f, 4f)
        lineTo(5f, 17f)
        lineTo(3f, 17f)
        close()
        moveTo(7f, 6f)
        lineTo(16f, 6f)
        lineTo(16f, 8f)
        lineTo(9f, 8f)
        lineTo(9f, 20f)
        lineTo(13f, 20f)
        lineTo(13f, 22f)
        lineTo(7f, 22f)
        close()
        moveTo(17f, 9f)
        lineTo(19f, 9f)
        lineTo(19f, 16f)
        lineTo(21f, 14f)
        lineTo(22.4f, 15.4f)
        lineTo(18f, 20f)
        lineTo(13.6f, 15.4f)
        lineTo(15f, 14f)
        lineTo(17f, 16f)
        close()
        moveTo(14f, 21f)
        lineTo(22f, 21f)
        lineTo(22f, 22f)
        lineTo(14f, 22f)
        close()
    }
}.build()

val EhIcons.Filled.IncrementalDownload get() = incrementalDownloadIcon
