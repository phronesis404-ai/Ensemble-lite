/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.myspoti.engine.R

/** YouRadio's Home shortcut artwork, visually distinct from Zeek's violet ZK monogram. */
@Composable
fun YouRadioShortcutArt(modifier: Modifier = Modifier) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .clip(RoundedCornerShape(4.dp))
            .background(
                Brush.linearGradient(
                    listOf(Color(0xFF0EA5E9), Color(0xFF14B8A6), Color(0xFF10B981)),
                ),
            ),
    ) {
        Icon(
            imageVector = Icons.Rounded.Sensors,
            contentDescription = stringResource(R.string.youradio_title),
            tint = Color.White,
            modifier = Modifier.size(26.dp),
        )
    }
}
