package com.authenticity.detection

import android.util.Log
import org.opencv.core.*
import org.opencv.imgproc.Imgproc
import org.opencv.video.Video
import kotlin.math.*

/**
 * OpticalFlowAnalyzer
 *
 * ═══════════════════════════════════════════════════════════════════════════════
 * PRINCIPE MATHÉMATIQUE
 * ═══════════════════════════════════════════════════════════════════════════════
 *
 * L'optical flow mesure le déplacement apparent des pixels entre deux frames.
 *
 * Équation de base (contrainte de brightness constancy) :
 *   I(x, y, t) = I(x + dx, y + dy, t + dt)
 *   → Ix·u + Iy·v + It = 0   où u,v = vecteurs de flot, Ix/Iy = gradients spatiaux
 *
 * ── Lucas-Kanade (sparse) ────────────────────────────────────────────────────
 * Sur des points caractéristiques (coins Shi-Tomasi) :
 *   [u, v]ᵀ = (AᵀA)⁻¹ · Aᵀb   (moindres carrés dans une fenêtre locale)
 *   A = matrice des gradients, b = -It
 *
 * Usage ici : tracker les coins du document + les zones spéculaires séparément.
 * → Si les reflets se déplacent DIFFÉREMMENT des coins du document = document physique.
 *
 * ── Farneback (dense) ────────────────────────────────────────────────────────
 * Approximation polynomiale locale de l'intensité :
 *   f(x) ≈ xᵀAx + b·x + c
 * Le flot est estimé en minimisant la différence entre les approximations.
 *
 * Usage ici : champ de flot dense → décomposer mouvement global (translation/rotation)
 * vs mouvement résiduel (comportement unique des reflets hologramme).
 *
 * ── Clé de détection ────────────────────────────────────────────────────────
 * Document physique (CIN) :
 *   - Coins doc : mouvement cohérent (translation/rotation rigide)
 *   - Zones spéculaires : mouvement DIFFÉRENT → divergence élevée
 *   → reflowDivergence = |V_specular - V_doc| / |V_doc| > seuil
 *
 * Photocopie/photo :
 *   - Tous les points bougent pareil (surface rigide, pas de reflets indépendants)
 *   → reflowDivergence ≈ 0
 *
 * Écran :
 *   - Peu de variation de flot (écran fixe, lumière uniforme, pas de points saillants)
 *   → très peu de points trackés OU flot quasiment nul
 * ═══════════════════════════════════════════════════════════════════════════════
 */
class OpticalFlowAnalyzer {

    companion object {
        private const val TAG = "OpticalFlowAnalyzer"

        // Lucas-Kanade params
        private const val LK_WIN_SIZE = 15
        private const val LK_MAX_LEVEL = 3         // niveaux pyramide
        private const val LK_MAX_ITER = 20
        private const val LK_EPSILON = 0.03

        // Points Shi-Tomasi
        private const val MAX_CORNERS = 45
        private const val QUALITY_LEVEL = 0.01
        private const val MIN_DISTANCE = 8.0

        // Seuil de magnitude de flot minimum (pixels) pour considérer un vrai mouvement
        private const val MIN_FLOW_MAGNITUDE = 0.5f

        // Seuil de divergence reflets vs document → document physique
        const val DIVERGENCE_PHYSICAL_THRESHOLD = 0.20f
    }

    // ── Buffer de la frame précédente ─────────────────────────────────────────
    private var prevGray: Mat? = null
    private var prevDocCorners: MatOfPoint2f? = null
    private var prevSpecularPoints: MatOfPoint2f? = null
    private var frameCounter = 0
    private var lastFarnebackResult = FarnebackResult(
        translation = floatArrayOf(0f, 0f),
        rotation = 0f,
        residualStd = 0f
    )

