/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.myspoti.engine.R

/** Compact artwork mark for the DJ (EL) Home shortcut. */
@Composable
fun ZeekShortcutArt(modifier: Modifier = Modifier) {
    Image(
        painter = painterResource(id = R.drawable.el_dj_logo),
        contentDescription = stringResource(R.string.zeek_title),
        contentScale = ContentScale.Crop,
        modifier = modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(4.dp)),
    )
}
