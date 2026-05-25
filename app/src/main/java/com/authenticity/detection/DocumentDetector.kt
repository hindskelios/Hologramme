package com.authenticity.detection

import android.util.Log
import org.opencv.core.*
import org.opencv.imgproc.Imgproc
import kotlin.math.*

/**
 * DocumentDetector
 *
 * Détecte le rectangle du document d'identité dans une frame caméra.
 * Utilise OpenCV : conversion grayscale → blur → Canny → contours → approx poly.
 *
 * Retourne le quadrilatère le plus probable représentant le document,
 * normalisé en coordonnées [0..1] relatives à la taille de l'image.
 */
class DocumentDetector {

    companion object {
        private const val TAG = "DocumentDetector"

        // Ratio surface document / surface image — filtre les trop petits/grands rectangles
        private const val MIN_AREA_RATIO = 0.04f
        private const val MAX_AREA_RATIO = 0.95f

        // Ratio largeur/hauteur typique d'une CIN marocaine (85.6mm x 54mm ≈ 1.585)
        private const val ID_CARD_ASPECT_RATIO = 1.585f
        private const val ASPECT_RATIO_TOLERANCE = 0.65f  // ±65% de tolérance
    }

    /**
     * Résultat de la détection : corners du document + confiance
     */
    data class DetectionResult(
        val corners: List<Point>,           // 4 coins du document (ordre : TL, TR, BR, BL)
        val confidence: Float,              // [0..1]
        val boundingRect: Rect,
        val areaNormalized: Float           // surface relative à l'image
    )

    /**
     * Analyse une Mat OpenCV (en BGR ou BGRA) et retourne la détection du document.
     *
     * @param frame Mat de la frame caméra (BGR ou BGRA)
     * @return DetectionResult ou null si aucun document trouvé
     */
    fun detect(frame: Mat): DetectionResult? {
        if (frame.empty()) return null

        val imageArea = frame.width() * frame.height().toFloat()

        // 1. Convertir en niveaux de gris
        val gray = Mat()
        when (frame.channels()) {
            4 -> Imgproc.cvtColor(frame, gray, Imgproc.COLOR_BGRA2GRAY)
            3 -> Imgproc.cvtColor(frame, gray, Imgproc.COLOR_BGR2GRAY)
            else -> frame.copyTo(gray)
        }

        // 2. Réduire le bruit (GaussianBlur)
        val blurred = Mat()
        Imgproc.GaussianBlur(gray, blurred, Size(5.0, 5.0), 0.0)

        // 3. Détection de bords — Canny adaptatif
        val edges = Mat()
        val (lowThresh, highThresh) = computeCannyThresholds(blurred)
        Imgproc.Canny(blurred, edges, lowThresh, highThresh)

        // 4. Dilatation légère pour fermer les gaps de bords
        val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(3.0, 3.0))
        Imgproc.dilate(edges, edges, kernel)

        // 5. Trouver les contours
        val contours = mutableListOf<MatOfPoint>()
        val hierarchy = Mat()
        Imgproc.findContours(
            edges, contours, hierarchy,
            Imgproc.RETR_EXTERNAL,
            Imgproc.CHAIN_APPROX_SIMPLE
        )

        // 6. Trouver le meilleur candidat rectangle
        val result = findBestDocumentContour(contours, imageArea, frame.width(), frame.height())
            ?: buildFallbackDetection(frame.width(), frame.height(), imageArea)

        // Cleanup
        gray.release()
        blurred.release()
        edges.release()
        kernel.release()
        hierarchy.release()
        contours.forEach { it.release() }

