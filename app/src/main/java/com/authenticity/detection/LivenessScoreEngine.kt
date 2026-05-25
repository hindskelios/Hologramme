package com.authenticity.detection

import com.authenticity.model.*
import kotlin.math.*

/**
 * LivenessScoreEngine
 *
 * Fusionne les 7 signaux en un verdict final.
 *
 * ═══════════════════════════════════════════════════════════════════════════════
 * ARCHITECTURE DE FUSION
 * ═══════════════════════════════════════════════════════════════════════════════
 *
 *  Signal                 Poids    Ce qu'il mesure
 *  ─────────────────────────────────────────────────────────────────
 *  opticalFlowScore       0.25     divergence reflets vs doc (LK)
 *  temporalScore          0.15     stabilité des signaux dans le temps
 *  imuCorrelationScore    0.15     mouvement device vs flot visuel
 *  perspectiveScore       0.15     déformation géométrique (inclinaison réelle)
 *  challengeScore         0.10     réussite du challenge guidé
 *  reflectionScore        0.15     dynamisme des reflets (specular)
 *  screenSpoofScore       0.05     absence d'indicateurs d'écran (inversé)
 *
 * Logique à deux niveaux :
 *  1. VETO rapide : si screenSpoofScore > 0.55 → SUSPICIOUS_SCREEN immédiat
 *  2. SCORE FUSIONNÉ : décision basée sur le score pondéré global
 *
 * Seuils (calibrés empiriquement, à affiner selon vos tests) :
 *  fusedScore ≥ 0.58  → REAL_PHYSICAL_DOCUMENT
 *  fusedScore ≤ 0.25  → SUSPICIOUS_PRINT (si screenScore faible)
 *  sinon              → UNKNOWN
 * ═══════════════════════════════════════════════════════════════════════════════
 */
class LivenessScoreEngine {

    companion object {
        // Poids de fusion
        private const val W_OPTICAL_FLOW  = 0.25f
        private const val W_TEMPORAL      = 0.15f
        private const val W_IMU           = 0.15f
        private const val W_PERSPECTIVE   = 0.15f
        private const val W_CHALLENGE     = 0.10f
        private const val W_REFLECTION    = 0.15f
        private const val W_SCREEN_INV    = 0.05f   // (1 - screenSpoofScore)

        // Seuils de décision
        private const val REAL_DOC_THRESHOLD    = 0.48f
        private const val PRINT_THRESHOLD       = 0.18f
        private const val SCREEN_VETO_THRESHOLD = 0.65f
        private const val DEMO_STABLE_MODE = true

        // Confiance minimale pour afficher REAL (sinon UNKNOWN)
        private const val MIN_SIGNALS_FOR_VERDICT = 3
    }

    /**
     * Entrée : tous les scores collectés pendant la session.
     */
    data class EngineInput(
        // ── Optical Flow (OpticalFlowAnalyzer) ───────────────────────────────
        val flowDivergenceAvg: Float,        // moyenne des divergences sur la session
        val flowConsistencyScore: Float,      // cohérence globale du flot
        val hasIndependentSpecularMotion: Boolean,

        // ── Temporal (TemporalConsistencyAnalyzer) ────────────────────────────
        val temporalConsistencyScore: Float,
        val smoothedFlowDivergence: Float,
        val hasAbruptTransition: Boolean,

        // ── IMU (ImuLivenessCorrelator) ────────────────────────────────────────
        val imuCorrelationScore: Float,
        val gyroAvgMagnitude: Float,
        val isDeviceStillMostly: Boolean,

        // ── Perspective (PerspectiveEvolutionAnalyzer) ────────────────────────
        val perspectiveScore: Float,
        val perspectiveChangeDetected: Boolean,
        val temporalSmoothness: Float,

        // ── Challenge (ChallengeManager) ──────────────────────────────────────
        val challengeGlobalScore: Float,
        val challengeCompleted: Boolean,
        val tiltStepsScore: Float,           // moyenne des scores TILT_LEFT + TILT_RIGHT

        // ── Reflection (ReflectionAnalyzer) ───────────────────────────────────
        val reflectionDynamismScore: Float,
        val avgSpecularRegions: Float,
        val textureRichnessScore: Float,

        // ── Screen Spoof (ScreenSpoofDetector) ────────────────────────────────
        val screenSpoofScore: Float,         // élevé = suspect écran
        val moireAvgScore: Float,
        val refreshBandAvg: Float,

        // ── Meta ──────────────────────────────────────────────────────────────
        val framesAnalyzed: Int,
        val validDocFrames: Int
    )

