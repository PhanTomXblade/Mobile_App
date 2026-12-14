package com.backup.mobile.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.window.Dialog
import androidx.compose.material3.Surface
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.backup.mobile.data.PairedPcEntity
import com.backup.mobile.ui.theme.LocalBackupColors
import java.text.DateFormat
import java.util.Date

/** Settings card: pair with a PC, see its status, check the connection, or stop trusting it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PairedPcCard(
    paired: PairedPcEntity?,
    pairing: PairingUiState,
    connection: ConnectionStatus,
    onScanQr: () -> Unit,
    onSubmitLink: (String) -> Unit,
    onCancelPairing: () -> Unit,
    onDismissError: () -> Unit,
    onCheckConnection: () -> Unit,
    onUnpair: () -> Unit,
) {
    var showLinkDialog by rememberSaveable { mutableStateOf(false) }
    var showUnpairDialog by rememberSaveable(paired?.targetId) { mutableStateOf(false) }
    val semantic = LocalBackupColors.current

    Card(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Paired PC", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)

            when (pairing) {
                PairingUiState.Connecting -> {
                    ProgressRow("Connecting to the PC…")
                    TextButton(onClick = onCancelPairing, modifier = Modifier.heightIn(min = 48.dp)) { Text("Cancel") }
                }
                is PairingUiState.WaitingForApproval -> {
                    ProgressRow("Waiting for approval on your PC")
                    Text(
                        "Open the backup app on the PC and approve “${pairing.deviceName}”. Check that the name matches this phone.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TextButton(onClick = onCancelPairing, modifier = Modifier.heightIn(min = 48.dp)) { Text("Cancel") }
                }
                else -> {
                    if (pairing is PairingUiState.Failed) {
                        Text(pairing.message, style = MaterialTheme.typography.bodyMedium, color = semantic.failed)
                        TextButton(onClick = onDismissError, modifier = Modifier.heightIn(min = 48.dp)) { Text("Dismiss") }
                    }
                    if (paired == null) {
                        Text(
                            "Not paired. On your PC, open the backup app and show the pairing QR code.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Button(onClick = onScanQr, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                            Text("Scan QR code")
                        }
                        OutlinedButton(
                            onClick = { showLinkDialog = true },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        ) { Text("Enter pairing link instead") }
                    } else {
                        PairedDetails(paired, connection)
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedButton(
                                onClick = onCheckConnection,
                                enabled = connection != ConnectionStatus.CHECKING,
                                modifier = Modifier.widthIn(min = 140.dp).heightIn(min = 48.dp),
                            ) { Text("Check connection") }
                            OutlinedButton(
                                onClick = onScanQr,
                                modifier = Modifier.widthIn(min = 120.dp).heightIn(min = 48.dp),
                            ) { Text("Add PC by QR") }
                            OutlinedButton(
                                onClick = { showLinkDialog = true },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) { Text("Add PC by link") }
                        }
                        TextButton(
                            onClick = { showUnpairDialog = true },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text("Forget this PC", color = semantic.failed) }
                    }
                }
            }
        }
    }

    if (showLinkDialog) {
        var link by rememberSaveable { mutableStateOf("") }
        PairingDialog(
            onDismissRequest = { showLinkDialog = false },
            title = "Enter pairing link",
            text = {
                OutlinedTextField(
                    value = link,
                    onValueChange = { link = it },
                    label = { Text("backuppair://…") },
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = { showLinkDialog = false; onSubmitLink(link) },
                    enabled = link.isNotBlank(),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text("Pair") }
            },
            dismissButton = {
                TextButton(onClick = { showLinkDialog = false }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Cancel") }
            },
        )
    }

    if (showUnpairDialog) {
        PairingDialog(
            onDismissRequest = { showUnpairDialog = false },
            title = "Forget this PC?",
            text = {
                Text(
                    "Backups to “${paired?.pcName}” will stop. Files already saved on the PC are not removed. " +
                        "You can also remove this phone in the PC app.",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = { showUnpairDialog = false; onUnpair() },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text("Forget PC") }
            },
            dismissButton = {
                TextButton(onClick = { showUnpairDialog = false }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Keep") }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PairingDialog(
    onDismissRequest: () -> Unit,
    title: String,
    text: @Composable () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: @Composable () -> Unit,
) {
    Dialog(onDismissRequest = onDismissRequest) {
        Surface(
            modifier = Modifier.widthIn(max = 520.dp).fillMaxWidth(),
            shape = MaterialTheme.shapes.extraLarge,
            tonalElevation = 6.dp,
        ) {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(title, style = MaterialTheme.typography.titleLarge)
                text()
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    dismissButton()
                    confirmButton()
                }
            }
        }
    }
}

@Composable
private fun ProgressRow(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.5.dp)
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun PairedDetails(pc: PairedPcEntity, connection: ConnectionStatus) {
    val semantic = LocalBackupColors.current
    val (statusText, statusColor) = when (connection) {
        ConnectionStatus.UNKNOWN -> "Not checked yet" to MaterialTheme.colorScheme.onSurfaceVariant
        ConnectionStatus.CHECKING -> "Checking…" to semantic.transferring
        ConnectionStatus.REACHABLE -> "Connected" to semantic.verified
        ConnectionStatus.UNREACHABLE -> "Can't reach the PC. Same Wi-Fi? Is the PC app running?" to semantic.waiting
        ConnectionStatus.CERT_CHANGED ->
            "Security certificate changed. Not the PC you paired with. Pair again only if you trust it." to semantic.failed
        ConnectionStatus.REVOKED_BY_PC -> "The PC removed this phone. Pair again to continue." to semantic.failed
    }
    val pairedOn = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(pc.pairedAt))
    val lastSeen = pc.lastSeenAt?.let {
        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(it))
    } ?: "never"
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(pc.pcName, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Text(statusText, style = MaterialTheme.typography.bodyMedium, color = statusColor)
        HorizontalDivider(Modifier.padding(vertical = 4.dp))
        Text("Address: ${pc.host}:${pc.port}", style = MaterialTheme.typography.bodySmall)
        Text(
            "Certificate: ${pc.certSha256.take(8)}…${pc.certSha256.takeLast(8)}",
            style = MaterialTheme.typography.bodySmall,
        )
        Text("Paired $pairedOn • Last seen $lastSeen", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
