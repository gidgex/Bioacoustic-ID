package com.bioarchive.birdid

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.bioarchive.birdid.audio.AudioRecorder
import com.bioarchive.birdid.data.Detection
import com.bioarchive.birdid.data.Species
import com.bioarchive.birdid.data.SpeciesRepository
import com.bioarchive.birdid.data.SpeciesSummary
import com.bioarchive.birdid.ml.BirdNetClassifier
import com.bioarchive.birdid.ml.FingerprintMatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class ListenViewModel(app: Application) : AndroidViewModel(app) {

    private val recorder = AudioRecorder(app)

    private var repo: SpeciesRepository? = null
    private var classifier: BirdNetClassifier? = null
    private var matcher: FingerprintMatcher? = null
    private var allowedSpecies: Set<String> = emptySet()

    private val _state = MutableStateFlow(UiState(loading = true))
    val state: StateFlow<UiState> = _state.asStateFlow()

    var species: Map<String, Species> = emptyMap()
        private set
    var summaries: Map<String, SpeciesSummary> = emptyMap()
        private set

    private var listenJob: Job? = null

    init {
        // Surface a crash from the previous run, if the uncaught-exception
        // handler in MainActivity wrote one. This is the only way the user
        // sees crashes that happened before our try/catches kicked in.
        val crashFile = File(app.filesDir, "last_crash.txt")
        val priorCrash = runCatching {
            if (crashFile.exists()) {
                val text = crashFile.readText()
                crashFile.delete()
                text.lineSequence().take(8).joinToString("\n").trim()
            } else null
        }.getOrNull()

        viewModelScope.launch(Dispatchers.IO) {
            try {
                val r = SpeciesRepository.load(app)
                val labels = BirdNetClassifier.loadLabels(app)
                val labelTable = BirdNetClassifier.buildLabelIndex(labels)
                val c = BirdNetClassifier(app, labelTable)
                val m = FingerprintMatcher(r.fingerprints)
                val allowed = r.fingerprints.map { it.commonName }.toSet()

                repo = r
                classifier = c
                matcher = m
                allowedSpecies = allowed
                species = r.species
                summaries = r.summaries
                _state.value = _state.value.copy(
                    loading = false,
                    errorMessage = priorCrash?.let { "Previous crash:\n$it" },
                )
            } catch (t: Throwable) {
                Log.e(TAG, "init failed", t)
                _state.value = _state.value.copy(
                    loading = false,
                    errorMessage = formatError("Startup failed", t),
                )
            }
        }
    }

    fun hasMicPermission() = recorder.hasPermission()

    fun startListening(dispatcher: CoroutineDispatcher = Dispatchers.Default) {
        if (listenJob?.isActive == true) return
        if (!hasMicPermission()) return
        val c = classifier
        val m = matcher
        val r = repo
        if (c == null || m == null || r == null) {
            _state.value = _state.value.copy(
                errorMessage = "Models not ready yet — please wait or restart.",
            )
            return
        }
        _state.value = _state.value.copy(listening = true, errorMessage = null)
        listenJob = viewModelScope.launch(dispatcher) {
            try {
                recorder.windows()
                    .flowOn(Dispatchers.IO)
                    .catch { t ->
                        Log.e(TAG, "audio flow error", t)
                        _state.value = _state.value.copy(
                            listening = false,
                            errorMessage = formatError("Mic error", t),
                        )
                    }
                    .collect { window ->
                        val result = withContext(dispatcher) { c.classify(window) }
                        // Use the model's full 6522-class output, not just the
                        // 26 species we have fingerprints for. The fingerprint
                        // matcher is informational — many top-1 picks won't
                        // have a reference, and that's fine.
                        val top = c.topAll(result.scores, k = 1)
                            .firstOrNull() ?: return@collect
                        val (sciName, commonName, conf) = top
                        if (conf < CONF_THRESHOLD) return@collect

                        val refMatch = m.match(result.embedding, topK = 1).firstOrNull()

                        val det = Detection(
                            timestampMs = System.currentTimeMillis(),
                            commonName = commonName,
                            // Prefer curated metadata's scientific name if we have
                            // it (consistent capitalization/formatting); otherwise
                            // use the BirdNET label's scientific name.
                            scientificName = r.get(commonName)?.scientificName?.takeIf { it.isNotBlank() }
                                ?: sciName,
                            birdnetConfidence = conf,
                            referenceSimilarity = refMatch?.similarity ?: 0f,
                        )
                        val merged = (listOf(det) + _state.value.detections).take(MAX_HISTORY)
                        _state.value = _state.value.copy(detections = merged, current = det)
                    }
            } catch (t: CancellationException) {
                // Normal stop — re-thrown so the parent scope sees cancellation.
                throw t
            } catch (t: Throwable) {
                Log.e(TAG, "listening loop crashed", t)
                _state.value = _state.value.copy(
                    listening = false,
                    errorMessage = formatError("Listening crashed", t),
                )
            }
        }
    }

    fun stopListening() {
        listenJob?.cancel()
        listenJob = null
        _state.value = _state.value.copy(listening = false, current = null)
    }

    fun dismissError() {
        _state.value = _state.value.copy(errorMessage = null)
    }

    override fun onCleared() {
        stopListening()
        classifier?.close()
        super.onCleared()
    }

    data class UiState(
        val listening: Boolean = false,
        val loading: Boolean = false,
        val current: Detection? = null,
        val detections: List<Detection> = emptyList(),
        val errorMessage: String? = null,
    )

    companion object {
        private const val TAG = "ListenViewModel"
        // BirdNET sigmoid score above which we surface a detection. 0.05 is
        // very permissive — catches faint/distant calls but lets through a
        // fair amount of noise. Bump up if the history fills with garbage.
        const val CONF_THRESHOLD = 0.05f
        const val MAX_HISTORY = 30

        private fun formatError(prefix: String, t: Throwable): String {
            val cls = t.javaClass.simpleName
            val msg = t.message ?: "(no message)"
            val cause = t.cause?.let { " · cause: ${it.javaClass.simpleName}: ${it.message}" } ?: ""
            return "$prefix · $cls: $msg$cause"
        }
    }
}
