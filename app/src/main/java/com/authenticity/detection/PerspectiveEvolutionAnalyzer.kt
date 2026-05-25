package com.authenticity.detection

import android.util.Log
import org.opencv.calib3d.Calib3d
import org.opencv.core.*
import org.opencv.imgproc.Imgproc
import kotlin.math.*

/**
 * PerspectiveEvolutionAnalyzer
 *
 * ═══════════════════════════════════════════════════════════════════════════════
 * PRINCIPE MATHÉMATIQUE
 * ═══════════════════════════════════════════════════════════════════════════════
 *
 * Une homographie H est une transformation projective 3×3 qui mappe
 * tous les points d'un plan dans une image vers un autre plan dans une autre image.
 *
 *   p' = H · p    (coordonnées homogènes)
 *
 *   H = [h1 h2 h3]    décomposable en :
 *       [h4 h5 h6]     - translation : (h3, h6)
 *       [h7 h8  1]     - rotation : atan2(h4, h1) ≈ θ
 *                      - scale : sqrt(h1²+h4²)
 *                      - shear/perspective : h7, h8
 *
 * ── Ce qu'on mesure ─────────────────────────────────────────────────────────
 *
 * 1. DÉFORMATION PERSPECTIVE (h7, h8) :
 *    Un document physique incliné → changement de perspective réel → h7/h8 varient
 *    Une photocopie plate → mouvement rigide uniquement → h7 ≈ h8 ≈ 0
 *    Un écran fixe → H ≈ identité entre frames consécutives
 *
 * 2. COHÉRENCE TEMPORELLE DE H :
 *    Sur N frames : H doit évoluer PROGRESSIVEMENT (challenge = mouvement continu)
 *    Un document physique : série de H avec variation douce
 *    Un replay attack (vidéo d'un vrai doc) : H peut sauter brusquement entre segments
 *
 * 3. RATIO SCALE ENTRE FRAMES :
 *    MOVE_CLOSER : le scale de H doit augmenter progressivement
 *    TILT : le scale reste quasi-constant mais h7/h8 varient
 *    Cette cohérence confirme que le mouvement correspond au challenge demandé
 *
 * ═══════════════════════════════════════════════════════════════════════════════
 */
class PerspectiveEvolutionAnalyzer {

    companion object {
        private const val TAG = "PerspectiveEvolution"
        private const val MIN_MATCH_COUNT = 8   // minimum de points pour estimer H
        private const val RANSAC_THRESH  = 4.0  // seuil RANSAC (pixels)
        private const val HISTORY_SIZE   = 15   // frames dans l'historique H
    }

    // Historique des homographies estimées
    private val homographyHistory = ArrayDeque<HomographyFrame>(HISTORY_SIZE)

    // Frame de référence (baseline = HOLD_STEADY)
    private var referenceGray: Mat? = null
    private var referenceKeypoints: MatOfKeyPoint? = null
    private var referenceDescriptors: Mat? = null
    private var frameCounter = 0
    private var lastResult: PerspectiveResult? = null

    data class HomographyFrame(
        val timestamp: Long,
        val translation: FloatArray,   // [tx, ty] en pixels
        val rotation: Float,           // radians
        val scale: Float,              // facteur d'échelle (1.0 = inchangé)
        val perspectiveX: Float,       // h7 (distorsion perspective X)
        val perspectiveY: Float,       // h8 (distorsion perspective Y)
        val inlierRatio: Float,        // RANSAC inliers / total matches
        val matchCount: Int
    )

    data class PerspectiveResult(
        // Déformation perspective cumulée depuis la baseline
        val cumulativePerspectiveChange: Float,

        // Variation de l'échelle (pour MOVE_CLOSER)
        val scaleVariation: Float,

        // Continuité temporelle de H : est-ce que H évolue progressivement ?
        val temporalSmoothness: Float,   // [0..1] — 1 = très lisse

        // Y a-t-il eu un vrai changement de perspective cohérent avec le challenge ?
        val perspectiveChangeDetected: Boolean,

        // Score global [0..1]
        val perspectiveScore: Float,

        // La frame courante vs baseline
        val currentFrame: HomographyFrame?,

        // Diagnostique
        val matchCount: Int,
        val inlierRatio: Float
    )

    /**
     * Définit la frame de référence (appelé au début de HOLD_STEADY).
     */
    fun setReference(frame: Mat) {
        val gray = toGray(frame)
        referenceGray?.release()
        referenceKeypoints?.release()
        referenceDescriptors?.release()

        referenceGray = gray
        // On utilisera ORB (pas de licence) pour les features
        val (kp, desc) = extractORBFeatures(gray)
        referenceKeypoints = kp
        referenceDescriptors = desc
        homographyHistory.clear()
        Log.d(TAG, "Reference frame set. Features: ${kp.rows()}")
    }

