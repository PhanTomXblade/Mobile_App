package com.backup.mobile.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.backup.mobile.ui.icons.GalleryIcons
import com.backup.mobile.ui.theme.LocalBackupColors

/** Cloud-style status sheet opened from the gallery top bar or status card. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CloudStatusSheet(
    state: GalleryUiState,
    onDismiss: () -> Unit,
    onToggleAutoBackup: (Boolean) -> Unit,
    onBackUpAll: () -> Unit,
    onPauseAll: () -> Unit,
    onResumeAll: () -> Unit,
    onRetryFailed: () -> Unit,
    onOpenQueue: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val summary = state.cloudSummary
    val semantic = LocalBackupColors.current
    val ratio = if (summary.totalGalleryCount > 0) {
        (summary.backedUpCount.toFloat() / summary.totalGalleryCount.toFloat()).coerceIn(0f, 1f)
    } else 0f

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Header
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    imageVector = when (summary.state) {
                        CloudBannerState.ALL_BACKED_UP -> GalleryIcons.CloudDone
                        CloudBannerState.OFFLINE, CloudBannerState.NEEDS_ATTENTION -> GalleryIcons.CloudOff
                        CloudBannerState.PAUSED -> GalleryIcons.Pause
                        else -> GalleryIcons.CloudUpload
                    },
                    contentDescription = null,
                    tint = when (summary.tone) {
                        SemanticTone.VERIFIED -> semantic.verified
                        SemanticTone.TRANSFERRING -> semantic.transferring
                        SemanticTone.WAITING -> semantic.waiting
                        SemanticTone.FAILED -> semantic.failed
                        SemanticTone.NEUTRAL -> MaterialTheme.colorScheme.primary
                    },
                    modifier = Modifier.size(30.dp),
                )
                Column(Modifier.weight(1f)) {
                    Text(
                        text = summary.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = summary.subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // Cloud library coverage bar
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "PC Cloud Library (${state.settings.destinationLabel})",
                        style = MaterialTheme.typography.labelLarge,
                    )
                    Text(
                        text = "${summary.backedUpCount} / ${summary.totalGalleryCount} verified",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                LinearProgressIndicator(
                    progress = { ratio },
                    color = semantic.verified,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(8.dp)
                        .clip(RoundedCornerShape(4.dp)),
                )
                Text(
                    text = when {
                        state.pairedPc == null -> "Pair a PC in Settings"
                        state.connection == ConnectionStatus.UNREACHABLE -> "Waiting for ${state.settings.destinationLabel} to reconnect"
                        else -> "Destination · ${state.settings.destinationLabel}"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            HorizontalDivider()

            // Auto-backup switch
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                    Text("Auto-backup", style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = "Automatically upload ${state.settings.scope.label.lowercase()}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = state.settings.autoBackupEnabled,
                    onCheckedChange = onToggleAutoBackup,
                )
            }

            // Primary cloud action buttons
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when (summary.state) {
                    CloudBannerState.UPLOADING -> {
                        FilledTonalButton(
                            onClick = { onPauseAll(); onDismiss() },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("Pause uploads")
                        }
                    }
                    CloudBannerState.PAUSED -> {
                        Button(
                            onClick = { onResumeAll(); onDismiss() },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("Resume backup")
                        }
                    }
                    CloudBannerState.NEEDS_ATTENTION -> {
                        Button(
                            onClick = { onRetryFailed(); onDismiss() },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("Retry failed")
                        }
                    }
                    else -> {
                        Button(
                            onClick = { onBackUpAll(); onDismiss() },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Icon(GalleryIcons.CloudUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Back up now")
                        }
                    }
                }
                OutlinedButton(
                    onClick = { onDismiss(); onOpenQueue() },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Upload queue")
                }
            }

            OutlinedButton(
                onClick = { onDismiss(); onOpenSettings() },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Text("Backup settings & policies")
            }

            Spacer(Modifier.height(8.dp))
        }
    }
}
