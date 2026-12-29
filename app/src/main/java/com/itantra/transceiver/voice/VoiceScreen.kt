package com.itantra.transceiver.voice

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat

/**
 * "Voice" tab: hold the big button and speak; the other phone speaks the message aloud.
 * Connect the two phones first on the Transceiver tab (START RECEIVER on one, connect from the other).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VoiceScreen(
    controller: VoiceController,
    isConnected: Boolean,
    connectionStatus: String,
    exportFeedback: String? = null,
    onExportCsv: () -> Unit = {},
) {
    val context = LocalContext.current
    var hasMic by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        hasMic = it
    }
    var hasGps by remember { mutableStateOf(controller.hasLocationPermission()) }
    val gpsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        hasGps = controller.hasLocationPermission()
        if (hasGps) controller.setIncludeGps(true)
    }
    var typed by remember { mutableStateOf("") }

    LaunchedEffect(Unit) { controller.refreshModelStatus() }

    val recording = controller.phase == VoiceController.Phase.RECORDING
    val busy = controller.phase != VoiceController.Phase.IDLE && !recording

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("Voice Bridge", style = MaterialTheme.typography.headlineSmall)
        Text(
            (if (isConnected) "Connected: " else "Not connected: ") + connectionStatus,
            style = MaterialTheme.typography.bodyMedium
        )

        controller.activeSosAlert?.let { alert ->
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.errorContainer, RoundedCornerShape(12.dp))
                    .padding(12.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        "SOS ALERT from ${alert.sender} (${alert.timestamp})",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                    Text(
                        "${alert.text}  [${if (alert.crcOk) "CRC32 OK" else "CRC ERROR"}]",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                    OutlinedButton(onClick = { controller.dismissSosAlert() }) {
                        Text("Dismiss alert")
                    }
                }
            }
        }

        OutlinedTextField(
            value = controller.senderName,
            onValueChange = { controller.updateSenderName(it) },
            label = { Text("Your name (sent with SOS & messages)") },
            placeholder = { Text(controller.localDeviceName()) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        Text("Speak / receive language", style = MaterialTheme.typography.labelLarge)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            VoiceLanguage.entries.forEach { lang ->
                FilterChip(
                    selected = controller.language == lang,
                    onClick = { controller.selectLanguage(lang) },
                    label = { Text(lang.displayName) }
                )
            }
        }

        val sttSupported = controller.language.sttSupported
        val sttReady = controller.paths.sttReady(controller.language)

        // Push-to-talk (uses awaitEachGesture and consumes events so verticalScroll never steals the hold).
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(110.dp)
                .background(
                    when {
                        recording -> MaterialTheme.colorScheme.error
                        busy -> MaterialTheme.colorScheme.secondary
                        hasMic && (!sttSupported || !sttReady) -> MaterialTheme.colorScheme.surfaceVariant
                        else -> MaterialTheme.colorScheme.primary
                    },
                    RoundedCornerShape(20.dp)
                )
                .pointerInput(hasMic) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        if (!hasMic) {
                            micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            return@awaitEachGesture
                        }
                        if (!controller.startTalking()) {
                            return@awaitEachGesture
                        }
                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                event.changes.forEach { it.consume() }
                                if (event.changes.none { it.pressed }) break
                            }
                        } finally {
                            controller.stopAndSend()
                        }
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = when {
                    !hasMic -> "Tap to allow microphone"
                    recording -> "Listening... release to send"
                    busy -> controller.phase.label
                    !sttSupported -> "Type only (${controller.language.displayName} — pick Hindi/Kannada to speak)"
                    !sttReady -> "Model missing (${controller.language.displayName})"
                    else -> "HOLD TO TALK (${controller.language.displayName})"
                },
                color = if (hasMic && !recording && !busy && (!sttSupported || !sttReady)) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onPrimary
                },
                style = if (hasMic && !recording && !busy && !sttSupported) {
                    MaterialTheme.typography.titleMedium
                } else {
                    MaterialTheme.typography.titleLarge
                }
            )
        }

        controller.log.firstOrNull()?.let { latest ->
            Text(latest, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        if (controller.lastHeard.isNotBlank()) {
            Text("You said: ${controller.lastHeard}", style = MaterialTheme.typography.bodyLarge)
        }
        if (controller.isSynthesizing) {
            Text("Speaking incoming message...", style = MaterialTheme.typography.bodyMedium)
        }

        Button(
            onClick = { controller.sendSos() },
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
        ) {
            Text("SEND SOS (alarm on the other phone)")
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedTextField(
                value = typed,
                onValueChange = { typed = it },
                label = { Text("Or type a message") },
                modifier = Modifier.weight(1f),
                maxLines = 3
            )
            Button(
                onClick = {
                    controller.sendTyped(typed)
                    typed = ""
                },
                enabled = typed.isNotBlank()
            ) { Text("Send") }
        }

        Text("Models on this phone", style = MaterialTheme.typography.labelLarge)
        controller.modelStatus.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }

        val downloading = controller.downloadStatus
        if (downloading != null) {
            Text(downloading, style = MaterialTheme.typography.bodyMedium)
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                VoiceLanguage.entries.filter { it.sttSupported && !controller.paths.sttReady(it) }.forEach { lang ->
                    OutlinedButton(onClick = { controller.downloadSttModel(lang) }) {
                        Text("Download ${lang.displayName} STT (~190 MB)")
                    }
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { controller.stopSpeaking() }) { Text("Stop audio") }
            OutlinedButton(onClick = { controller.freeMemory() }) { Text("Free memory") }
        }

        Text("Benchmark & SOS options", style = MaterialTheme.typography.labelLarge)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            listOf(0, 10, 20, 30).forEach { pct ->
                FilterChip(
                    selected = controller.simulatedLossPct == pct,
                    onClick = { controller.updateSimulatedLossPct(pct) },
                    label = { Text(if (pct == 0) "RX Loss: 0%" else "Drop $pct%") }
                )
            }
            FilterChip(
                selected = controller.includeGpsInSos && hasGps,
                onClick = {
                    if (!hasGps) {
                        gpsLauncher.launch(
                            arrayOf(
                                Manifest.permission.ACCESS_FINE_LOCATION,
                                Manifest.permission.ACCESS_COARSE_LOCATION
                            )
                        )
                    } else {
                        controller.setIncludeGps(!controller.includeGpsInSos)
                    }
                },
                label = { Text(if (hasGps && controller.includeGpsInSos) "Offline GPS: ON" else "GPS for SOS") }
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = onExportCsv,
                enabled = controller.benchmarkCount > 0
            ) {
                Text("Export Voice CSV (${controller.benchmarkCount})")
            }
            OutlinedButton(
                onClick = { controller.clearBenchmarks() },
                enabled = controller.benchmarkCount > 0
            ) {
                Text("Clear CSV")
            }
        }
        exportFeedback?.let { Text(it, style = MaterialTheme.typography.bodySmall) }

        Text("Activity", style = MaterialTheme.typography.labelLarge)
        if (controller.log.isEmpty()) {
            Text("Nothing yet.", style = MaterialTheme.typography.bodySmall)
        }
        controller.log.take(30).forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
}
