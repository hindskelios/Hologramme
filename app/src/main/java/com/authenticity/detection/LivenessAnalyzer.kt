package com.authenticity.detection

import com.authenticity.model.*
import org.opencv.core.Mat

/**
 * LivenessAnalyzer
 * 
 * Coordinator that runs various specialized analyzers on each frame
 * and maintains session state to compute the final verdict.
 */
class LivenessAnalyzer {
    
    var imuCorrelator: ImuLivenessCorrelator? = null

    private val opticalFlowAnalyzer = OpticalFlowAnalyzer()
    private val screenSpoofDetector = ScreenSpoofDetector()
    private val reflectionAnalyzer = ReflectionAnalyzer()
    private val perspectiveAnalyzer = PerspectiveEvolutionAnalyzer()
    private val temporalAnalyzer = TemporalConsistencyAnalyzer()
    private val qualityAnalyzer = QualityAnalyzer()
    private val scoreEngine = LivenessScoreEngine()
    
    private var lastReflectionResult: ReflectionAnalyzer.ReflectionResult? = null
    
    fun analyzeFrame(frame: Mat, session: LivenessSession, detection: DocumentDetector.DetectionResult?): FrameAnalysis {
        if (detection == null || detection.confidence < 0.35f) {
            return FrameAnalysis(documentDetected = false)
        }

        val quality = qualityAnalyzer.analyze(frame, detection.boundingRect)
        if (!quality.isAcceptable) {
            val analysis = FrameAnalysis(
                documentDetected = false,
                documentConfidence = detection.confidence,
                overallQuality = quality.overallQuality,
                blurScore = quality.blurScore,
                brightnessScore = quality.brightnessScore,
                exposureScore = quality.exposureScore,
                documentSizeScore = quality.documentSizeScore,
                motionBlurScore = quality.motionBlurScore,
                qualityAcceptable = false
            )
            session.addFrame(analysis)
            return analysis
        }

        // Run individual analyzers
        val flow = opticalFlowAnalyzer.analyze(frame)
        val spoof = screenSpoofDetector.detect(frame, detection.boundingRect)
        val reflection = reflectionAnalyzer.analyzeReflections(frame, detection.boundingRect)
        val perspective = perspectiveAnalyzer.analyze(frame)
        
        // Specular dynamism
        val dynamism = lastReflectionResult?.let {
            reflectionAnalyzer.computeSpecularDynamism(it, reflection, frame.width().toFloat(), frame.height().toFloat())
        } ?: 0f
        lastReflectionResult = reflection
        
        // IMU correlation
        val imuResult = imuCorrelator?.computeCorrelation(
            flow.docMotionVector[0], 
            flow.flowDivergence,
            flow.isRigidMotion
        )

        // Temporal consistency
        val temporal = temporalAnalyzer.push(
            flow.flowDivergence,
            spoof.moireScore,
            dynamism,
            reflection.specularIntensity, 
            reflection.textureRichnessScore,
            imuResult?.correlationScore ?: 0f
        )
        
        val analysis = FrameAnalysis(
            documentDetected = true,
            documentConfidence = detection.confidence,
            flowDivergence = flow.flowDivergence,
            flowMagnitude = flow.hasEnoughMotion.let { if (it) 1.0f else 0.0f },
            trackedPoints = flow.trackedDocPoints,
            isRigidMotion = flow.isRigidMotion,
            perspectiveChange = perspective.cumulativePerspectiveChange,
            homographyScale = flow.globalTranslation[0],
            isDeviceStill = imuResult?.isDeviceStill ?: true,
            temporalConsistencyScore = temporal.overallConsistencyScore,
            moireScore = spoof.moireScore,
            specularIntensity = reflection.specularIntensity,
            specularRegionCount = reflection.specularRegionCount,
            brightnessVariance = reflection.textureRichnessScore,
            overallQuality = quality.overallQuality,
            blurScore = quality.blurScore,
            brightnessScore = quality.brightnessScore,
            exposureScore = quality.exposureScore,
            documentSizeScore = quality.documentSizeScore,
            motionBlurScore = quality.motionBlurScore,
            qualityAcceptable = true,
            hologramRegions = reflection.hologramRegions,
            hologramActivityDetected = reflection.hologramRegions.isNotEmpty()
        )
        
        session.addFrame(analysis)
        return analysis
    }

