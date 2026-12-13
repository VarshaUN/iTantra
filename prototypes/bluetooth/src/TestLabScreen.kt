package com.itantra.transceiver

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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.util.Locale

@Composable
fun TestLabScreen(
    transportMode: TransportMode,
    isConnected: Boolean,
    connectionStatus: String,
    snapshot: TestLabSnapshot,
    exportFeedback: String?,
    onStartTest: (TestLabConfig) -> Unit,
    onStopTest: () -> Unit,
    onResetResults: () -> Unit,
    onExportCsv: () -> Unit,
    modifier: Modifier = Modifier
) {
    var countInput by rememberSaveable { mutableStateOf("100") }
    var sizeInput by rememberSaveable { mutableStateOf("100") }
    var distanceInput by rememberSaveable { mutableStateOf("1.0") }
    var delayInput by rememberSaveable { mutableStateOf("50") }
    var timeoutInput by rememberSaveable { mutableStateOf("3000") }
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
            text = "Transport: ${transportMode.displayName}",
            style = MaterialTheme.typography.bodyMedium
        )
        Text(
            text = "Connection: $connectionStatus",
            style = MaterialTheme.typography.bodyMedium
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

        Spacer(modifier = Modifier.height(12.dp))

        Text(
            text = "Test Configuration",
            style = MaterialTheme.typography.titleMedium
        )
        Spacer(modifier = Modifier.height(6.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = countInput,
                onValueChange = { countInput = it.filter(Char::isDigit) },
                label = { Text("Messages") },
                enabled = !snapshot.isRunning,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = sizeInput,
                onValueChange = { sizeInput = it.filter(Char::isDigit) },
                label = { Text("Size (bytes)") },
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
                value = distanceInput,
                onValueChange = { distanceInput = it },
                label = { Text("Distance (m)") },
                enabled = !snapshot.isRunning,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = delayInput,
                onValueChange = { delayInput = it.filter(Char::isDigit) },
                label = { Text("Delay (ms)") },
                enabled = !snapshot.isRunning,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f)
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        OutlinedTextField(
            value = timeoutInput,
            onValueChange = { timeoutInput = it.filter(Char::isDigit) },
            label = { Text("ACK Timeout (ms)") },
            enabled = !snapshot.isRunning,
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth()
        )

        if (validationError != null) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = validationError!!,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = {
                    val count = countInput.toIntOrNull()
                    val size = sizeInput.toIntOrNull()
                    val delay = delayInput.toLongOrNull()
                    val timeout = timeoutInput.toLongOrNull()
                    val distance = distanceInput.trim()

                    when {
                        count == null || count <= 0 -> {
                            validationError = "Enter a valid number of messages (> 0)"
                        }
                        size == null || size <= 0 -> {
                            validationError = "Enter a valid message size in bytes (> 0)"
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
                                    messageSizeBytes = size,
                                    distanceMetres = distance,
                                    delayMs = delay,
                                    ackTimeoutMs = timeout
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

        Spacer(modifier = Modifier.height(14.dp))

        TestResultsDashboard(snapshot = snapshot)

        if (snapshot.records.isNotEmpty()) {
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = "Packet Log (${snapshot.records.size})",
                style = MaterialTheme.typography.titleMedium
            )
            Spacer(modifier = Modifier.height(4.dp))
            val previewRecords = snapshot.records.asReversed().take(50)
            for (record in previewRecords) {
                val rttLabel = record.rttMs?.let { formatMillis(it) } ?: "-"
                Text(
                    text = "#${record.sequenceNumber} | ${record.sendStatus.name} | " +
                        "${record.ackStatus.name} | RTT: $rttLabel",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(vertical = 2.dp)
                )
            }
        }
    }
}

@Composable
private fun TestResultsDashboard(snapshot: TestLabSnapshot) {
    val stats = snapshot.stats
    val sizeDisplay = if (snapshot.records.isEmpty()) {
        "${snapshot.configuredSizeBytes} B"
    } else if (snapshot.actualSizeBytes != snapshot.configuredSizeBytes) {
        "${snapshot.actualSizeBytes} B (min protocol size; requested ${snapshot.configuredSizeBytes} B)"
    } else {
        "${snapshot.actualSizeBytes} B"
    }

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
            MetricRow("Total messages sent", stats.totalSent.toString())
            MetricRow("Successful ACKs", stats.successfulAcks.toString())
            MetricRow("Failed / timed-out", stats.failedOrTimedOut.toString())
            MetricRow(
                "Delivery success",
                String.format(Locale.US, "%.2f%%", stats.deliverySuccessPercent)
            )
            MetricRow("Message size", sizeDisplay)
            MetricRow(
                "Test distance (manual)",
                if (snapshot.distanceMetres.isBlank()) "N/A" else "${snapshot.distanceMetres} m"
            )

            Spacer(modifier = Modifier.height(6.dp))
            HorizontalDivider()
            Spacer(modifier = Modifier.height(6.dp))

            MetricRow("Average RTT", stats.averageRttMs?.let(::formatMillis) ?: "N/A")
            MetricRow("Median RTT", stats.medianRttMs?.let(::formatMillis) ?: "N/A")
            MetricRow("Minimum RTT", stats.minRttMs?.let(::formatMillis) ?: "N/A")
            MetricRow("Maximum RTT", stats.maxRttMs?.let(::formatMillis) ?: "N/A")
            MetricRow(
                "Estimated One-Way Latency (RTT / 2)",
                stats.estimatedOneWayLatencyMs?.let(::formatMillis) ?: "N/A"
            )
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
