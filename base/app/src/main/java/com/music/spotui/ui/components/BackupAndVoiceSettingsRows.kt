/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.ui.components

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.engine.R
import com.music.spotui.data.EnsembleBackup
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppText
import com.music.spotui.zeek.ZeekVoiceStudioSheet
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Shared Settings rows for JSON Backup/Restore and launching Zeek Voice Studio. */
@Composable
fun BackupAndVoiceSettingsRows() {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var showVoiceStudio by remember { mutableStateOf(false) }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val res = EnsembleBackup.exportToUri(ctx, uri)
                Toast.makeText(
                    ctx,
                    if (res.isSuccess) "Backup exported" else "Export failed: ${res.exceptionOrNull()?.message}",
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val res = EnsembleBackup.importFromUri(ctx, uri)
                Toast.makeText(
                    ctx,
                    res.fold(
                        onSuccess = { "Restored ${it.sectionsRestored} section(s)" },
                        onFailure = { "Restore failed: ${it.message}" },
                    ),
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    Column(
        Modifier
            .fillMaxWidth()
            .clickable { showVoiceStudio = true }
            .padding(horizontal = 20.dp, vertical = 12.dp),
    ) {
        Text(stringResource(R.string.zeek_voice_studio), color = AppText, fontSize = 16.sp)
        Text("Offline system, Microsoft Edge, and Éist voices", color = AppMuted, fontSize = 12.sp)
    }

    Column(
        Modifier
            .fillMaxWidth()
            .clickable {
                val stamp = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
                exportLauncher.launch("ensemble-backup-$stamp.json")
            }
            .padding(horizontal = 20.dp, vertical = 12.dp),
    ) {
        Text(stringResource(R.string.zeek_backup_export), color = AppText, fontSize = 16.sp)
        Text(stringResource(R.string.zeek_backup_detail), color = AppMuted, fontSize = 12.sp)
    }

    Column(
        Modifier
            .fillMaxWidth()
            .clickable { importLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) }
            .padding(horizontal = 20.dp, vertical = 12.dp),
    ) {
        Text(stringResource(R.string.zeek_backup_import), color = AppText, fontSize = 16.sp)
        Text("Merge preferences and custom vibes from a backup file", color = AppMuted, fontSize = 12.sp)
    }

    if (showVoiceStudio) {
        ZeekVoiceStudioSheet(onDismiss = { showVoiceStudio = false })
    }
}