    /**
     * Analyse la transformation géométrique entre la frame courante et la référence.
     *
     * @param frame     Frame BGR courante
     * @param expectedStep  Étape actuelle du challenge (pour valider la cohérence)
     */
    fun analyze(
        frame: Mat,
        expectedStep: com.authenticity.model.ChallengeStep? = null
    ): PerspectiveResult {
        frameCounter++
        if (frameCounter % 4 != 0 && lastResult != null) {
            return lastResult!!
        }

        val refDesc = referenceDescriptors
        val refKp   = referenceKeypoints
        if (refDesc == null || refKp == null || refDesc.empty()) {
            return emptyResult()
        }

        val gray = toGray(frame)
        val (currKp, currDesc) = extractORBFeatures(gray)
        gray.release()

        if (currDesc.empty() || currKp.rows() < MIN_MATCH_COUNT) {
            currKp.release(); currDesc.release()
            return emptyResult()
        }

        // ── Matching ORB via BruteForce-Hamming ──────────────────────────────
        val matcher = org.opencv.features2d.DescriptorMatcher.create(
            org.opencv.features2d.DescriptorMatcher.BRUTEFORCE_HAMMING
        )
        val allMatches = MatOfDMatch()
        matcher.match(refDesc, currDesc, allMatches)

        val matches = allMatches.toArray().toList()
        if (matches.size < MIN_MATCH_COUNT) {
            currKp.release(); currDesc.release()
            return emptyResult()
        }

        // Filtrer les bons matches (distance < 2 × min distance)
        val minDist = matches.minOf { it.distance }
        val goodMatches = matches.filter { it.distance <= max(2.5f * minDist, 30f) }

        if (goodMatches.size < MIN_MATCH_COUNT) {
            currKp.release(); currDesc.release()
            return emptyResult()
        }

        // ── Estimation homographie RANSAC ─────────────────────────────────────
        val refKpArr  = refKp.toArray()
        val currKpArr = currKp.toArray()

        val srcPoints = MatOfPoint2f()
        val dstPoints = MatOfPoint2f()
        srcPoints.fromArray(*goodMatches.map { refKpArr[it.queryIdx].pt }.toTypedArray())
        dstPoints.fromArray(*goodMatches.map { currKpArr[it.trainIdx].pt }.toTypedArray())

        val inlierMask = Mat()
        val H = Calib3d.findHomography(srcPoints, dstPoints, Calib3d.RANSAC, RANSAC_THRESH, inlierMask)

        if (H == null || H.empty()) {
            srcPoints.release(); dstPoints.release(); inlierMask.release()
            currKp.release(); currDesc.release()
            return emptyResult()
        }

        // ── Décomposition de H ────────────────────────────────────────────────
        val hFrame = decomposeHomography(H, goodMatches.size, inlierMask)
        homographyHistory.addLast(hFrame)
        if (homographyHistory.size > HISTORY_SIZE) homographyHistory.removeFirst()

        // ── Métriques dérivées ────────────────────────────────────────────────
        val cumPerspective = computeCumulativePerspective()
        val scaleVar       = computeScaleVariation()
        val smoothness     = computeTemporalSmoothness()
        val perspChanged   = cumPerspective > 0.003f  // seuil empirique

        // Score perspectif : récompense changement perspective + cohérence temporelle
        val perspScore = (
            (cumPerspective / 0.02f).coerceIn(0f, 1f) * 0.50f +
            smoothness * 0.30f +
            hFrame.inlierRatio * 0.20f
        ).coerceIn(0f, 1f)

        // Cleanup
        H.release()
        inlierMask.release()
        srcPoints.release()
        dstPoints.release()
        currKp.release()
        currDesc.release()
        allMatches.release()

        val result = PerspectiveResult(
            cumulativePerspectiveChange = cumPerspective,
            scaleVariation              = scaleVar,
            temporalSmoothness          = smoothness,
            perspectiveChangeDetected   = perspChanged,
            perspectiveScore            = perspScore,
            currentFrame                = hFrame,
            matchCount                  = goodMatches.size,
            inlierRatio                 = hFrame.inlierRatio
        )
        lastResult = result
        return result
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Décomposition de l'homographie
    // ─────────────────────────────────────────────────────────────────────────

    /**
     * Extrait translation, rotation, scale et termes de perspective depuis H.
     *
     * H = [[h1, h2, h3],
     *      [h4, h5, h6],
     *      [h7, h8, 1 ]]
     *
     * rotation ≈ atan2(h4, h1)
     * scale    ≈ sqrt(h1² + h4²)
     * perspective : h7, h8 (termes qui créent la déformation perspective)
     */
    private fun decomposeHomography(H: Mat, matchCount: Int, inlierMask: Mat): HomographyFrame {
        val h = Array(3) { i -> DoubleArray(3) { j -> H.get(i, j)[0] } }

        val h1 = h[0][0]; val h4 = h[1][0]
        val h2 = h[0][1]; val h5 = h[1][1]
        val h3 = h[0][2]; val h6 = h[1][2]
        val h7 = h[2][0]; val h8 = h[2][1]

        val rotation = atan2(h4, h1).toFloat()
        val scale    = sqrt(h1 * h1 + h4 * h4).toFloat()
        val tx       = h3.toFloat()
        val ty       = h6.toFloat()

        // Compter les inliers
        val inlierCount = (0 until inlierMask.rows()).count { inlierMask.get(it, 0)[0] != 0.0 }
        val inlierRatio = if (matchCount > 0) inlierCount.toFloat() / matchCount else 0f

        return HomographyFrame(
            timestamp    = System.currentTimeMillis(),
            translation  = floatArrayOf(tx, ty),
            rotation     = rotation,
            scale        = scale,
            perspectiveX = h7.toFloat(),
            perspectiveY = h8.toFloat(),
            inlierRatio  = inlierRatio,
            matchCount   = matchCount
        )
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Métriques temporelles
    // ─────────────────────────────────────────────────────────────────────────

    /**
     * Perspective cumulée = somme des |h7| + |h8| sur l'historique.
     * Mesure à quel point le document a été incliné depuis la baseline.
     */
    private fun computeCumulativePerspective(): Float {
        if (homographyHistory.isEmpty()) return 0f
        return homographyHistory.sumOf {
            (abs(it.perspectiveX) + abs(it.perspectiveY)).toDouble()
        }.toFloat() / homographyHistory.size
    }

    /**
     * Variation de l'échelle : utile pour MOVE_CLOSER.
     * Scale > 1 = document plus proche.
     */
    private fun computeScaleVariation(): Float {
        if (homographyHistory.size < 2) return 0f
        val scales = homographyHistory.map { it.scale }
        val first  = scales.first()
        val last   = scales.last()
        return abs(last - first)
    }

    /**
     * Lissé temporel de H : variation d entre frames consécutives doit être petite.
     *
     * smoothness = 1 - mean(|H_i - H_{i-1}|_frobenius) / threshold
     *
     * Un document physique tenu à la main → transitions douces → smoothness élevée.
     * Un replay vidéo → peut avoir des sauts → smoothness faible.
     */
    private fun computeTemporalSmoothness(): Float {
        if (homographyHistory.size < 3) return 0.5f

        val deltas = homographyHistory.zipWithNext { a, b ->
            // Différence entre frames consécutives sur les paramètres perspectifs
            val dPerspX = abs(b.perspectiveX - a.perspectiveX)
            val dPerspY = abs(b.perspectiveY - a.perspectiveY)
            val dRot    = abs(b.rotation - a.rotation)
            dPerspX + dPerspY + dRot * 0.5f
        }

        val meanDelta = deltas.average().toFloat()
        // Un delta moyen < 0.005 est très lisse, > 0.05 est brusque
        return (1f - (meanDelta / 0.05f)).coerceIn(0f, 1f)
    }

    // ─────────────────────────────────────────────────────────────────────────
    // ORB feature extraction
    // ─────────────────────────────────────────────────────────────────────────

    private fun extractORBFeatures(gray: Mat): Pair<MatOfKeyPoint, Mat> {
        val orb = org.opencv.features2d.ORB.create(150)
        val keypoints   = MatOfKeyPoint()
        val descriptors = Mat()
        orb.detectAndCompute(gray, Mat(), keypoints, descriptors)
        return Pair(keypoints, descriptors)
    }

    private fun toGray(frame: Mat): Mat {
        val gray = Mat()
        when (frame.channels()) {
            4 -> Imgproc.cvtColor(frame, gray, Imgproc.COLOR_BGRA2GRAY)
            3 -> Imgproc.cvtColor(frame, gray, Imgproc.COLOR_BGR2GRAY)
            else -> frame.copyTo(gray)
        }
        return gray
    }

    fun reset() {
        referenceGray?.release()
        referenceKeypoints?.release()
        referenceDescriptors?.release()
        referenceGray = null
        referenceKeypoints = null
        referenceDescriptors = null
        homographyHistory.clear()
        frameCounter = 0
        lastResult = null
    }

    private fun emptyResult() = PerspectiveResult(
        cumulativePerspectiveChange = 0f,
        scaleVariation              = 0f,
        temporalSmoothness          = 0f,
        perspectiveChangeDetected   = false,
        perspectiveScore            = 0f,
        currentFrame                = null,
        matchCount                  = 0,
        inlierRatio                 = 0f
    )
}
