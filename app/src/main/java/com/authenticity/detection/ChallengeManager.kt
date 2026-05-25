package com.authenticity.detection

import android.util.Log
import com.authenticity.model.ChallengeStep
import com.authenticity.model.VerificationResult
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.*

/**
 * ChallengeManager
 *
 * Orchestre les étapes du challenge de liveness.
 * Chaque étape a un timeout, des critères de validation basés sur
 * optical flow + IMU + perspective, et contribue à un score global.
 *
 * Machine d'états :
 *   IDLE → HOLD_STILL → TILT_LEFT → TILT_RIGHT → MOVE_CLOSER → MOVE_AWAY → DONE
 *
 * Validation d'une étape = critères métriques OU timeout (avec pénalité de score).
 */
class ChallengeManager(
    private val scope: CoroutineScope
) {

    companion object {
        private const val TAG = "ChallengeManager"
        private const val DEBUG_LOGS = false

        // Timeouts par étape (ms)
        private val STEP_TIMEOUTS = mapOf(
            ChallengeStep.HOLD_STILL  to 3000L,
            ChallengeStep.HOLD_STEADY  to 3000L,
            ChallengeStep.TILT_LEFT   to 4000L,
            ChallengeStep.TILT_RIGHT  to 4000L,
            ChallengeStep.MOVE_CLOSER to 3500L,
            ChallengeStep.MOVE_AWAY   to 3500L
        )

        // Frames minimum valides avant de pouvoir valider une étape
        private val MIN_VALID_FRAMES = mapOf(
            ChallengeStep.HOLD_STILL  to 8,
            ChallengeStep.HOLD_STEADY  to 8,
            ChallengeStep.TILT_LEFT   to 10,
            ChallengeStep.TILT_RIGHT  to 10,
            ChallengeStep.MOVE_CLOSER to 8,
            ChallengeStep.MOVE_AWAY   to 8
        )

        // Seuils de validation par étape
        private const val TILT_MIN_FLOW_DIVERGENCE   = 0.12f
        private const val TILT_MIN_PERSPECTIVE_CHANGE = 0.002f
        private const val MOVE_MIN_SCALE_VARIATION    = 0.04f
        private const val HOLD_MAX_FLOW_MAGNITUDE     = 1.5f   // pixels — doc quasi-immobile
    }

    // ── État public ───────────────────────────────────────────────────────────

    private val _state = MutableStateFlow(ChallengeState())
    val state: StateFlow<ChallengeState> = _state.asStateFlow()

    // ── État interne ──────────────────────────────────────────────────────────

    private var stepStartTime   = 0L
    private var stepValidFrames = 0
    private var stepScoreSum    = 0f
    private var timeoutJob: Job? = null

    // Accumulation des scores par étape
    private val stepScores = mutableMapOf<ChallengeStep, Float>()

    // Métriques accumulées pour la step courante (max N frames)
    private val stepFlowDivergences  = mutableListOf<Float>()
    private val stepPerspectiveValues = mutableListOf<Float>()
    private val stepScaleValues      = mutableListOf<Float>()
    private val stepFlowMagnitudes   = mutableListOf<Float>()

    // ─────────────────────────────────────────────────────────────────────────

    fun start() {
        reset()
        transitionTo(ChallengeStep.HOLD_STILL)
        Log.d(TAG, "Challenge started")
    }

    fun stop() {
        timeoutJob?.cancel()
        _state.value = _state.value.copy(isRunning = false)
    }

    fun reset() {
        timeoutJob?.cancel()
        stepScores.clear()
        stepStartTime = 0L
        stepValidFrames = 0
        stepScoreSum = 0f
        clearStepBuffers()
        _state.value = ChallengeState()
    }

    /**
     * Appelé à chaque frame analysée.
     * Reçoit les métriques des analyseurs et décide si on peut passer à l'étape suivante.
     */
    fun onFrameMetrics(metrics: FrameMetrics) {
        val current = _state.value
        if (DEBUG_LOGS) {
            Log.d("DEBUG_DEMO", "Challenge step=${state.value.currentStep}, detected=${metrics.documentDetected}, flow=${metrics.flowDivergence}, perspective=${metrics.perspectiveChange}, scale=${metrics.homographyScale}")
        }
        if (!current.isRunning || current.currentStep == ChallengeStep.DONE) return
        if (!metrics.documentDetected) return

        stepValidFrames++
        accumulateMetrics(metrics)

        val stepScore = scoreCurrentStep(current.currentStep, metrics)
        stepScoreSum += stepScore

        val elapsed = System.currentTimeMillis() - stepStartTime
        val timeout = STEP_TIMEOUTS[current.currentStep] ?: 4000L
        val minFrames = MIN_VALID_FRAMES[current.currentStep] ?: 8

        // Mise à jour du score courant (moyenne glissante)
        val avgScore = if (stepValidFrames > 0) stepScoreSum / stepValidFrames else 0f

        _state.value = current.copy(
            currentStepScore = avgScore,
            stepProgress = (elapsed.toFloat() / timeout).coerceIn(0f, 1f),
            validFramesInStep = stepValidFrames
        )

        // Critère de passage : assez de frames ET critère métrique OU timeout
        val criterionMet = checkStepCriterion(current.currentStep)
        val timeoutReached = elapsed >= timeout && stepValidFrames >= minFrames

        if (criterionMet || timeoutReached) {
            val finalStepScore = if (criterionMet) avgScore else 0f
            completeStep(current.currentStep, finalStepScore)
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Scoring par étape
    // ─────────────────────────────────────────────────────────────────────────

    private fun scoreCurrentStep(step: ChallengeStep, m: FrameMetrics): Float = when (step) {
        ChallengeStep.HOLD_STILL, ChallengeStep.HOLD_STEADY -> {
            // Récompense : doc immobile (faible flot), IMU stable, bon tracking
            val stabilityScore = (1f - (m.flowMagnitude / HOLD_MAX_FLOW_MAGNITUDE).coerceIn(0f, 1f))
            val imuScore       = if (m.isDeviceStill) 1f else 0.3f
            val trackScore     = (m.trackedPoints / 30f).coerceIn(0f, 1f)
            stabilityScore * 0.4f + imuScore * 0.4f + trackScore * 0.2f
        }
        ChallengeStep.TILT_LEFT, ChallengeStep.TILT_RIGHT -> {
            // Récompense : divergence reflets élevée + changement perspective + IMU stable
            val divScore   = (m.flowDivergence / 0.4f).coerceIn(0f, 1f)
            val perspScore = (m.perspectiveChange / 0.015f).coerceIn(0f, 1f)
            val imuScore   = if (m.isDeviceStill) 1f else 0.4f
            divScore * 0.45f + perspScore * 0.35f + imuScore * 0.20f
        }
        ChallengeStep.MOVE_CLOSER -> {
            // Récompense : scale augmente (doc plus grand)
            val scaleScore = ((m.homographyScale - 1f) / 0.15f).coerceIn(0f, 1f)
            val imuScore   = if (m.isDeviceStill) 1f else 0.3f
            scaleScore * 0.7f + imuScore * 0.3f
        }
        ChallengeStep.MOVE_AWAY -> {
            // Récompense : scale diminue
            val scaleScore = ((1f - m.homographyScale) / 0.15f).coerceIn(0f, 1f)
            val imuScore   = if (m.isDeviceStill) 1f else 0.3f
            scaleScore * 0.7f + imuScore * 0.3f
        }
        ChallengeStep.ANALYZING, ChallengeStep.DONE -> 1f
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Critères de complétion
    // ─────────────────────────────────────────────────────────────────────────

    private fun checkStepCriterion(step: ChallengeStep): Boolean {
        val minFrames = MIN_VALID_FRAMES[step] ?: 8
        if (stepValidFrames < minFrames) return false

        return when (step) {
            ChallengeStep.HOLD_STILL, ChallengeStep.HOLD_STEADY -> {
                val avgMag = stepFlowMagnitudes.takeLast(6).average().toFloat()
                avgMag < HOLD_MAX_FLOW_MAGNITUDE
            }
            ChallengeStep.TILT_LEFT, ChallengeStep.TILT_RIGHT -> {
                val avgDiv   = stepFlowDivergences.takeLast(6).average().toFloat()
                val avgPersp = stepPerspectiveValues.takeLast(6).average().toFloat()
                avgDiv > TILT_MIN_FLOW_DIVERGENCE || avgPersp > TILT_MIN_PERSPECTIVE_CHANGE
            }
            ChallengeStep.MOVE_CLOSER -> {
                val scaleVar = if (stepScaleValues.size >= 2)
                    abs(stepScaleValues.last() - stepScaleValues.first()) else 0f
                scaleVar > MOVE_MIN_SCALE_VARIATION
            }
            ChallengeStep.MOVE_AWAY -> {
                val scaleVar = if (stepScaleValues.size >= 2)
                    abs(stepScaleValues.last() - stepScaleValues.first()) else 0f
                scaleVar > MOVE_MIN_SCALE_VARIATION
            }
            ChallengeStep.ANALYZING, ChallengeStep.DONE -> true
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Transitions
    // ─────────────────────────────────────────────────────────────────────────

    private fun completeStep(step: ChallengeStep, score: Float) {
        timeoutJob?.cancel()
        stepScores[step] = score
        Log.d(TAG, "Step $step completed. Score: ${"%.2f".format(score)}")

        val next = nextStep(step)
        if (next == null) {
            finishChallenge()
        } else {
            transitionTo(next)
        }
    }

    private fun transitionTo(step: ChallengeStep) {
        stepStartTime   = System.currentTimeMillis()
        stepValidFrames = 0
        stepScoreSum    = 0f
        clearStepBuffers()

        val timeout = STEP_TIMEOUTS[step] ?: 4000L
        _state.value = _state.value.copy(
            currentStep       = step,
            currentStepScore  = 0f,
            stepProgress      = 0f,
            validFramesInStep = 0,
            isRunning         = true
        )

        // Hard timeout de sécurité (évite de bloquer indéfiniment)
        timeoutJob = scope.launch {
            delay(timeout + 1500L)  // +1.5s de grâce
            if (_state.value.currentStep == step && _state.value.isRunning) {
                Log.w(TAG, "Hard timeout for step $step")
                completeStep(step, stepScores[step] ?: 0.3f)
            }
        }

        Log.d(TAG, "Transition → $step (timeout: ${timeout}ms)")
    }

    private fun finishChallenge() {
        timeoutJob?.cancel()
        val globalScore = computeGlobalScore()
        _state.value = _state.value.copy(
            currentStep  = ChallengeStep.DONE,
            isRunning    = false,
            isDone       = true,
            globalScore  = globalScore,
            stepScores   = stepScores.toMap()
        )
        Log.d(TAG, "Challenge DONE. Global score: ${"%.2f".format(globalScore)}")
    }

    /**
     * Score global pondéré selon l'importance de chaque étape.
     *
     * TILT steps sont les plus discriminants pour la liveness physique.
     */
    private fun computeGlobalScore(): Float {
        val weights = mapOf(
            ChallengeStep.HOLD_STILL  to 0.15f,
            ChallengeStep.HOLD_STEADY to 0.15f,
            ChallengeStep.TILT_LEFT   to 0.30f,
            ChallengeStep.TILT_RIGHT  to 0.30f,
            ChallengeStep.MOVE_CLOSER to 0.15f,
            ChallengeStep.MOVE_AWAY   to 0.10f
        )
        var totalWeight = 0f
        var weightedSum = 0f
        for ((step, weight) in weights) {
            val score = stepScores[step]
            if (score != null) {
                weightedSum += score * weight
                totalWeight += weight
            }
        }
        return if (totalWeight > 0f) (weightedSum / totalWeight).coerceIn(0f, 1f) else 0f
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Utils
    // ─────────────────────────────────────────────────────────────────────────

    private fun nextStep(current: ChallengeStep): ChallengeStep? = when (current) {
        ChallengeStep.HOLD_STILL, ChallengeStep.HOLD_STEADY  -> ChallengeStep.TILT_LEFT
        ChallengeStep.TILT_LEFT   -> ChallengeStep.TILT_RIGHT
        ChallengeStep.TILT_RIGHT  -> ChallengeStep.MOVE_CLOSER
        ChallengeStep.MOVE_CLOSER -> ChallengeStep.MOVE_AWAY
        ChallengeStep.MOVE_AWAY   -> null
        ChallengeStep.ANALYZING   -> null
        ChallengeStep.DONE        -> null
    }

    private fun accumulateMetrics(m: FrameMetrics) {
        stepFlowDivergences.add(m.flowDivergence)
        stepPerspectiveValues.add(m.perspectiveChange)
        stepScaleValues.add(m.homographyScale)
        stepFlowMagnitudes.add(m.flowMagnitude)
        // Garder seulement les 20 dernières valeurs
        if (stepFlowDivergences.size  > 20) stepFlowDivergences.removeAt(0)
        if (stepPerspectiveValues.size > 20) stepPerspectiveValues.removeAt(0)
        if (stepScaleValues.size      > 20) stepScaleValues.removeAt(0)
        if (stepFlowMagnitudes.size   > 20) stepFlowMagnitudes.removeAt(0)
    }

    private fun clearStepBuffers() {
        stepFlowDivergences.clear()
        stepPerspectiveValues.clear()
        stepScaleValues.clear()
        stepFlowMagnitudes.clear()
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Data classes publiques
// ─────────────────────────────────────────────────────────────────────────────

data class ChallengeState(
    val currentStep       : ChallengeStep = ChallengeStep.HOLD_STILL,
    val currentStepScore  : Float         = 0f,
    val stepProgress      : Float         = 0f,       // [0..1] progression temporelle
    val validFramesInStep : Int           = 0,
    val isRunning         : Boolean       = false,
    val isDone            : Boolean       = false,
    val globalScore       : Float         = 0f,
    val stepScores        : Map<ChallengeStep, Float> = emptyMap()
)

/** Paquet de métriques passé par frame au ChallengeManager */
data class FrameMetrics(
    val documentDetected : Boolean,
    val flowMagnitude    : Float,    // norme flot optique moyen (pixels)
    val flowDivergence   : Float,    // divergence reflets vs coins [0..1]
    val perspectiveChange: Float,    // |h7|+|h8| de l'homographie
    val homographyScale  : Float,    // facteur d'échelle (1.0 = inchangé)
    val isDeviceStill    : Boolean,  // gyro < seuil
    val trackedPoints    : Int       // nb de points LK trackés
)
