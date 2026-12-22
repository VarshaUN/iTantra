package com.itantra.offlinesttbenchmark

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.itantra.offlinesttbenchmark.model.ModelFamily
import com.itantra.offlinesttbenchmark.model.SttLanguage
import com.itantra.offlinesttbenchmark.ui.BenchmarkUiState
import com.itantra.offlinesttbenchmark.ui.BenchmarkViewModel
import java.util.Locale

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    BenchmarkScreen()
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BenchmarkScreen(vm: BenchmarkViewModel = viewModel()) {
    val state by vm.uiState.collectAsState()
    val context = LocalContext.current

    val audioPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            vm.loadAudioUri(uri)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Offline STT Benchmark (sherpa-onnx)") },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .padding(innerPadding)
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OfflineStatusBanner(
                isOffline = state.isOffline,
                statusLog = state.statusLog,
                onRefresh = vm::refreshEnvironment,
            )

            state.errorMessage?.let { err ->
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            text = "Error / Diagnostic",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            fontWeight = FontWeight.Bold,
                        )
                        Spacer(Modifier.height(4.dp))
                        SelectionContainer {
                            Text(
                                text = err,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                        }
                    }
                }
            }

            ConfigCard(
                state = state,
                onSelectLanguage = vm::selectLanguage,
                onSelectFamily = vm::selectModelFamily,
                onSelectThreads = vm::selectThreads,
            )

            ModelCard(
                state = state,
                onDownload = vm::downloadSelectedModel,
                onLoad = vm::loadSelectedModel,
            )

            AudioCard(
                state = state,
                onPickAudio = {
                    audioPicker.launch(arrayOf("audio/*", "*/*"))
                },
                onPickSample = vm::loadSampleFile,
                onRunTranscription = vm::runTranscription,
            )

            state.latestResult?.let { result ->
                ResultsCard(
                    result = result,
                    referenceTranscript = state.referenceTranscript,
                    onReferenceChange = vm::updateReferenceTranscript,
                    onCopyReport = {
                        copyText(context, "STT Benchmark Report", result.toMarkdownReport())
                    },
                    onCopyTranscript = {
                        copyText(context, "Recognized Text", result.recognizedText)
                    },
                )
            }
        }
    }
}

