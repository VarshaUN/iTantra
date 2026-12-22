package com.itantra.offlinesttbenchmark.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.itantra.offlinesttbenchmark.audio.AndroidAudioLoader
import com.itantra.offlinesttbenchmark.audio.LoadedAudioFile
import com.itantra.offlinesttbenchmark.data.DownloadProgress
import com.itantra.offlinesttbenchmark.data.ModelInstallStatus
import com.itantra.offlinesttbenchmark.data.ModelStorage
import com.itantra.offlinesttbenchmark.metrics.BenchmarkResult
import com.itantra.offlinesttbenchmark.model.ModelCatalog
import com.itantra.offlinesttbenchmark.model.ModelFamily
import com.itantra.offlinesttbenchmark.model.SttLanguage
import com.itantra.offlinesttbenchmark.stt.LoadedModelInfo
import com.itantra.offlinesttbenchmark.stt.SherpaSttEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.max

data class BenchmarkUiState(
    val selectedLanguage: SttLanguage = SttLanguage.HINDI,
    val selectedFamily: ModelFamily = ModelFamily.INDIC_CONFORMER_INT8,
    val numThreads: Int = 4,
    val isOffline: Boolean = false,
    val installStatus: ModelInstallStatus? = null,
    val isDownloading: Boolean = false,
    val downloadProgress: DownloadProgress? = null,
    val isLoadingModel: Boolean = false,
    val loadedModelInfo: LoadedModelInfo? = null,
    val sampleFiles: List<File> = emptyList(),
    val isDecodingAudio: Boolean = false,
    val loadedAudio: LoadedAudioFile? = null,
    val isTranscribing: Boolean = false,
    val referenceTranscript: String = "",
    val latestResult: BenchmarkResult? = null,
    val history: List<BenchmarkResult> = emptyList(),
    val errorMessage: String? = null,
    val statusLog: String = "Select a language & model to begin.",
)

class BenchmarkViewModel(application: Application) : AndroidViewModel(application) {
    private val engine = SherpaSttEngine()
    private val _uiState = MutableStateFlow(BenchmarkUiState())
    val uiState: StateFlow<BenchmarkUiState> = _uiState.asStateFlow()

    init {
        refreshEnvironment()
    }

    fun refreshEnvironment() {
        val ctx = getApplication<Application>()
        val state = _uiState.value
        val spec = ModelCatalog.getSpec(state.selectedFamily, state.selectedLanguage)
        val install = ModelStorage.checkInstallStatus(ctx, spec)
        val samples = ModelStorage.listSampleAudioFiles(ctx)
        val offline = !ModelStorage.isNetworkAvailable(ctx)

        _uiState.update {
            it.copy(
                isOffline = offline,
                installStatus = install,
                sampleFiles = samples,
            )
        }
    }

    fun selectLanguage(language: SttLanguage) {
        _uiState.update {
            it.copy(
                selectedLanguage = language,
                errorMessage = null,
                statusLog = "Selected ${language.displayName} (${language.code}).",
            )
        }
        refreshEnvironment()
    }

    fun selectModelFamily(family: ModelFamily) {
        _uiState.update {
            it.copy(
                selectedFamily = family,
                errorMessage = null,
                statusLog = "Selected ${family.displayName}.",
            )
        }
        refreshEnvironment()
    }

    fun selectThreads(threads: Int) {
        _uiState.update {
            it.copy(
                numThreads = threads,
                statusLog = "Thread count set to $threads.",
            )
        }
    }

