package com.itantra.transceiver

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.util.Locale

private val PAYLOAD_SIZE_OPTIONS = listOf(
    100 to "100 B",
    500 to "500 B",
    1024 to "1 KB",
    2048 to "2 KB"
)

private val DISTANCE_PRESETS = listOf("1", "3", "5", "7", "10")
private val CHUNK_PRESETS = listOf(20, 64, 128, 256)

@Composable
fun TestLabScreen(
    transportMode: TransportMode,
    isConnected: Boolean,
    connectionStatus: String,
    negotiatedMtu: Int?,
    rssiDbm: Int?,
    currentBattery: BatterySnapshot,
    snapshot: TestLabSnapshot,
    exportFeedback: String?,
    onSelectTransport: (TransportMode) -> Unit,
    onRefreshBattery: () -> Unit,
    onUpdateMaxVerifiedDistance: (String) -> Unit,
    onStartTest: (TestLabConfig) -> Unit,
    onStopTest: () -> Unit,
    onResetResults: () -> Unit,
    onExportCsv: () -> Unit,
    modifier: Modifier = Modifier
) {
    var selectedPayloadBytes by rememberSaveable { mutableIntStateOf(100) }
    var countInput by rememberSaveable { mutableStateOf("100") }
    var chunkSizeInput by rememberSaveable { mutableStateOf("128") }
    var distanceInput by rememberSaveable { mutableStateOf("1.0") }
    var maxVerifiedDistanceInput by rememberSaveable { mutableStateOf("") }
    var delayInput by rememberSaveable { mutableStateOf("50") }
    var timeoutInput by rememberSaveable { mutableStateOf("3000") }
    var retriesInput by rememberSaveable { mutableStateOf("1") }
    var validationError by rememberSaveable { mutableStateOf<String?>(null) }

    val scrollState = rememberScrollState()

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .padding(16.dp)
    ) {
        Text(
            text = "Bluetooth Test Lab",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = "Connection: $connectionStatus",
            style = MaterialTheme.typography.bodyMedium
        )
        Text(
            text = "BLE MTU: ${negotiatedMtu?.let { "$it B (ATT payload ${BleFramer.maxPayloadBytesForMtu(it)} B)" } ?: "N/A"} | RSSI: ${rssiDbm?.let { "$it dBm" } ?: "N/A"}",
            style = MaterialTheme.typography.bodySmall
        )
        Text(
            text = "Test status: ${snapshot.statusMessage}",
            style = MaterialTheme.typography.bodyMedium
        )
        if (!exportFeedback.isNullOrBlank()) {
            Text(
                text = exportFeedback,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        Text(
            text = "Transport",
            style = MaterialTheme.typography.titleSmall
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilterChip(
                selected = transportMode == TransportMode.RFCOMM,
                onClick = { onSelectTransport(TransportMode.RFCOMM) },
                enabled = !snapshot.isRunning,
                label = { Text("RFCOMM") }
            )
            FilterChip(
                selected = transportMode == TransportMode.BLE,
                onClick = { onSelectTransport(TransportMode.BLE) },
                enabled = !snapshot.isRunning,
                label = { Text("BLE") }
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = "Message Payload Size",
            style = MaterialTheme.typography.titleSmall
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            for ((sizeBytes, label) in PAYLOAD_SIZE_OPTIONS) {
                FilterChip(
                    selected = selectedPayloadBytes == sizeBytes,
                    onClick = { selectedPayloadBytes = sizeBytes },
                    enabled = !snapshot.isRunning,
                    label = { Text(label) }
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = "Chunk Payload Size (bytes)",
            style = MaterialTheme.typography.titleSmall
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            for (preset in CHUNK_PRESETS) {
                FilterChip(
                    selected = chunkSizeInput.toIntOrNull() == preset,
                    onClick = { chunkSizeInput = preset.toString() },
                    enabled = !snapshot.isRunning,
                    label = { Text("$preset B") }
                )
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = countInput,
                onValueChange = { countInput = it.filter(Char::isDigit) },
                label = { Text("Message count") },
                enabled = !snapshot.isRunning,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = chunkSizeInput,
                onValueChange = { chunkSizeInput = it.filter(Char::isDigit) },
                label = { Text("Chunk payload (B)") },
                enabled = !snapshot.isRunning,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f)
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = delayInput,
                onValueChange = { delayInput = it.filter(Char::isDigit) },
                label = { Text("Delay (ms)") },
                enabled = !snapshot.isRunning,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = timeoutInput,
                onValueChange = { timeoutInput = it.filter(Char::isDigit) },
                label = { Text("ACK Timeout (ms)") },
                enabled = !snapshot.isRunning,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = retriesInput,
                onValueChange = { retriesInput = it.filter(Char::isDigit) },
                label = { Text("Retries") },
                enabled = !snapshot.isRunning,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(0.75f)
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = "Range Testing Distance (manual entry)",
            style = MaterialTheme.typography.titleSmall
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            for (preset in DISTANCE_PRESETS) {
                FilterChip(
                    selected = distanceInput.trim() == preset,
                    onClick = { distanceInput = preset },
                    enabled = !snapshot.isRunning,
                    label = { Text("$preset m") }
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = distanceInput,
                onValueChange = { distanceInput = it },
                label = { Text("Distance (m)") },
                enabled = !snapshot.isRunning,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = maxVerifiedDistanceInput,
                onValueChange = {
                    maxVerifiedDistanceInput = it
                    onUpdateMaxVerifiedDistance(it.trim())
                },
                label = { Text("Max verified (m)") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.weight(1f)
            )
        }

        if (validationError != null) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = validationError!!,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = {
                    val count = countInput.toIntOrNull()
                    val chunkSize = chunkSizeInput.toIntOrNull()
                    val delay = delayInput.toLongOrNull()
                    val timeout = timeoutInput.toLongOrNull()
                    val retries = retriesInput.toIntOrNull() ?: 0
                    val distance = distanceInput.trim()

                    when {
                        count == null || count <= 0 -> {
                            validationError = "Enter a valid message count (> 0)"
                        }
                        chunkSize == null || chunkSize <= 0 -> {
                            validationError = "Enter a valid chunk payload size (> 0)"
                        }
                        delay == null || delay < 0L -> {
                            validationError = "Enter a valid delay in ms (>= 0)"
                        }
                        timeout == null || timeout < 200L -> {
                            validationError = "Enter an ACK timeout >= 200 ms"
                        }
                        distance.isEmpty() -> {
                            validationError = "Enter the physical test distance in metres"
                        }
                        else -> {
                            validationError = null
                            onStartTest(
                                TestLabConfig(
                                    messageCount = count,
                                    messageSizeBytes = selectedPayloadBytes,
                                    chunkPayloadSizeBytes = chunkSize,
                                    distanceMetres = distance,
                                    maxVerifiedDistanceMetres = maxVerifiedDistanceInput.trim(),
                                    delayMs = delay,
                                    ackTimeoutMs = timeout,
                                    maxRetries = retries.coerceIn(0, 5)
                                )
                            )
                        }
                    }
                },
                enabled = isConnected && !snapshot.isRunning,
                modifier = Modifier.weight(1f)
            ) {
                Text("START TEST")
            }

            OutlinedButton(
                onClick = onStopTest,
                enabled = snapshot.isRunning,
                modifier = Modifier.weight(1f)
            ) {
                Text("STOP TEST")
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = onResetResults,
                enabled = !snapshot.isRunning && snapshot.records.isNotEmpty(),
                modifier = Modifier.weight(1f)
            ) {
                Text("RESET RESULTS")
            }

            Button(
                onClick = onExportCsv,
                enabled = !snapshot.isRunning && snapshot.records.isNotEmpty(),
                modifier = Modifier.weight(1f)
            ) {
                Text("EXPORT CSV")
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        BatteryStatusCard(
            currentBattery = currentBattery,
            before = snapshot.batteryBefore,
            after = snapshot.batteryAfter,
            durationMs = snapshot.totalDurationMs,
            onRefreshBattery = onRefreshBattery
        )

        Spacer(modifier = Modifier.height(12.dp))

        TestResultsDashboard(snapshot = snapshot)

        if (snapshot.records.isNotEmpty()) {
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = "Message Log (${snapshot.records.size})",
                style = MaterialTheme.typography.titleMedium
            )
            Spacer(modifier = Modifier.height(4.dp))
            val previewRecords = snapshot.records.asReversed().take(50)
            for (record in previewRecords) {
                val rttLabel = record.rttMs?.let { formatMillis(it) } ?: "-"
                val crcLabel = when (record.checksumValid) {
                    true -> "CRC OK"
                    false -> "CRC FAIL"
                    null -> "-"
                }
                Text(
                    text = "#${record.sequenceNumber} (${record.totalChunks} ch, att ${record.attempts}) | " +
                        "${record.ackStatus.name} | $crcLabel | RTT: $rttLabel",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(vertical = 2.dp)
                )
            }
        }
    }
}

@Composable
private fun BatteryStatusCard(
    currentBattery: BatterySnapshot,
    before: BatterySnapshot?,
    after: BatterySnapshot?,
    durationMs: Long,
    onRefreshBattery: () -> Unit
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "Battery Measurement Status",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                OutlinedButton(onClick = onRefreshBattery) {
                    Text("Refresh")
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
            MetricRow(
                "Current battery level",
                currentBattery.levelPercent?.let { "$it%" } ?: "Unavailable"
            )
            MetricRow(
                "Current charge counter",
                currentBattery.chargeCounterUah?.let { "$it uAh" } ?: "Unavailable"
            )
            MetricRow(
                "Current draw",
                currentBattery.currentNowUa?.let { "$it uA" } ?: "Unavailable"
            )
            MetricRow(
                "Voltage / Temp",
                "${currentBattery.voltageMv?.let { "${it} mV" } ?: "Unavailable"} / " +
                    "${currentBattery.temperatureC?.let { String.format(Locale.US, "%.1f C", it) } ?: "Unavailable"}"
            )
            if (before != null) {
                Spacer(modifier = Modifier.height(4.dp))
                HorizontalDivider()
                Spacer(modifier = Modifier.height(4.dp))
                MetricRow(
                    "Level (before -> after)",
                    "${before.levelPercent?.let { "$it%" } ?: "N/A"} -> " +
                        (after?.levelPercent?.let { "$it%" } ?: "Running...")
                )
                MetricRow(
                    "Charge (before -> after)",
                    "${before.chargeCounterUah?.let { "$it uAh" } ?: "Unavailable"} -> " +
                        (after?.chargeCounterUah?.let { "$it uAh" } ?: if (after == null) "Running..." else "Unavailable")
                )
                MetricRow(
                    "Current (before -> after)",
                    "${before.currentNowUa?.let { "$it uA" } ?: "Unavailable"} -> " +
                        (after?.currentNowUa?.let { "$it uA" } ?: if (after == null) "Running..." else "Unavailable")
                )
                MetricRow("Measurement duration", "$durationMs ms")
            }
        }
    }
}

@Composable
private fun TestResultsDashboard(snapshot: TestLabSnapshot) {
    val stats = snapshot.stats

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                text = "Test Results Dashboard",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            if (snapshot.sessionId.isNotBlank()) {
                Text(
                    text = "Session: ${snapshot.sessionId} [${snapshot.transportMode.displayName}] (${snapshot.localDeviceName} -> ${snapshot.remoteDeviceName})",
                    style = MaterialTheme.typography.bodySmall
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            HorizontalDivider()
            Spacer(modifier = Modifier.height(8.dp))

            MetricRow("Transport mode", snapshot.transportMode.displayName)
            MetricRow("Payload / Chunk size", "${snapshot.configuredSizeBytes} B / ${snapshot.chunkPayloadSizeBytes} B")
            MetricRow("Negotiated BLE MTU", snapshot.negotiatedMtu?.let { "$it B" } ?: "N/A")
            MetricRow("Test duration", "${snapshot.totalDurationMs} ms")

            Spacer(modifier = Modifier.height(6.dp))
            HorizontalDivider()
            Spacer(modifier = Modifier.height(6.dp))

            MetricRow("Messages sent", stats.totalSent.toString())
            MetricRow("Messages fully received", stats.fullyReceived.toString())
            MetricRow("Successfully reconstructed", stats.successfullyReconstructed.toString())
            MetricRow("Checksum mismatches", stats.checksumMismatchCount.toString())
            MetricRow(
                "Delivery percentage",
                String.format(Locale.US, "%.2f%%", stats.deliverySuccessPercent)
            )
            MetricRow("Missing chunks", stats.missingChunks.toString())
            MetricRow("Duplicate chunks", stats.duplicateChunks.toString())
            MetricRow("Out-of-order chunks", stats.outOfOrderChunks.toString())
            MetricRow("Retransmissions", stats.retransmissions.toString())
            MetricRow("Timeouts", stats.timeoutCount.toString())

            Spacer(modifier = Modifier.height(6.dp))
            HorizontalDivider()
            Spacer(modifier = Modifier.height(6.dp))

            MetricRow("Average RTT", stats.averageRttMs?.let(::formatMillis) ?: "N/A")
            MetricRow("Median RTT", stats.medianRttMs?.let(::formatMillis) ?: "N/A")
            MetricRow("Minimum RTT", stats.minRttMs?.let(::formatMillis) ?: "N/A")
            MetricRow("Maximum RTT", stats.maxRttMs?.let(::formatMillis) ?: "N/A")
            MetricRow("Avg TX time / message", stats.avgTxTimePerMessageMs?.let(::formatMillis) ?: "N/A")
            MetricRow("Total chunk TX time", stats.totalChunkTxMs?.let(::formatMillis) ?: "N/A")
            MetricRow("Avg reassembly duration", stats.avgReassemblyMs?.let(::formatMillis) ?: "N/A")
            MetricRow(
                "Estimated One-Way Latency (RTT / 2)",
                stats.estimatedOneWayLatencyMs?.let(::formatMillis) ?: "N/A"
            )

            Spacer(modifier = Modifier.height(6.dp))
            HorizontalDivider()
            Spacer(modifier = Modifier.height(6.dp))

            MetricRow(
                "Distance / Max verified",
                "${snapshot.distanceMetres.ifBlank { "N/A" }} m / ${snapshot.maxVerifiedDistanceMetres.ifBlank { "Not set" }}"
            )
            MetricRow(
                "Conn attempts / Success / Drops",
                "${snapshot.connectionAttempts} / ${snapshot.successfulConnections} / ${snapshot.disconnectionsDuringTest}"
            )
            MetricRow("RSSI", snapshot.rssiDbm?.let { "$it dBm" } ?: "N/A")
        }
    }
}

@Composable
private fun MetricRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(text = label, style = MaterialTheme.typography.bodyMedium)
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium
        )
    }
}

private fun formatMillis(value: Double): String {
    return String.format(Locale.US, "%.2f ms", value)
}
