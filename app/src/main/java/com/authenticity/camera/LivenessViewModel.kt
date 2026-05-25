package com.authenticity.camera

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.authenticity.detection.ChallengeManager
import com.authenticity.detection.ChallengeState
import com.authenticity.detection.ImuLivenessCorrelator
import com.authenticity.model.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

class LivenessViewModel(application: Application) : AndroidViewModel(application) {

    companion object {
        private const val TAG = "LivenessViewModel"
    }

    // ── État public ───────────────────────────────────────────────────────────
    private val _uiState           = MutableStateFlow<LivenessUiState>(LivenessUiState.Idle)
    val uiState: StateFlow<LivenessUiState> = _uiState.asStateFlow()

    private val _currentStep       = MutableStateFlow(ChallengeStep.HOLD_STILL)
    val currentStep: StateFlow<ChallengeStep> = _currentStep.asStateFlow()

    private val _latestFrame       = MutableStateFlow<FrameAnalysis?>(null)
    val latestFrameAnalysis: StateFlow<FrameAnalysis?> = _latestFrame.asStateFlow()

    private val _documentDetected  = MutableStateFlow(false)
    val documentDetected: StateFlow<Boolean> = _documentDetected.asStateFlow()

    private val _scoreReport       = MutableStateFlow<ScoreReport?>(null)
    val scoreReport: StateFlow<ScoreReport?> = _scoreReport.asStateFlow()

    private val _progressPercent   = MutableStateFlow(0f)
    val progressPercent: StateFlow<Float> = _progressPercent.asStateFlow()

    private val _challengeState    = MutableStateFlow(ChallengeState())
    val challengeState: StateFlow<ChallengeState> = _challengeState.asStateFlow()

    // ── Composants ────────────────────────────────────────────────────────────
    val session = LivenessSession()
    val challengeManager = ChallengeManager(viewModelScope)

    private val imuCorrelator: ImuLivenessCorrelator by lazy {
        ImuLivenessCorrelator(getApplication())
    }

    private var cameraAnalyzer: CameraAnalyzer? = null
    private var isRunning = false

    fun buildCameraAnalyzer(): CameraAnalyzer {
        val analyzer = CameraAnalyzer(
            onFrameAnalyzed         = { frame -> onFrameAnalyzed(frame) },
            onDocumentDetected      = { det -> _documentDetected.value = det != null && det.confidence > 0.3f },
            onChallengeStateChanged = { state -> onChallengeStateChanged(state) },
            session                 = session,
            challengeManager        = challengeManager,
            imuCorrelator           = if (imuCorrelator.isAvailable()) imuCorrelator else null
        )
        cameraAnalyzer = analyzer
        return analyzer
    }

    // ── Cycle de vie ──────────────────────────────────────────────────────────

    fun startChallenge() {
        if (isRunning) return
        isRunning = true
        imuCorrelator.register()
        challengeManager.start()
        _currentStep.value = ChallengeStep.HOLD_STILL
        _uiState.value = LivenessUiState.InProgress(ChallengeStep.HOLD_STILL)
        _progressPercent.value = 0f
        Log.d(TAG, "Challenge v2 started")
    }

    fun reset() {
        isRunning = false
        challengeManager.reset()
        cameraAnalyzer?.reset()
        session.frames.clear()
        session.stepFrameCounts.clear()
        imuCorrelator.reset()
        _currentStep.value    = ChallengeStep.HOLD_STILL
        _uiState.value        = LivenessUiState.Idle
        _scoreReport.value    = null
        _progressPercent.value = 0f
        _documentDetected.value = false
        _challengeState.value = ChallengeState()
    }

    override fun onCleared() {
        super.onCleared()
        imuCorrelator.unregister()
        challengeManager.stop()
    }

    // ── Callbacks ─────────────────────────────────────────────────────────────

    private fun onFrameAnalyzed(frame: FrameAnalysis) {
        _latestFrame.value = frame
    }

    private fun onChallengeStateChanged(state: ChallengeState) {
        _challengeState.value = state
        _currentStep.value = state.currentStep

        // Progression globale : étape courante + step progress
        val stepOrder = listOf(
            ChallengeStep.HOLD_STILL, ChallengeStep.TILT_LEFT, ChallengeStep.TILT_RIGHT,
            ChallengeStep.MOVE_CLOSER, ChallengeStep.MOVE_AWAY
        )
        val idx = stepOrder.indexOf(state.currentStep).coerceAtLeast(0)
        val global = (idx + state.stepProgress) / stepOrder.size.toFloat()
        _progressPercent.value = global.coerceIn(0f, 1f)

        if (!state.isRunning && !state.isDone) return

        if (state.isDone) {
            _uiState.value = LivenessUiState.Analyzing
            cameraAnalyzer?.pause()
            computeFinalVerdict()
        } else {
            _uiState.value = LivenessUiState.InProgress(state.currentStep)
        }
    }

    private fun computeFinalVerdict() {
        viewModelScope.launch {
            delay(1200)
            val report = cameraAnalyzer?.computeVerdict()
                ?: ScoreReport(
                    VerificationResult.UNKNOWN, 0f, 0f, 0f, 0f, 0f, 0,
                    "Analyse impossible"
                )
            _scoreReport.value = report
            _progressPercent.value = 1f
            _uiState.value = LivenessUiState.Done(report)
            isRunning = false
            imuCorrelator.unregister()
            Log.d(TAG, "Verdict: ${report.result} conf=${report.confidenceScore}")
        }
    }

    fun onDocumentDetected(detected: Boolean) {
        _documentDetected.value = detected
    }
}

// ── États UI ──────────────────────────────────────────────────────────────────

sealed class LivenessUiState {
    object Idle : LivenessUiState()
    data class InProgress(val step: ChallengeStep) : LivenessUiState()
    object Analyzing : LivenessUiState()
    data class Done(val report: ScoreReport) : LivenessUiState()
    data class Error(val message: String) : LivenessUiState()
}