    fun downloadSelectedModel() {
        val state = _uiState.value
        if (state.isDownloading) return

        val ctx = getApplication<Application>()
        val spec = ModelCatalog.getSpec(state.selectedFamily, state.selectedLanguage)
        _uiState.update {
            it.copy(
                isDownloading = true,
                errorMessage = null,
                downloadProgress = null,
                statusLog = "Downloading ${spec.family.displayName} (${spec.language.displayName})...",
            )
        }

        viewModelScope.launch {
            try {
                ModelStorage.downloadModel(ctx, spec) { prog ->
                    _uiState.update { it.copy(downloadProgress = prog) }
                }
                val install = ModelStorage.checkInstallStatus(ctx, spec)
                _uiState.update {
                    it.copy(
                        isDownloading = false,
                        installStatus = install,
                        statusLog = "Model downloaded to ${install.modelDir.absolutePath}",
                    )
                }
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(
                        isDownloading = false,
                        errorMessage = "Download failed: ${t.message ?: t::class.simpleName}",
                        statusLog = "Model download failed.",
                    )
                }
            }
        }
    }

    fun loadSelectedModel() {
        val state = _uiState.value
        if (state.isLoadingModel) return

        val ctx = getApplication<Application>()
        val spec = ModelCatalog.getSpec(state.selectedFamily, state.selectedLanguage)
        val install = ModelStorage.checkInstallStatus(ctx, spec)
        if (!install.isInstalled) {
            _uiState.update {
                it.copy(
                    installStatus = install,
                    errorMessage = "Missing files in ${install.modelDir.absolutePath}: ${install.missingFiles.joinToString()}",
                )
            }
            return
        }

        _uiState.update {
            it.copy(
                isLoadingModel = true,
                errorMessage = null,
                statusLog = "Loading ${spec.family.displayName} into sherpa-onnx...",
            )
        }

        viewModelScope.launch(Dispatchers.IO) {
            try {
                val info = engine.loadModel(
                    spec = spec,
                    modelDir = install.modelDir,
                    numThreads = state.numThreads,
                )
                _uiState.update {
                    it.copy(
                        isLoadingModel = false,
                        loadedModelInfo = info,
                        statusLog = "Loaded ${spec.family.displayName} (${spec.language.displayName}) in ${info.loadTimeMs} ms.",
                    )
                }
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(
                        isLoadingModel = false,
                        loadedModelInfo = null,
                        errorMessage = "Model load failed (${spec.family.displayName}): ${t.message ?: t::class.simpleName}",
                        statusLog = "Model load error — check error box or switch to fallback model.",
                    )
                }
            }
        }
    }

    fun loadAudioUri(uri: Uri) {
        val ctx = getApplication<Application>()
        _uiState.update {
            it.copy(
                isDecodingAudio = true,
                errorMessage = null,
                statusLog = "Decoding & converting audio to 16 kHz mono PCM...",
            )
        }

        viewModelScope.launch(Dispatchers.IO) {
            try {
                val loaded = AndroidAudioLoader.loadAndConvertTo16kMono(ctx, uri)
                _uiState.update {
                    it.copy(
                        isDecodingAudio = false,
                        loadedAudio = loaded,
                        statusLog = "Ready: ${loaded.displayName} (${String.format("%.2f", loaded.converted.durationSeconds)} s @ 16 kHz mono)",
                    )
                }
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(
                        isDecodingAudio = false,
                        errorMessage = "Audio decode failed: ${t.message ?: t::class.simpleName}",
                        statusLog = "Audio decode failed.",
                    )
                }
            }
        }
    }

    fun loadSampleFile(file: File) {
        loadAudioUri(Uri.fromFile(file))
    }

    fun updateReferenceTranscript(text: String) {
        _uiState.update { current ->
            val updatedResult = current.latestResult?.withReference(text)
            current.copy(
                referenceTranscript = text,
                latestResult = updatedResult,
            )
        }
    }

    fun runTranscription() {
        val state = _uiState.value
        val audio = state.loadedAudio
        if (audio == null) {
            _uiState.update { it.copy(errorMessage = "Please select an audio file first.") }
            return
        }

        val ctx = getApplication<Application>()
        val spec = ModelCatalog.getSpec(state.selectedFamily, state.selectedLanguage)
        val install = ModelStorage.checkInstallStatus(ctx, spec)
        if (!install.isInstalled) {
            _uiState.update {
                it.copy(
                    installStatus = install,
                    errorMessage = "Model not installed. Download or push files to ${install.modelDir.absolutePath}",
                )
            }
            return
        }

        _uiState.update {
            it.copy(
                isTranscribing = true,
                errorMessage = null,
                statusLog = "Running offline transcription...",
            )
        }

        viewModelScope.launch(Dispatchers.IO) {
            try {
                val offlineNow = !ModelStorage.isNetworkAvailable(ctx)
                val modelInfo = if (engine.isLoadedFor(spec, state.numThreads)) {
                    engine.loadedModelInfo!!
                } else {
                    engine.loadModel(
                        spec = spec,
                        modelDir = install.modelDir,
                        numThreads = state.numThreads,
                    )
                }

                val tx = engine.transcribe(audio.converted.samples16kMono)
                val rtf = BenchmarkResult.computeRtf(
                    transcriptionTimeMs = tx.executionTimeMs,
                    audioDurationSec = audio.converted.durationSeconds,
                )

                val peakRss = max(modelInfo.loadMemoryReport.peakRssMb, tx.memoryReport.peakRssMb)
                val peakHwm = max(modelInfo.loadMemoryReport.vmHwmMb, tx.memoryReport.vmHwmMb)
                val peakPss = max(modelInfo.loadMemoryReport.peakPssMb, tx.memoryReport.peakPssMb)
                val peakNative = max(
                    modelInfo.loadMemoryReport.peakNativeHeapMb,
                    tx.memoryReport.peakNativeHeapMb,
                )

                val result = BenchmarkResult(
                    language = state.selectedLanguage,
                    modelFamily = state.selectedFamily,
                    modelFileSizeBytes = modelInfo.totalSizeBytes,
                    modelLoadTimeMs = modelInfo.loadTimeMs,
                    audioFileName = audio.displayName,
                    originalFormat = audio.converted.originalFormat,
                    originalSampleRate = audio.converted.originalSampleRate,
                    originalChannels = audio.converted.originalChannels,
                    wasAudioConverted = audio.converted.wasConverted,
                    preprocessingTimeMs = audio.preprocessingTimeMs,
                    audioDurationSec = audio.converted.durationSeconds,
                    transcriptionTimeMs = tx.executionTimeMs,
                    realTimeFactor = rtf,
                    baselineRssMb = modelInfo.loadMemoryReport.baselineRssMb,
                    peakRssMb = peakRss,
                    vmHwmMb = peakHwm,
                    peakPssMb = peakPss,
                    peakNativeHeapMb = peakNative,
                    isOfflineAtInference = offlineNow,
                    numThreads = state.numThreads,
                    recognizedText = tx.text,
                ).withReference(state.referenceTranscript)

                _uiState.update {
                    it.copy(
                        isTranscribing = false,
                        isOffline = offlineNow,
                        loadedModelInfo = modelInfo,
                        latestResult = result,
                        history = listOf(result) + it.history,
                        statusLog = "Done in ${tx.executionTimeMs} ms (RTF=${String.format("%.3f", rtf)}).",
                    )
                }
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(
                        isTranscribing = false,
                        errorMessage = "Transcription error: ${t.message ?: t::class.simpleName}",
                        statusLog = "Transcription failed — document exact error or use fallback.",
                    )
                }
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        engine.release()
    }
}