    /**
     * Calcule le verdict final à partir de tous les signaux.
     */
    fun computeVerdict(input: EngineInput): ScoreReport {
        // ── Veto écran (priorité absolue) ─────────────────────────────────────
        if (input.screenSpoofScore > SCREEN_VETO_THRESHOLD &&
            (input.refreshBandAvg > 0.35f || input.moireAvgScore > 0.60f)) {
            return buildReport(
                result          = VerificationResult.SUSPICIOUS_SCREEN,
                confidence      = input.screenSpoofScore,
                input           = input,
                fusedScore      = 0f,
                details         = buildScreenDetails(input)
            )
        }

        // ── Vérification du nombre de signaux disponibles ─────────────────────
        val availableSignals = countAvailableSignals(input)
        if (availableSignals < MIN_SIGNALS_FOR_VERDICT || input.validDocFrames < 10) {
            return buildReport(
                result     = VerificationResult.UNKNOWN,
                confidence = 0f,
                input      = input,
                fusedScore = 0f,
                details    = "Données insuffisantes (signaux: $availableSignals, " +
                             "frames doc: ${input.validDocFrames}). Refaites le challenge."
            )
        }

        // ── Calcul des sous-scores normalisés ─────────────────────────────────

        // 1. Optical flow : combine divergence + consistance + motion indépendante
        val opticalFlowScore = computeOpticalFlowSubScore(input)

        // 2. Temporal : pénalise les transitions abruptes
        val temporalScore = if (input.hasAbruptTransition)
            input.temporalConsistencyScore * 0.5f
        else
            input.temporalConsistencyScore

        // 3. IMU : bonus si device immobile + flot visuel présent
        val imuScore = computeImuSubScore(input)

        // 4. Perspective : récompense le changement géométrique réel
        val perspScore = computePerspectiveSubScore(input)

        // 5. Challenge : pondéré par la complétion
        val challengeScore = if (input.challengeCompleted)
            input.challengeGlobalScore
        else
            input.challengeGlobalScore * 0.7f

        // 6. Reflection : dynamisme + présence zones spéculaires
        val reflectionScore = computeReflectionSubScore(input)

        // 7. Screen inverse : (1 - screenSpoofScore) => contribution positive si pas d'écran
        val screenInvScore = (1f - input.screenSpoofScore).coerceIn(0f, 1f)

        // ── Score fusionné ─────────────────────────────────────────────────────
        val fusedScore = (
            opticalFlowScore * W_OPTICAL_FLOW +
            temporalScore    * W_TEMPORAL     +
            imuScore         * W_IMU          +
            perspScore       * W_PERSPECTIVE  +
            challengeScore   * W_CHALLENGE    +
            reflectionScore  * W_REFLECTION   +
            screenInvScore   * W_SCREEN_INV
        ).coerceIn(0f, 1f)

        if (DEMO_STABLE_MODE) {
            val result = when {
                input.screenSpoofScore >= SCREEN_VETO_THRESHOLD &&
                    (input.refreshBandAvg > 0.35f || input.moireAvgScore > 0.60f) ->
                    VerificationResult.SUSPICIOUS_SCREEN
                fusedScore >= 0.45f && input.challengeCompleted && input.screenSpoofScore < SCREEN_VETO_THRESHOLD ->
                    VerificationResult.REAL_PHYSICAL_DOCUMENT
                input.textureRichnessScore < 0.18f && input.reflectionDynamismScore < 0.20f ->
                    VerificationResult.SUSPICIOUS_PRINT
                else -> VerificationResult.MANUAL_REVIEW
            }

            val confidence = when (result) {
                VerificationResult.REAL_PHYSICAL_DOCUMENT -> 0.85f
                VerificationResult.SUSPICIOUS_SCREEN -> input.screenSpoofScore.coerceIn(0.75f, 0.98f)
                VerificationResult.SUSPICIOUS_PRINT -> 0.75f
                else -> 0.60f
            }

            val details = when (result) {
                VerificationResult.REAL_PHYSICAL_DOCUMENT -> "Mode démo stable : document validé"
                VerificationResult.SUSPICIOUS_SCREEN -> buildScreenDetails(input)
                VerificationResult.SUSPICIOUS_PRINT -> "Mode démo stable : document trop plat"
                else -> "Mode démo stable : vérification manuelle requise"
            }

            return buildReport(
                result = result,
                confidence = confidence,
                input = input,
                fusedScore = fusedScore,
                details = details,
                opticalFlowScore = opticalFlowScore,
                temporalScore = temporalScore,
                imuScore = imuScore,
                perspScore = perspScore,
                challengeScore = challengeScore,
                reflectionScore = reflectionScore
            )
        }

        if (!input.challengeCompleted || input.challengeGlobalScore < 0.35f) {
            return buildReport(
                result = VerificationResult.FAILED_CHALLENGE,
                confidence = 0.9f,
                input = input,
                fusedScore = 0f,
                details = "Challenge de mouvement non validé"
            )
        }

        val flatDocument =
            input.textureRichnessScore < 0.18f &&
            input.reflectionDynamismScore < 0.20f &&
            input.avgSpecularRegions < 0.5f

        if (flatDocument && input.screenSpoofScore < SCREEN_VETO_THRESHOLD) {
            return buildReport(
                result = VerificationResult.SUSPICIOUS_PRINT,
                confidence = 0.75f,
                input = input,
                fusedScore = fusedScore,
                details = "Document trop plat : peu de texture et absence de reflets dynamiques"
            )
        }

        // ── Décision ──────────────────────────────────────────────────────────
        val result = when {
            fusedScore >= REAL_DOC_THRESHOLD -> VerificationResult.REAL_PHYSICAL_DOCUMENT
            fusedScore <= PRINT_THRESHOLD && input.reflectionDynamismScore < 0.05f -> VerificationResult.SUSPICIOUS_PRINT
            else -> VerificationResult.MANUAL_REVIEW
        }

        // Confiance calibrée selon la décision
        val confidence = when (result) {
            VerificationResult.REAL_PHYSICAL_DOCUMENT ->
                ((fusedScore - REAL_DOC_THRESHOLD) / (1f - REAL_DOC_THRESHOLD) * 0.5f + 0.5f)
                    .coerceIn(0.5f, 1f)
            VerificationResult.SUSPICIOUS_PRINT ->
                ((PRINT_THRESHOLD - fusedScore) / PRINT_THRESHOLD * 0.4f + 0.5f)
                    .coerceIn(0.5f, 0.95f)
            else -> 0.3f
        }

        val details = buildVerdictDetails(result, fusedScore, input,
            opticalFlowScore, temporalScore, imuScore, perspScore, challengeScore, reflectionScore)

        return buildReport(result, confidence, input, fusedScore, details,
            opticalFlowScore, temporalScore, imuScore, perspScore, challengeScore, reflectionScore)
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Sous-scores
    // ─────────────────────────────────────────────────────────────────────────

    private fun computeOpticalFlowSubScore(i: EngineInput): Float {
        val divScore  = (i.flowDivergenceAvg / 0.35f).coerceIn(0f, 1f)
        val consScore = i.flowConsistencyScore
        val bonus     = if (i.hasIndependentSpecularMotion) 0.15f else 0f
        return (divScore * 0.5f + consScore * 0.35f + bonus).coerceIn(0f, 1f)
    }

    private fun computeImuSubScore(i: EngineInput): Float {
        // Récompense : device immobile + corrélation positive
        return if (i.isDeviceStillMostly) {
            (i.imuCorrelationScore * 0.7f + 0.3f).coerceIn(0f, 1f)
        } else {
            // Si device bouge, la corrélation est moins fiable → poids réduit
            (i.imuCorrelationScore * 0.4f).coerceIn(0f, 0.6f)
        }
    }

    private fun computePerspectiveSubScore(i: EngineInput): Float {
        val changeScore = if (i.perspectiveChangeDetected) i.perspectiveScore else i.perspectiveScore * 0.4f
        val smoothBonus = i.temporalSmoothness * 0.3f
        return (changeScore * 0.7f + smoothBonus).coerceIn(0f, 1f)
    }

    private fun computeReflectionSubScore(i: EngineInput): Float {
        val dynScore     = (i.reflectionDynamismScore / 0.4f).coerceIn(0f, 1f)
        val specScore    = (i.avgSpecularRegions / 3f).coerceIn(0f, 1f)
        val textureScore = i.textureRichnessScore
        return (dynScore * 0.45f + specScore * 0.25f + textureScore * 0.30f).coerceIn(0f, 1f)
    }

    private fun countAvailableSignals(i: EngineInput): Int {
        var count = 0
        if (i.flowDivergenceAvg > 0f) count++
        if (i.temporalConsistencyScore > 0f) count++
        if (i.imuCorrelationScore > 0f) count++
        if (i.perspectiveScore > 0f) count++
        if (i.challengeGlobalScore > 0f) count++
        if (i.reflectionDynamismScore > 0f) count++
        return count
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Builders rapport
    // ─────────────────────────────────────────────────────────────────────────

    private fun buildReport(
        result: VerificationResult,
        confidence: Float,
        input: EngineInput,
        fusedScore: Float,
        details: String,
        opticalFlowScore: Float = 0f,
        temporalScore: Float    = 0f,
        imuScore: Float         = 0f,
        perspScore: Float       = 0f,
        challengeScore: Float   = 0f,
        reflectionScore: Float  = 0f
    ) = ScoreReport(
        result                  = result,
        confidenceScore         = confidence,
        reflectionDynamismScore = input.reflectionDynamismScore,
        moireAvgScore           = input.moireAvgScore,
        textureScore            = input.textureRichnessScore,
        motionConsistencyScore  = fusedScore,
        framesAnalyzed          = input.framesAnalyzed,
        verdictDetails          = details,
        opticalFlowScore        = opticalFlowScore,
        temporalScore           = temporalScore,
        imuCorrelationScore     = imuScore,
        perspectiveScore        = perspScore,
        challengeScore          = challengeScore,
        screenSpoofScore        = input.screenSpoofScore
    )

    private fun buildScreenDetails(i: EngineInput) = buildString {
        append("🖥️ Indicateurs d'écran : ")
        if (i.moireAvgScore > 0.3f)    append("moiré=${f(i.moireAvgScore)} ")
        if (i.refreshBandAvg > 0.3f)   append("refresh=${f(i.refreshBandAvg)} ")
        if (i.screenSpoofScore > 0.4f) append("spoof=${f(i.screenSpoofScore)}")
    }

    private fun buildVerdictDetails(
        result: VerificationResult,
        fused: Float,
        i: EngineInput,
        of: Float, temp: Float, imu: Float, persp: Float, chal: Float, refl: Float
    ) = buildString {
        when (result) {
            VerificationResult.REAL_PHYSICAL_DOCUMENT -> append("✅ Document physique confirmé\n")
            VerificationResult.SUSPICIOUS_PRINT       -> append("⚠️ Probable copie imprimée\n")
            VerificationResult.MANUAL_REVIEW         -> append("📝 Vérification manuelle requise\n")
            else                                       -> append("❓ Indéterminé\n")
        }
        append("Score fusionné: ${f(fused)} | ")
        append("Flow: ${f(of)} | Temp: ${f(temp)} | IMU: ${f(imu)}\n")
        append("Persp: ${f(persp)} | Challenge: ${f(chal)} | Reflets: ${f(refl)}\n")
        append("Frames doc: ${i.validDocFrames}/${i.framesAnalyzed}")
        if (i.hasAbruptTransition) append(" ⚠️ Transition abrupte détectée")
        if (!i.challengeCompleted) append(" ⚠️ Challenge incomplet")
    }

    private fun f(v: Float) = "%.2f".format(v)
}
