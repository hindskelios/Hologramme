package com.authenticity.model

// ─────────────────────────────────────────────────────────────────────────────
// VerificationResult : résultat final de la vérification de liveness document
// ─────────────────────────────────────────────────────────────────────────────

//enum class VerificationResult {
//    /** Document physique réel détecté avec confiance suffisante */
//    REAL_PHYSICAL_DOCUMENT,
//
//    /** Probable affichage sur écran (moiré, bandes refresh, lumière uniforme) */
//    SUSPICIOUS_SCREEN,
//
//    /** Probable photocopie ou photo imprimée (absence de reflets dynamiques) */
//    SUSPICIOUS_PRINT,
//
//    /** Pas assez de données pour conclure */
//    UNKNOWN
//}

enum class VerificationResult {
    REAL_PHYSICAL_DOCUMENT,
    SUSPICIOUS_SCREEN,
    SUSPICIOUS_PRINT,
    MANUAL_REVIEW,
    FAILED_CHALLENGE,
    UNKNOWN
}
enum class LivenessReasonCode {
    LOW_REFLECTION_DYNAMICS,
    SCREEN_MOIRE_DETECTED,
    REFRESH_BANDS_DETECTED,
    LIGHT_TOO_UNIFORM,
    FAILED_TILT_LEFT,
    FAILED_TILT_RIGHT,
    CHALLENGE_NOT_COMPLETED,
    LOW_TEMPORAL_STABILITY,
    IMU_NOT_AVAILABLE,
    LOW_PERSPECTIVE_CONSISTENCY,
    LOW_OPTICAL_FLOW_CONFIDENCE,
    NOT_ENOUGH_FRAMES,
    DOCUMENT_NOT_STABLE,
    POSSIBLE_PRINT_COPY,
    MANUAL_REVIEW_REQUIRED
}

data class LivenessDebugReport(
    val finalScore: Float = 0f,
    val opticalFlowScore: Float = 0f,
    val temporalScore: Float = 0f,
    val imuCorrelationScore: Float = 0f,
    val perspectiveScore: Float = 0f,
    val challengeScore: Float = 0f,
    val reflectionScore: Float = 0f,
    val screenSpoofScore: Float = 0f,
    val framesAnalyzed: Int = 0,
    val validDocFrames: Int = 0,
    val challengeCompleted: Boolean = false,
    val validatedChallengeSteps: Int = 0,
    val challengeDurationMs: Long = 0L
)

enum class ChallengeStep {
    HOLD_STILL,         // Étape 1 : baseline immobile (renommé de HOLD_STEADY)
    HOLD_STEADY,        // Alias rétro-compatible
    TILT_LEFT,          // Étape 2 : incliner à gauche
    TILT_RIGHT,         // Étape 3 : incliner à droite
    MOVE_CLOSER,        // Étape 4 : avancer le document
    MOVE_AWAY,          // Étape 5 : reculer le document
    ANALYZING,          // Analyse en cours
    DONE                // Challenge terminé
}

data class HologramRegion(
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val intensity: Float = 0f
)

// ─────────────────────────────────────────────────────────────────────────────
// FrameAnalysis : résultat de l'analyse d'une frame individuelle
// ─────────────────────────────────────────────────────────────────────────────

data class FrameAnalysis(
    val timestamp: Long = System.currentTimeMillis(),

    // Document détecté dans la frame ?
    val documentDetected: Boolean = false,

    // Score de confiance détection rectangle [0..1]
    val documentConfidence: Float = 0f,

    // Luminosité moyenne de la zone document [0..255]
    val meanBrightness: Float = 0f,

    // Variance de luminosité (texture) — faible = photocopie plate
    val brightnessVariance: Float = 0f,

    // Nombre de zones spéculaires détectées (reflets brillants)
    val specularRegionCount: Int = 0,

    // Intensité moyenne des zones spéculaires [0..255]
    val specularIntensity: Float = 0f,

    // Score de pattern moiré [0..1] — élevé = probable écran
    val moireScore: Float = 0f,

    // Score de bandes de refresh [0..1] — élevé = probable écran
    val refreshBandScore: Float = 0f,

    // Uniformité de la lumière [0..1] — élevé = probable écran
    val lightUniformityScore: Float = 0f,

    // Vecteur de mouvement global du document (en pixels)
    val documentMotionVector: Pair<Float, Float> = Pair(0f, 0f),

    // Mouvement des zones spéculaires (en pixels)
    val specularMotionVector: Pair<Float, Float> = Pair(0f, 0f),

    // ── Moteur v2 : optical flow + perspective + IMU ──────────────────────────
    val flowDivergence: Float = 0f,       // divergence reflets vs coins [0..1]
    val flowMagnitude: Float = 0f,        // norme flot moyen (pixels/frame)
    val trackedPoints: Int = 0,           // nb points LK trackés
    val isRigidMotion: Boolean = false,   // mouvement rigide détecté
    val perspectiveChange: Float = 0f,    // variation |h7|+|h8| vs baseline
    val homographyScale: Float = 1f,      // facteur échelle homographie
    val isDeviceStill: Boolean = true,    // gyro < seuil
    val gyroMagnitude: Float = 0f,        // magnitude gyroscope (rad/s)
    val temporalConsistencyScore: Float = 0f,  // score buffer glissant

    // ── Qualité d'acquisition ───────────────────────────────────────────────
    val overallQuality: Float = 0f,
    val blurScore: Float = 0f,
    val brightnessScore: Float = 0f,
    val exposureScore: Float = 0f,
    val documentSizeScore: Float = 0f,
    val motionBlurScore: Float = 0f,
    val qualityAcceptable: Boolean = false,

    // ── Hologram focus overlay ─────────────────────────────────────────────
    val hologramRegions: List<HologramRegion> = emptyList(),
    val hologramActivityDetected: Boolean = false
)

// ─────────────────────────────────────────────────────────────────────────────
// LivenessSession : accumulation des frames pendant le challenge
// ─────────────────────────────────────────────────────────────────────────────

data class LivenessSession(
    val frames: MutableList<FrameAnalysis> = mutableListOf(),
    val startTime: Long = System.currentTimeMillis(),
    var currentStep: ChallengeStep = ChallengeStep.HOLD_STEADY,
    var stepFrameCounts: MutableMap<ChallengeStep, Int> = mutableMapOf()
) {
    fun addFrame(frame: FrameAnalysis) {
        frames.add(frame)
        stepFrameCounts[currentStep] = (stepFrameCounts[currentStep] ?: 0) + 1
    }

    fun frameCount(): Int = frames.size

    fun recentFrames(n: Int): List<FrameAnalysis> =
        frames.takeLast(n)
}

// ─────────────────────────────────────────────────────────────────────────────
// ScoreReport : rapport détaillé du verdict final
// ─────────────────────────────────────────────────────────────────────────────

data class ScoreReport(
    val result: VerificationResult,
    val confidenceScore: Float,
    val reflectionDynamismScore: Float,
    val moireAvgScore: Float,
    val textureScore: Float,
    val motionConsistencyScore: Float,
    val framesAnalyzed: Int,
    val verdictDetails: String,
    // ── Scores v2 ────────────────────────────────────────────────────────────
    val opticalFlowScore: Float = 0f,
    val temporalScore: Float = 0f,
    val imuCorrelationScore: Float = 0f,
    val perspectiveScore: Float = 0f,
    val challengeScore: Float = 0f,
    val screenSpoofScore: Float = 0f ,
    val reasonCodes: List<LivenessReasonCode> = emptyList(),
    val debugReport: LivenessDebugReport = LivenessDebugReport()// élevé = suspect écran
)