    fun computeVerdict(session: LivenessSession, challengeState: ChallengeState?): ScoreReport {
        if (session.frames.isEmpty()) {
            return ScoreReport(
                result = VerificationResult.UNKNOWN,
                confidenceScore = 0f,
                reflectionDynamismScore = 0f,
                moireAvgScore = 0f,
                textureScore = 0f,
                motionConsistencyScore = 0f,
                framesAnalyzed = 0,
                verdictDetails = "No frames analyzed"
            )
        }

        val recentFrames = session.frames.takeLast(60)
        val avgQuality = recentFrames.map { it.overallQuality }.average().toFloat()
        val acceptableQualityFrames = recentFrames.count { it.qualityAcceptable }
        val minAcceptableFrames = minOf(5, recentFrames.size)

        if (acceptableQualityFrames < minAcceptableFrames || avgQuality < QualityAnalyzer.QUALITY_THRESHOLD) {
            val avgBlur = recentFrames.map { it.blurScore }.average().toFloat()
            val avgBrightness = recentFrames.map { it.brightnessScore }.average().toFloat()
            val avgExposure = recentFrames.map { it.exposureScore }.average().toFloat()
            val avgSize = recentFrames.map { it.documentSizeScore }.average().toFloat()
            val avgMotionBlur = recentFrames.map { it.motionBlurScore }.average().toFloat()
            val instructions = buildQualityInstructions(avgBlur, avgBrightness, avgExposure, avgSize, avgMotionBlur)

            return ScoreReport(
                result = VerificationResult.UNKNOWN,
                confidenceScore = 0f,
                reflectionDynamismScore = 0f,
                moireAvgScore = 0f,
                textureScore = 0f,
                motionConsistencyScore = avgQuality,
                framesAnalyzed = recentFrames.size,
                verdictDetails = "Qualité insuffisante pour une analyse fiable.\n$instructions"
            )
        }

        // Aggregate data for the score engine
        val flowConsistencyScore = recentFrames.map { it.temporalConsistencyScore }.average().toFloat().coerceAtLeast(0.35f)
        val avgPerspective = recentFrames.map { it.perspectiveChange }.average().toFloat()
        val perspectiveScore = (avgPerspective / 0.006f).coerceIn(0f, 1f)
        val avgSpecularIntensity = recentFrames.map { it.specularIntensity }.average().toFloat()
        val avgSpecularRegions = recentFrames.map { it.specularRegionCount.toFloat() }.average().toFloat()
        val reflectionScore = ((avgSpecularIntensity / 220f) * 0.5f + (avgSpecularRegions / 2f) * 0.5f).coerceIn(0f, 1f)

        val input = LivenessScoreEngine.EngineInput(
            flowDivergenceAvg = recentFrames.map { it.flowDivergence }.average().toFloat(),
            flowConsistencyScore = flowConsistencyScore,
            hasIndependentSpecularMotion = recentFrames.any { it.flowDivergence > 0.2f },
            temporalConsistencyScore = recentFrames.last().temporalConsistencyScore,
            smoothedFlowDivergence = recentFrames.takeLast(10).map { it.flowDivergence }.average().toFloat(),
            hasAbruptTransition = false,
            imuCorrelationScore = 0.5f,
            gyroAvgMagnitude = 0.1f,
            isDeviceStillMostly = recentFrames.all { it.isDeviceStill },
            perspectiveScore = perspectiveScore,
            perspectiveChangeDetected = true,
            temporalSmoothness = 0.8f,
            challengeGlobalScore = challengeState?.globalScore ?: 0f,
            challengeCompleted = challengeState?.isDone ?: false,
            tiltStepsScore = challengeState?.stepScores?.values?.average()?.toFloat() ?: 0f,
            reflectionDynamismScore = reflectionScore,
            avgSpecularRegions = avgSpecularRegions,
            textureRichnessScore = recentFrames.map { it.brightnessVariance }.average().toFloat(),
            screenSpoofScore = recentFrames.map { it.moireScore }.average().toFloat(),
            moireAvgScore = recentFrames.map { it.moireScore }.average().toFloat(),
            refreshBandAvg = recentFrames.map { it.refreshBandScore }.average().toFloat(),
            framesAnalyzed = recentFrames.size,
            validDocFrames = recentFrames.count { it.documentDetected }
        )
        
        return scoreEngine.computeVerdict(input)
    }

    fun reset() {
        opticalFlowAnalyzer.reset()
        perspectiveAnalyzer.reset()
        temporalAnalyzer.reset()
        lastReflectionResult = null
    }

    private fun buildQualityInstructions(
        blurScore: Float,
        brightnessScore: Float,
        exposureScore: Float,
        documentSizeScore: Float,
        motionBlurScore: Float
    ): String {
        val hints = mutableListOf<String>()
        if (blurScore < 0.40f) hints += "Stabilisez la caméra et le document."
        if (brightnessScore < 0.40f) hints += "Améliorez l'éclairage ambiant."
        if (exposureScore < 0.40f) hints += "Réduisez la surexposition et les zones brûlées."
        if (documentSizeScore < 0.40f) hints += "Rapprochez le document du cadre."
        if (motionBlurScore < 0.40f) hints += "Évitez le mouvement pendant la capture."
        if (hints.isEmpty()) hints += "Recadrez le document et recommencez."
        return hints.joinToString("\n")
    }
}