@Composable
private fun OfflineStatusBanner(
    isOffline: Boolean,
    statusLog: String,
    onRefresh: () -> Unit,
) {
    val bg = if (isOffline) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.secondaryContainer
    }
    Card(
        colors = CardDefaults.cardColors(containerColor = bg),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = if (isOffline) {
                        "OFFLINE MODE: No Active Network"
                    } else {
                        "ONLINE: Enable Airplane Mode to Verify Offline STT"
                    },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
                OutlinedButton(onClick = onRefresh) {
                    Text("Refresh")
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(text = statusLog, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun ConfigCard(
    state: BenchmarkUiState,
    onSelectLanguage: (SttLanguage) -> Unit,
    onSelectFamily: (ModelFamily) -> Unit,
    onSelectThreads: (Int) -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("1. Language & Model Selection", fontWeight = FontWeight.Bold)

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SttLanguage.entries.forEach { lang ->
                    FilterChip(
                        selected = state.selectedLanguage == lang,
                        onClick = { onSelectLanguage(lang) },
                        label = { Text("${lang.displayName} (${lang.code})") },
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                ModelFamily.entries.forEach { family ->
                    FilterChip(
                        selected = state.selectedFamily == family,
                        onClick = { onSelectFamily(family) },
                        label = { Text(family.displayName) },
                    )
                }
            }
            Text(
                text = state.selectedFamily.description,
                style = MaterialTheme.typography.bodySmall,
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Threads:", modifier = Modifier.padding(top = 12.dp))
                listOf(2, 4, 6).forEach { t ->
                    FilterChip(
                        selected = state.numThreads == t,
                        onClick = { onSelectThreads(t) },
                        label = { Text("$t") },
                    )
                }
            }
        }
    }
}

@Composable
private fun ModelCard(
    state: BenchmarkUiState,
    onDownload: () -> Unit,
    onLoad: () -> Unit,
) {
    val install = state.installStatus
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("2. Model Files & Initialization", fontWeight = FontWeight.Bold)

            if (install != null) {
                Text(
                    text = "Dir: ${install.modelDir.absolutePath}",
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                )
                if (install.isInstalled) {
                    val mb = install.totalSizeBytes / (1024.0 * 1024.0)
                    Text(
                        text = String.format(
                            Locale.US,
                            "Status: Installed on device (%.2f MB / %d bytes)",
                            mb,
                            install.totalSizeBytes,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                } else {
                    Text(
                        text = "Missing: ${install.missingFiles.joinToString()}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }

            state.downloadProgress?.let { prog ->
                Text(
                    text = "Downloading ${prog.currentFile} (${prog.fileIndex}/${prog.totalFiles}): " +
                        "${prog.bytesDownloaded / (1024 * 1024)} MB",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (prog.totalBytes > 0L) {
                    LinearProgressIndicator(
                        progress = { prog.fraction },
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onDownload,
                    enabled = !state.isDownloading && !state.isLoadingModel && !state.isTranscribing,
                ) {
                    Text(if (install?.isInstalled == true) "Verify/Re-check" else "Download Model")
                }
                Button(
                    onClick = onLoad,
                    enabled = (install?.isInstalled == true) && !state.isLoadingModel && !state.isTranscribing,
                ) {
                    Text(if (state.isLoadingModel) "Loading..." else "Load Model")
                }
            }

            state.loadedModelInfo?.let { info ->
                Text(
                    text = String.format(
                        Locale.US,
                        "Loaded %s (%s) in %d ms | Peak RSS during load: %.1f MB",
                        info.spec.family.displayName,
                        info.spec.language.code,
                        info.loadTimeMs,
                        info.loadMemoryReport.peakRssMb,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun AudioCard(
    state: BenchmarkUiState,
    onPickAudio: () -> Unit,
    onPickSample: (java.io.File) -> Unit,
    onRunTranscription: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("3. Audio Selection & 16 kHz Mono Conversion", fontWeight = FontWeight.Bold)

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onPickAudio,
                    enabled = !state.isDecodingAudio && !state.isTranscribing,
                ) {
                    Text("Pick Audio File")
                }
                Button(
                    onClick = onRunTranscription,
                    enabled = state.loadedAudio != null && !state.isTranscribing && !state.isLoadingModel,
                ) {
                    Text(if (state.isTranscribing) "Transcribing..." else "Transcribe Offline")
                }
            }

            if (state.sampleFiles.isNotEmpty()) {
                Text("Local samples/ files:", style = MaterialTheme.typography.labelMedium)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    state.sampleFiles.forEach { file ->
                        OutlinedButton(onClick = { onPickSample(file) }) {
                            Text(file.name)
                        }
                    }
                }
            }

            state.loadedAudio?.let { audio ->
                val c = audio.converted
                Text(
                    text = String.format(
                        Locale.US,
                        "File: %s\nSource: %s | %d Hz | %d ch | Converted to 16 kHz mono: %s (%d ms)\nDuration: %.3f s (%d samples)",
                        audio.displayName,
                        c.originalFormat,
                        c.originalSampleRate,
                        c.originalChannels,
                        if (c.wasConverted) "YES" else "Already 16 kHz mono",
                        audio.preprocessingTimeMs,
                        c.durationSeconds,
                        c.samples16kMono.size,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun ResultsCard(
    result: com.itantra.offlinesttbenchmark.metrics.BenchmarkResult,
    referenceTranscript: String,
    onReferenceChange: (String) -> Unit,
    onCopyReport: () -> Unit,
    onCopyTranscript: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("4. Transcription Output & Benchmark Metrics", fontWeight = FontWeight.Bold)

            SelectionContainer {
                Text(
                    text = result.recognizedText.ifBlank { "(empty output)" },
                    style = MaterialTheme.typography.bodyLarge,
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onCopyTranscript) {
                    Text("Copy Text")
                }
                OutlinedButton(onClick = onCopyReport) {
                    Text("Copy Markdown Report")
                }
            }

            OutlinedTextField(
                value = referenceTranscript,
                onValueChange = onReferenceChange,
                label = { Text("Reference Transcript (optional for in-app WER)") },
                modifier = Modifier.fillMaxWidth(),
                minLines = 2,
            )

            result.werResult?.let { wer ->
                Text(
                    text = String.format(
                        Locale.US,
                        "WER: %.2f%% | CER: %.2f%% (S=%d, I=%d, D=%d, RefWords=%d)",
                        wer.werPercent,
                        wer.cerPercent,
                        wer.substitutions,
                        wer.insertions,
                        wer.deletions,
                        wer.referenceWordCount,
                    ),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
            }

            Text(
                text = String.format(
                    Locale.US,
                    "Device: %s (%s)\nModel Size: %.2f MB (%d bytes)\nModel Load Time: %d ms\nAudio Duration: %.3f s\nTranscription Time: %d ms\nRTF: %.4f\nPeak RAM (RSS / VmHWM / PSS / Native): %.1f / %.1f / %.1f / %.1f MB\nOffline Verified: %s",
                    result.deviceModel,
                    result.androidVersion,
                    result.modelSizeMb,
                    result.modelFileSizeBytes,
                    result.modelLoadTimeMs,
                    result.audioDurationSec,
                    result.transcriptionTimeMs,
                    result.realTimeFactor,
                    result.peakRssMb,
                    result.vmHwmMb,
                    result.peakPssMb,
                    result.peakNativeHeapMb,
                    if (result.isOfflineAtInference) "YES (No active network)" else "NO (Network active)",
                ),
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
            )
        }
    }
}

private fun copyText(context: Context, label: String, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
    Toast.makeText(context, "$label copied", Toast.LENGTH_SHORT).show()
}
