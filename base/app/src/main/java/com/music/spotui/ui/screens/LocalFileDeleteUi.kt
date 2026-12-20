package com.music.spotui.ui.screens

import android.app.Activity
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.data.local.LocalDeleteResult
import com.music.spotui.data.local.LocalDeleteStep
import com.music.spotui.data.local.LocalFileDeleter
import com.music.spotui.data.local.LocalTrack
import kotlinx.coroutines.launch

internal val DestructiveRed = Color(0xFFE04F5F)

@Stable
internal class LocalFileDeleteController(
    val requestDelete: (List<LocalTrack>) -> Unit,
    val isDeleting: () -> Boolean,
)

/**
 * Shared confirmation dialog + `StartIntentSenderForResult` driver for deleting local audio files
 * across Classic [LocalFilesScreen] and Immersive `ImmersiveLocalFilesScreen`.
 */
@Composable
internal fun rememberLocalFileDeleteController(
    containerColor: Color,
    titleColor: Color,
    bodyColor: Color,
    onFinished: (LocalDeleteResult) -> Unit,
): LocalFileDeleteController {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val latestOnFinished by androidx.compose.runtime.rememberUpdatedState(onFinished)
    var pendingConfirm by remember { mutableStateOf<List<LocalTrack>>(emptyList()) }
    var activeSession by remember { mutableStateOf<LocalFileDeleter.Session?>(null) }
    var deleting by remember { mutableStateOf(false) }
    val launcherRef = remember { arrayOfNulls<(android.content.IntentSender) -> Unit>(1) }

    fun finish(session: LocalFileDeleter.Session) {
        scope.launch {
            val result = LocalFileDeleter.finalize(context, session)
            activeSession = null
            deleting = false
            Toast.makeText(context, LocalFileDeleter.summaryMessage(result), Toast.LENGTH_SHORT).show()
            latestOnFinished(result)
        }
    }

    fun handleStep(session: LocalFileDeleter.Session, step: LocalDeleteStep) {
        when (step) {
            is LocalDeleteStep.NeedsIntent -> {
                val launch = launcherRef[0]
                if (launch == null) {
                    finish(session)
                } else {
                    runCatching { launch(step.intentSender) }
                        .onFailure { finish(session) }
                }
            }
            LocalDeleteStep.ReadyToFinalize -> finish(session)
        }
    }

    val intentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult(),
    ) { activityResult ->
        val session = activeSession ?: return@rememberLauncherForActivityResult
        val approved = activityResult.resultCode == Activity.RESULT_OK
        scope.launch {
            val next = session.onIntentResult(approved)
            handleStep(session, next)
        }
    }
    launcherRef[0] = { sender ->
        intentLauncher.launch(IntentSenderRequest.Builder(sender).build())
    }

    if (pendingConfirm.isNotEmpty()) {
        val sampleLimit = 5
        val count = pendingConfirm.size
        val sampleNames = pendingConfirm.take(sampleLimit).map {
            it.title.ifBlank { it.displayName.ifBlank { "Untitled file" } }
        }
        val extra = (count - sampleNames.size).coerceAtLeast(0)
        AlertDialog(
            onDismissRequest = { if (!deleting) pendingConfirm = emptyList() },
            containerColor = containerColor,
            titleContentColor = titleColor,
            textContentColor = bodyColor,
            title = {
                Text(
                    text = if (count == 1) "Delete 1 file from device?" else "Delete $count files from device?",
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = if (count == 1) {
                            "This permanently deletes the selected audio file from your device and cannot be undone."
                        } else {
                            "This permanently deletes the selected audio files from your device and cannot be undone."
                        },
                        fontSize = 13.5.sp,
                        color = bodyColor,
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        sampleNames.forEach { name ->
                            Text(
                                text = "• $name",
                                fontSize = 13.sp,
                                color = titleColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (extra > 0) {
                            Text(
                                text = "…and $extra more",
                                fontSize = 12.5.sp,
                                color = bodyColor,
                            )
                        }
                    }
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !deleting,
                    onClick = { pendingConfirm = emptyList() },
                ) {
                    Text("Cancel", color = titleColor)
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !deleting,
                    onClick = {
                        val targets = pendingConfirm
                        pendingConfirm = emptyList()
                        if (targets.isEmpty()) return@TextButton
                        val session = LocalFileDeleter.Session(context, targets)
                        activeSession = session
                        deleting = true
                        scope.launch {
                            val step = session.start()
                            handleStep(session, step)
                        }
                    },
                ) {
                    Text("Delete", color = DestructiveRed, fontWeight = FontWeight.Bold)
                }
            },
        )
    }

    return remember {
        LocalFileDeleteController(
            requestDelete = { tracks ->
                if (!deleting && tracks.isNotEmpty()) pendingConfirm = tracks
            },
            isDeleting = { deleting },
        )
    }
}

/** Circular selection indicator shared by Classic and Immersive Local Files rows. */
@Composable
internal fun LocalSelectionBadge(
    selected: Boolean,
    accent: Color,
    borderColor: Color,
    checkTint: Color = Color.Black,
    modifier: Modifier = Modifier,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(24.dp)
            .clip(CircleShape)
            .background(if (selected) accent else Color.Transparent)
            .then(
                if (selected) Modifier
                else Modifier.border(1.75.dp, borderColor.copy(alpha = 0.7f), CircleShape),
            ),
    ) {
        if (selected) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null,
                tint = checkTint,
                modifier = Modifier.size(15.dp),
            )
        }
    }
}

/** Floating bottom bar shown while multi-selecting files to delete from the device. */
@Composable
internal fun LocalDeleteBottomBar(
    selectedCount: Int,
    deleting: Boolean,
    surfaceColor: Color,
    borderColor: Color,
    horizontalPadding: Dp,
    bottomPadding: Dp,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPadding)
            .padding(bottom = bottomPadding),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(surfaceColor)
                .border(1.dp, borderColor.copy(alpha = 0.2f), RoundedCornerShape(18.dp))
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(
                onClick = onDelete,
                enabled = selectedCount > 0 && !deleting,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = DestructiveRed,
                    contentColor = Color.White,
                    disabledContainerColor = DestructiveRed.copy(alpha = 0.3f),
                    disabledContentColor = Color.White.copy(alpha = 0.55f),
                ),
                modifier = Modifier.fillMaxWidth().height(46.dp),
            ) {
                if (deleting) {
                    CircularProgressIndicator(
                        color = Color.White,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Deleting…", fontWeight = FontWeight.SemiBold, fontSize = 14.5.sp)
                } else {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = null,
                        modifier = Modifier.size(19.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    val label = if (selectedCount > 0) "Delete from device ($selectedCount)" else "Delete from device"
                    Text(label, fontWeight = FontWeight.SemiBold, fontSize = 14.5.sp, maxLines = 1)
                }
            }
        }
    }
}