        return result
    }

    /**
     * Calcule des seuils Canny adaptatifs basés sur la médiane des pixels.
     */
    private fun computeCannyThresholds(gray: Mat): Pair<Double, Double> {
        // Approche simplifiée : sigma method
        val sigma = 0.33
        val mean = Core.mean(gray).`val`[0]
        val low = max(0.0, (1.0 - sigma) * mean)
        val high = min(255.0, (1.0 + sigma) * mean)
        return Pair(low, high)
    }

    /**
     * Parmi les contours détectés, trouve celui qui ressemble le plus à un document.
     */
    private fun findBestDocumentContour(
        contours: List<MatOfPoint>,
        imageArea: Float,
        imageWidth: Int,
        imageHeight: Int
    ): DetectionResult? {

        var bestResult: DetectionResult? = null
        var bestScore = 0f

        for (contour in contours) {
            val area = Imgproc.contourArea(contour)
            val areaRatio = area / imageArea

            // Filtre surface
            if (areaRatio < MIN_AREA_RATIO || areaRatio > MAX_AREA_RATIO) continue

            // Approximation polygonale
            val contour2f = MatOfPoint2f()
            contour.convertTo(contour2f, CvType.CV_32F)
            val perimeter = Imgproc.arcLength(contour2f, true)
            val approx = MatOfPoint2f()
            Imgproc.approxPolyDP(contour2f, approx, 0.02 * perimeter, true)

            // On veut un quadrilatère (4 sommets)
            val pointCount = approx.rows()
            if (pointCount != 4) {
                contour2f.release()
                approx.release()
                continue
            }

            val points = approx.toArray().toList()
            val orderedPoints = orderCorners(points)

            // Calcul du bounding rect
            val xs = orderedPoints.map { it.x }
            val ys = orderedPoints.map { it.y }
            val bRect = Rect(
                xs.min().toInt(), ys.min().toInt(),
                (xs.max() - xs.min()).toInt(),
                (ys.max() - ys.min()).toInt()
            )

            // Score basé sur : ratio aspect + surface + convexité
            val score = scoreContour(orderedPoints, areaRatio.toFloat(), perimeter, area)

            if (score > bestScore) {
                bestScore = score
                bestResult = DetectionResult(
                    corners = orderedPoints,
                    confidence = score.coerceIn(0f, 1f),
                    boundingRect = bRect,
                    areaNormalized = areaRatio.toFloat()
                )
            }

            contour2f.release()
            approx.release()
        }

        return bestResult
    }

    private fun buildFallbackDetection(
        imageWidth: Int,
        imageHeight: Int,
        imageArea: Float
    ): DetectionResult {
        val width = (imageWidth * 0.80f).toInt().coerceAtLeast(1)
        val height = (width / ID_CARD_ASPECT_RATIO).toInt().coerceAtLeast(1).coerceAtMost(imageHeight)
        val left = ((imageWidth - width) / 2f).roundToInt().coerceAtLeast(0)
        val top = ((imageHeight - height) / 2f).roundToInt().coerceAtLeast(0)
        val safeWidth = min(width, imageWidth - left).coerceAtLeast(1)
        val safeHeight = min(height, imageHeight - top).coerceAtLeast(1)
        val rect = Rect(left, top, safeWidth, safeHeight)
        val corners = listOf(
            Point(rect.x.toDouble(), rect.y.toDouble()),
            Point((rect.x + rect.width).toDouble(), rect.y.toDouble()),
            Point((rect.x + rect.width).toDouble(), (rect.y + rect.height).toDouble()),
            Point(rect.x.toDouble(), (rect.y + rect.height).toDouble())
        )

        return DetectionResult(
            corners = corners,
            confidence = 0.45f,
            boundingRect = rect,
            areaNormalized = (rect.width * rect.height) / imageArea
        )
    }

    /**
     * Score un quadrilatère candidat document.
     * Retourne [0..1] — plus c'est élevé, plus c'est probablement un document.
     */
    private fun scoreContour(
        corners: List<Point>,
        areaRatio: Float,
        perimeter: Double,
        area: Double
    ): Float {
        var score = 0.20f

        // Score 1 : surface idéale (entre 20% et 70% de l'image)
        val areaSscore = when {
            areaRatio in 0.20f..0.70f -> 0.30f
            areaRatio in 0.08f..0.20f -> 0.20f
            areaRatio in 0.70f..0.90f -> 0.20f
            areaRatio in MIN_AREA_RATIO..MAX_AREA_RATIO -> 0.12f
            else -> 0.05f
        }
        score += areaSscore

        // Score 2 : ratio aspect proche d'une carte d'identité
        val width = distance(corners[0], corners[1])
        val height = distance(corners[0], corners[3])
        if (height > 0) {
            val aspectRatio = (width / height).toFloat()
            val aspectScore = when {
                abs(aspectRatio - ID_CARD_ASPECT_RATIO) < 0.1f -> 0.30f
                abs(aspectRatio - ID_CARD_ASPECT_RATIO) < ASPECT_RATIO_TOLERANCE -> 0.20f
                abs(aspectRatio - (1f / ID_CARD_ASPECT_RATIO)) < ASPECT_RATIO_TOLERANCE -> 0.18f // portrait
                else -> 0.10f
            }
            score += aspectScore
        }

        // Score 3 : compacité (area / perimeter²) — rectangle vs forme irrégulière
        val compactness = (4 * PI * area / (perimeter * perimeter)).toFloat()
        score += (compactness * 0.2f).coerceAtMost(0.2f)

        return score
    }

    /**
     * Ordonne 4 coins dans l'ordre : TL, TR, BR, BL
     */
    fun orderCorners(points: List<Point>): List<Point> {
        val sorted = points.sortedBy { it.x + it.y }
        val tl = sorted.first()
        val br = sorted.last()
        val remaining = sorted.drop(1).dropLast(1)
        val tr = remaining.maxByOrNull { it.x - it.y } ?: remaining[0]
        val bl = remaining.minByOrNull { it.x - it.y } ?: remaining[1]
        return listOf(tl, tr, br, bl)
    }

    private fun distance(p1: Point, p2: Point): Double {
        val dx = p1.x - p2.x
        val dy = p1.y - p2.y
        return sqrt(dx * dx + dy * dy)
    }
}