    /**
     * Résultat complet de l'analyse optical flow pour une paire de frames
     */
    data class FlowResult(
        // ── Lucas-Kanade sparse ──────────────────────────────────────────────
        val docMotionVector: FloatArray,        // [vx, vy] mouvement moyen des coins doc
        val specularMotionVector: FloatArray,   // [vx, vy] mouvement moyen des reflets
        val flowDivergence: Float,              // différence relative reflets vs doc [0..1]
        val trackedDocPoints: Int,              // points de doc trackés avec succès
        val trackedSpecularPoints: Int,

        // ── Farneback dense ──────────────────────────────────────────────────
        val globalTranslation: FloatArray,      // [tx, ty] mouvement global dominant
        val rotationEstimate: Float,            // rotation approximée (radians)
        val residualFlowStd: Float,             // écart-type du flot résiduel (après soustraction mouvement global)

        // ── Scores dérivés ───────────────────────────────────────────────────
        val isRigidMotion: Boolean,             // mouvement du doc cohérent (rigide = attendu)
        val hasIndependentSpecularMotion: Boolean, // reflets bougent indépendamment du doc
        val flowConsistencyScore: Float,        // [0..1] cohérence globale du flot

        // ── État ─────────────────────────────────────────────────────────────
        val hasEnoughMotion: Boolean,           // assez de mouvement pour conclure
        val frameUsable: Boolean
    )

    /**
     * Analyse le flot optique entre la frame précédente et la frame courante.
     *
     * @param currentFrame  Frame BGR courante
     * @param docCorners    Coins du document (MatOfPoint2f, 4 points) — peut être null
     * @param specularMask  Masque binaire des zones spéculaires — peut être null
     */
    fun analyze(
        currentFrame: Mat,
        docCorners: List<Point>? = null,
        specularMask: Mat? = null
    ): FlowResult {
        frameCounter++

        val currentGray = Mat()
        when (currentFrame.channels()) {
            4 -> Imgproc.cvtColor(currentFrame, currentGray, Imgproc.COLOR_BGRA2GRAY)
            3 -> Imgproc.cvtColor(currentFrame, currentGray, Imgproc.COLOR_BGR2GRAY)
            else -> currentFrame.copyTo(currentGray)
        }

        val prev = prevGray
        if (prev == null || prev.empty()) {
            // Première frame : initialiser uniquement
            updateState(currentGray, docCorners, specularMask, currentFrame.width(), currentFrame.height())
            return emptyResult()
        }

        // ── 1. Lucas-Kanade sparse flow ───────────────────────────────────────
        val lkResult = computeLucasKanade(prev, currentGray, docCorners, specularMask)

        // ── 2. Farneback dense flow ───────────────────────────────────────────
        val farnebackResult = if (frameCounter % 5 == 0) {
            computeFarneback(prev, currentGray).also { lastFarnebackResult = it }
        } else {
            lastFarnebackResult
        }

        // ── 3. Cohérence rigide du document ──────────────────────────────────
        val isRigid = assessRigidMotion(farnebackResult.residualStd, farnebackResult.translation)

        // ── 4. Score de cohérence global ─────────────────────────────────────
        val consistencyScore = computeConsistencyScore(lkResult, farnebackResult, isRigid)

        // Mettre à jour l'état pour la prochaine frame
        updateState(currentGray, docCorners, specularMask, currentFrame.width(), currentFrame.height())

        return FlowResult(
            docMotionVector = lkResult.docVector,
            specularMotionVector = lkResult.specVector,
            flowDivergence = lkResult.divergence,
            trackedDocPoints = lkResult.docTracked,
            trackedSpecularPoints = lkResult.specTracked,
            globalTranslation = farnebackResult.translation,
            rotationEstimate = farnebackResult.rotation,
            residualFlowStd = farnebackResult.residualStd,
            isRigidMotion = isRigid,
            hasIndependentSpecularMotion = lkResult.divergence > DIVERGENCE_PHYSICAL_THRESHOLD,
            flowConsistencyScore = consistencyScore,
            hasEnoughMotion = lkResult.docMagnitude > MIN_FLOW_MAGNITUDE,
            frameUsable = lkResult.docTracked >= 4
        )
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Lucas-Kanade Sparse Flow
    // ─────────────────────────────────────────────────────────────────────────

    private data class LKResult(
        val docVector: FloatArray,
        val specVector: FloatArray,
        val divergence: Float,
        val docTracked: Int,
        val specTracked: Int,
        val docMagnitude: Float
    )

    private fun computeLucasKanade(
        prevGray: Mat,
        currGray: Mat,
        docCorners: List<Point>?,
        specularMask: Mat?
    ): LKResult {
        // ── Points à tracker sur le document ─────────────────────────────────
        val docPoints = extractDocumentTrackingPoints(prevGray, docCorners)

        // ── Points à tracker dans les zones spéculaires ───────────────────────
        val specPoints = extractSpecularTrackingPoints(prevGray, specularMask)

        val lkCriteria = TermCriteria(
            TermCriteria.EPS + TermCriteria.COUNT,
            LK_MAX_ITER,
            LK_EPSILON
        )

        var docVector = floatArrayOf(0f, 0f)
        var docMagnitude = 0f
        var docTracked = 0

        // Tracker les points du document
        if (!docPoints.empty() && docPoints.rows() > 0) {
            val nextDocPoints = MatOfPoint2f()
            val status = MatOfByte()
            val err = MatOfFloat()
            Video.calcOpticalFlowPyrLK(
                prevGray, currGray,
                docPoints, nextDocPoints,
                status, err,
                Size(LK_WIN_SIZE.toDouble(), LK_WIN_SIZE.toDouble()),
                LK_MAX_LEVEL,
                lkCriteria
            )

            val (vec, mag, count) = computeMeanFlow(docPoints, nextDocPoints, status)
            docVector = vec
            docMagnitude = mag
            docTracked = count

            nextDocPoints.release()
            status.release()
            err.release()
        }

        var specVector = floatArrayOf(0f, 0f)
        var specTracked = 0

        // Tracker les points spéculaires
        if (!specPoints.empty() && specPoints.rows() > 0) {
            val nextSpecPoints = MatOfPoint2f()
            val status = MatOfByte()
            val err = MatOfFloat()
            Video.calcOpticalFlowPyrLK(
                prevGray, currGray,
                specPoints, nextSpecPoints,
                status, err,
                Size(LK_WIN_SIZE.toDouble(), LK_WIN_SIZE.toDouble()),
                LK_MAX_LEVEL,
                lkCriteria
            )

            val (vec, _, count) = computeMeanFlow(specPoints, nextSpecPoints, status)
            specVector = vec
            specTracked = count

            nextSpecPoints.release()
            status.release()
            err.release()
        }

        // ── Calcul de la divergence reflets vs document ───────────────────────
        // divergence = ||V_spec - V_doc|| / max(||V_doc||, ε)
        val divergence = if (docTracked >= 3 && specTracked >= 2) {
            val diffX = specVector[0] - docVector[0]
            val diffY = specVector[1] - docVector[1]
            val diffMag = sqrt(diffX * diffX + diffY * diffY)
            val docMag = sqrt(docVector[0].pow(2) + docVector[1].pow(2))
            val div = diffMag / max(docMag, 0.5f)
            div.coerceIn(0f, 2f) / 2f  // normaliser à [0..1]
        } else 0f

        docPoints.release()
        specPoints.release()

        return LKResult(docVector, specVector, divergence, docTracked, specTracked, docMagnitude)
    }

    /**
     * Extrait les points de tracking sur le document.
     * Utilise les coins du document si disponibles, sinon détection Shi-Tomasi dans la ROI.
     */
    private fun extractDocumentTrackingPoints(gray: Mat, docCorners: List<Point>?): MatOfPoint2f {
        val points = MatOfPoint2f()

        if (docCorners != null && docCorners.size == 4) {
            // Shi-Tomasi dans le bounding rect du document
            val xs = docCorners.map { it.x }
            val ys = docCorners.map { it.y }
            val margin = 10
            val x = (xs.min() + margin).coerceAtLeast(0.0).toInt()
            val y = (ys.min() + margin).coerceAtLeast(0.0).toInt()
            val w = ((xs.max() - xs.min()) - margin * 2).coerceAtLeast(1.0).toInt()
            val h = ((ys.max() - ys.min()) - margin * 2).coerceAtLeast(1.0).toInt()

            if (x + w <= gray.cols() && y + h <= gray.rows() && w > 0 && h > 0) {
                val roi = Mat(gray, Rect(x, y, w, h))
                val roiPoints = MatOfPoint()
                Imgproc.goodFeaturesToTrack(
                    roi, roiPoints,
                    MAX_CORNERS, QUALITY_LEVEL, MIN_DISTANCE.toDouble()
                )
                // Translater les coordonnées de la ROI vers l'image complète
                val arr = roiPoints.toArray()
                if (arr.isNotEmpty()) {
                    val translated = arr.map { Point(it.x + x, it.y + y) }.toTypedArray()
                    points.fromArray(*translated)
                }
                roi.release()
                roiPoints.release()
            }
        } else {
            // Shi-Tomasi sur toute l'image
            val cornersDetected = MatOfPoint()
            Imgproc.goodFeaturesToTrack(gray, cornersDetected, MAX_CORNERS, QUALITY_LEVEL, MIN_DISTANCE.toDouble())
            if (!cornersDetected.empty()) {
                cornersDetected.convertTo(points, CvType.CV_32F)
            }
            cornersDetected.release()
        }

        return points
    }

    /**
     * Extrait les points de tracking dans les zones spéculaires.
     */
    private fun extractSpecularTrackingPoints(gray: Mat, specularMask: Mat?): MatOfPoint2f {
        val points = MatOfPoint2f()
        if (specularMask == null || specularMask.empty()) return points

        // Shi-Tomasi dans le masque spéculaire uniquement
        val maskedGray = Mat()
        // Convertir le masque en 8U si nécessaire
        val mask8U = Mat()
        specularMask.convertTo(mask8U, CvType.CV_8U)

        val cornersDetected = MatOfPoint()
        Imgproc.goodFeaturesToTrack(
            gray, cornersDetected,
            30,            // moins de points (zones spéculaires = petites régions)
            QUALITY_LEVEL,
            MIN_DISTANCE.toDouble(),
            mask8U         // contraindre aux zones brillantes
        )
        if (!cornersDetected.empty()) {
            cornersDetected.convertTo(points, CvType.CV_32F)
        }

        maskedGray.release()
        mask8U.release()
        cornersDetected.release()

        return points
    }

    /**
     * Calcule le vecteur de flot moyen parmi les points trackés avec succès.
     * @return Triple(vector[vx,vy], magnitude, count)
     */
    private fun computeMeanFlow(
        prev: MatOfPoint2f,
        next: MatOfPoint2f,
        status: MatOfByte
    ): Triple<FloatArray, Float, Int> {
        val prevArr = prev.toArray()
        val nextArr = next.toArray()
        val statusArr = status.toArray()

        var sumX = 0f
        var sumY = 0f
        var count = 0

        for (i in prevArr.indices) {
            if (i < statusArr.size && statusArr[i].toInt() == 1) {
                sumX += (nextArr[i].x - prevArr[i].x).toFloat()
                sumY += (nextArr[i].y - prevArr[i].y).toFloat()
                count++
            }
        }

        if (count == 0) return Triple(floatArrayOf(0f, 0f), 0f, 0)

        val vx = sumX / count
        val vy = sumY / count
        val mag = sqrt(vx * vx + vy * vy)

        return Triple(floatArrayOf(vx, vy), mag, count)
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Farneback Dense Flow
    // ─────────────────────────────────────────────────────────────────────────

    private data class FarnebackResult(
        val translation: FloatArray,  // [tx, ty]
        val rotation: Float,          // radians
        val residualStd: Float        // écart-type du flot résiduel
    )

    private fun computeFarneback(prevGray: Mat, currGray: Mat): FarnebackResult {
        // Réduire la résolution pour la performance (Farneback est dense = coûteux)
        val scale = 0.4
        val prevSmall = Mat()
        val currSmall = Mat()
        Imgproc.resize(prevGray, prevSmall, Size(0.0, 0.0), scale, scale)
        Imgproc.resize(currGray, currSmall, Size(0.0, 0.0), scale, scale)

        val flow = Mat()
        Video.calcOpticalFlowFarneback(
            prevSmall, currSmall, flow,
            0.5,   // pyr_scale
            2,     // levels
            11,    // winsize (fenêtre de lissage)
            2,     // iterations
            5,     // poly_n (voisinage polynôme)
            1.0,   // poly_sigma
            0      // flags
        )

        // Extraire les canaux fx, fy
        val channels = mutableListOf<Mat>()
        Core.split(flow, channels)
        val fx = channels[0]  // composante x du flot
        val fy = channels[1]  // composante y du flot

        // ── Mouvement global (médiane des vecteurs) ───────────────────────────
        val meanFlow = Core.mean(flow)
        val tx = (meanFlow.`val`[0] / scale).toFloat()  // remettre à l'échelle originale
        val ty = (meanFlow.`val`[1] / scale).toFloat()

        // ── Estimation de la rotation ─────────────────────────────────────────
        // Méthode simplifiée : curl du champ de flot
        // curl ≈ ∂fy/∂x - ∂fx/∂y
        val dfydx = Mat()
        val dfxdy = Mat()
        Imgproc.Sobel(fy, dfydx, CvType.CV_32F, 1, 0)
        Imgproc.Sobel(fx, dfxdy, CvType.CV_32F, 0, 1)
        val curl = Mat()
        Core.subtract(dfydx, dfxdy, curl)
        val curlMean = Core.mean(curl)
        val rotation = curlMean.`val`[0].toFloat() * 0.01f  // facteur d'échelle empirique

        // ── Flot résiduel (après soustraction du mouvement global) ────────────
        // residual = flow - [tx, ty]
        // std(residual) = mesure de combien le flot est non-uniforme localement
        val residualX = Mat()
        val residualY = Mat()
        Core.subtract(fx, Scalar(meanFlow.`val`[0]), residualX)
        Core.subtract(fy, Scalar(meanFlow.`val`[1]), residualY)

        val stdX = MatOfDouble()
        val stdY = MatOfDouble()
        val meanX = MatOfDouble()
        val meanY = MatOfDouble()
        Core.meanStdDev(residualX, meanX, stdX)
        Core.meanStdDev(residualY, meanY, stdY)

        val residualStd = ((stdX.get(0, 0)[0] + stdY.get(0, 0)[0]) / 2f).toFloat()

        // Cleanup
        flow.release()
        fx.release()
        fy.release()
        dfydx.release()
        dfxdy.release()
        curl.release()
        residualX.release()
        residualY.release()
        prevSmall.release()
        currSmall.release()
        stdX.release()
        stdY.release()
        meanX.release()
        meanY.release()
        channels.forEach { it.release() }

        return FarnebackResult(floatArrayOf(tx, ty), rotation, residualStd)
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Analyse de la cohérence du mouvement
    // ─────────────────────────────────────────────────────────────────────────

    /**
     * Un document physique tenu à la main bouge de façon rigide (translation + rotation légère).
     * Le flot résiduel d'un mouvement rigide est faible.
     * Un écran posé sur une table a un flot résiduel très faible mais pas de mouvement global.
     */
    private fun assessRigidMotion(residualStd: Float, translation: FloatArray): Boolean {
        val translationMag = sqrt(translation[0].pow(2) + translation[1].pow(2))
        // Mouvement rigide = mouvement global présent + résiduel faible
        return translationMag > 0.3f && residualStd < 3.0f
    }

    /**
     * Score de cohérence global [0..1] — élevé = comportement cohérent avec un doc physique.
     */
    private fun computeConsistencyScore(
        lk: LKResult,
        fb: FarnebackResult,
        isRigid: Boolean
    ): Float {
        // Composante 1 : divergence des reflets (physique = divergence haute)
        val divergenceScore = lk.divergence.coerceIn(0f, 1f)

        // Composante 2 : mouvement rigide du document
        val rigidScore = if (isRigid) 0.8f else 0.2f

        // Composante 3 : nombre de points trackés (trop peu = surface plate / pas de texture)
        val trackingScore = (lk.docTracked / MAX_CORNERS.toFloat()).coerceIn(0f, 1f)

        // Composante 4 : flot résiduel (faible = mouvement cohérent)
        val residualScore = (1f - (fb.residualStd / 5f)).coerceIn(0f, 1f)

        return (divergenceScore * 0.35f +
                rigidScore * 0.25f +
                trackingScore * 0.20f +
                residualScore * 0.20f).coerceIn(0f, 1f)
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Gestion de l'état inter-frames
    // ─────────────────────────────────────────────────────────────────────────

    private fun updateState(
        gray: Mat,
        docCorners: List<Point>?,
        specularMask: Mat?,
        width: Int,
        height: Int
    ) {
        prevGray?.release()
        prevGray = gray.clone()
    }

    fun reset() {
        prevGray?.release()
        prevGray = null
        prevDocCorners?.release()
        prevDocCorners = null
        prevSpecularPoints?.release()
        prevSpecularPoints = null
        frameCounter = 0
        lastFarnebackResult = FarnebackResult(
            translation = floatArrayOf(0f, 0f),
            rotation = 0f,
            residualStd = 0f
        )
        Log.d(TAG, "OpticalFlowAnalyzer reset")
    }

    private fun emptyResult() = FlowResult(
        docMotionVector = floatArrayOf(0f, 0f),
        specularMotionVector = floatArrayOf(0f, 0f),
        flowDivergence = 0f,
        trackedDocPoints = 0,
        trackedSpecularPoints = 0,
        globalTranslation = floatArrayOf(0f, 0f),
        rotationEstimate = 0f,
        residualFlowStd = 0f,
        isRigidMotion = false,
        hasIndependentSpecularMotion = false,
        flowConsistencyScore = 0f,
        hasEnoughMotion = false,
        frameUsable = false
    )
}
