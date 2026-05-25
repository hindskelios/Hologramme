package com.authenticity.detection

import com.authenticity.model.HologramRegion
import org.opencv.core.*
import org.opencv.imgproc.Imgproc
import kotlin.math.*

/**
 * ReflectionAnalyzer
 *
 * Analyse les reflets spéculaires dans la zone document entre frames successives.
 *
 * Principe :
 * - Un document physique (CIN/CINE) a un hologramme et un plastique brillant.
 * - Quand on incline le document, les reflets bougent DIFFÉREMMENT du mouvement global.
 * - Une photo/photocopie = reflets statiques ou absents (surface mate).
 * - Un écran = lumière très uniforme, pas de reflets naturels, ou reflet rectangulaire fixe.
 *
 * Métriques calculées :
 * 1. specularRegionCount : nombre de zones brillantes détectées
 * 2. specularIntensity   : intensité moyenne des zones spéculaires
 * 3. specularMotionDelta : différence entre mouvement reflets et mouvement doc
 * 4. lightUniformity     : uniformité lumineuse (score écran)
 */
class ReflectionAnalyzer {

    companion object {
        // Seuil de brillance pour considérer un pixel comme spéculaire
        private const val SPECULAR_THRESHOLD = 200

        // Taille minimale d'une région spéculaire (en pixels)
        private const val MIN_SPECULAR_AREA = 20

        // Taille du bloc pour l'analyse de texture locale
        private const val TEXTURE_BLOCK_SIZE = 16
    }

    /**
     * Résultat de l'analyse de reflets sur une frame
     */
    data class ReflectionResult(
        val specularRegionCount: Int,
        val specularIntensity: Float,
        val specularCentroid: Pair<Float, Float>,   // centre de masse des reflets
        val lightUniformityScore: Float,             // [0..1] — 1 = très uniforme (écran)
        val textureRichnessScore: Float,             // [0..1] — 1 = texture riche (physique)
        val specularMask: Mat?,                       // masque binaire des zones spéculaires
        val hologramRegions: List<HologramRegion>
    )

    /**
     * Analyse les reflets dans la zone du document.
     *
     * @param frame     Frame BGR ou BGRA complète
     * @param docRect   Bounding rect du document (peut être null → analyse toute l'image)
     */
    fun analyzeReflections(frame: Mat, docRect: Rect? = null): ReflectionResult {
        // Extraire la ROI document
        val roiIsSubmat = docRect != null && isValidRect(docRect, frame)
        val roi = if (roiIsSubmat) {
            Mat(frame, docRect)
        } else {
            frame
        }

        // Convertir en HSV pour isoler la brillance (canal V)
        val hsv = Mat()
        val bgrRoi = Mat()
        when (roi.channels()) {
            4 -> Imgproc.cvtColor(roi, bgrRoi, Imgproc.COLOR_BGRA2BGR)
            else -> roi.copyTo(bgrRoi)
        }
        Imgproc.cvtColor(bgrRoi, hsv, Imgproc.COLOR_BGR2HSV)

        // Extraire le canal Value (luminosité)
        val channels = mutableListOf<Mat>()
        Core.split(hsv, channels)
        val saturationChannel = channels[1]  // S channel
        val valueChannel = channels[2]  // V channel

        // 1. Créer le masque spéculaire (pixels très brillants)
        val specularMask = Mat()
        Imgproc.threshold(valueChannel, specularMask, SPECULAR_THRESHOLD.toDouble(), 255.0, Imgproc.THRESH_BINARY)

        // 1b. Détection complémentaire HSV :
        // - V > 180 et S < 90
        // - ou V > 220
        val brightMask = Mat()
        val lowSaturationMask = Mat()
        val hsvSpecularMask = Mat()
        val veryBrightMask = Mat()
        val fusedSpecularMask = Mat()

        Imgproc.threshold(valueChannel, brightMask, 180.0, 255.0, Imgproc.THRESH_BINARY)
        Imgproc.threshold(saturationChannel, lowSaturationMask, 90.0, 255.0, Imgproc.THRESH_BINARY_INV)
        Core.bitwise_and(brightMask, lowSaturationMask, hsvSpecularMask)
        Imgproc.threshold(valueChannel, veryBrightMask, 220.0, 255.0, Imgproc.THRESH_BINARY)
        Core.bitwise_or(hsvSpecularMask, veryBrightMask, fusedSpecularMask)
        Core.bitwise_or(specularMask, fusedSpecularMask, specularMask)

        // Morphologie pour nettoyer le masque (enlever le bruit)
        val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(5.0, 5.0))
        Imgproc.morphologyEx(specularMask, specularMask, Imgproc.MORPH_CLOSE, kernel)
        Imgproc.morphologyEx(specularMask, specularMask, Imgproc.MORPH_OPEN, kernel)

        // 2. Compter les régions spéculaires
        val labeledMask = Mat()
        val stats = Mat()
        val centroids = Mat()
        val numLabels = Imgproc.connectedComponentsWithStats(specularMask, labeledMask, stats, centroids)

        var validRegionCount = 0
        var centroidX = 0f
        var centroidY = 0f
        val hologramRegions = mutableListOf<HologramRegion>()
        val roiWidth = valueChannel.cols().coerceAtLeast(1).toFloat()
        val roiHeight = valueChannel.rows().coerceAtLeast(1).toFloat()

        for (i in 1 until numLabels) {  // 0 = background
            val area = stats.get(i, Imgproc.CC_STAT_AREA)[0].toInt()
            if (area >= MIN_SPECULAR_AREA) {
                validRegionCount++
                val cx = centroids.get(i, 0)[0].toFloat()
                val cy = centroids.get(i, 1)[0].toFloat()
                centroidX += cx
                centroidY += cy

                val left = stats.get(i, Imgproc.CC_STAT_LEFT)[0].toInt()
                val top = stats.get(i, Imgproc.CC_STAT_TOP)[0].toInt()
                val width = stats.get(i, Imgproc.CC_STAT_WIDTH)[0].toInt()
                val height = stats.get(i, Imgproc.CC_STAT_HEIGHT)[0].toInt()
                if (width > 0 && height > 0 && left >= 0 && top >= 0 &&
                    left + width <= valueChannel.cols() && top + height <= valueChannel.rows()
                ) {
                    val regionRect = Rect(left, top, width, height)
                    val regionValue = Mat(valueChannel, regionRect)
                    val intensity = (Core.mean(regionValue).`val`[0].toFloat() / 255f).coerceIn(0f, 1f)
                    regionValue.release()

                    hologramRegions += HologramRegion(
                        x = (left / roiWidth).coerceIn(0f, 1f),
                        y = (top / roiHeight).coerceIn(0f, 1f),
                        width = (width / roiWidth).coerceIn(0f, 1f),
                        height = (height / roiHeight).coerceIn(0f, 1f),
                        intensity = intensity
                    )
                }
            }
        }

        if (validRegionCount > 0) {
            centroidX /= validRegionCount
            centroidY /= validRegionCount
        }

        // 3. Intensité moyenne des pixels spéculaires
        val specularMean = Core.mean(valueChannel, specularMask)
        val specularIntensity = specularMean.`val`[0].toFloat()

        // 4. Score d'uniformité lumineuse (contre les écrans)
        val lightUniformity = computeLightUniformity(valueChannel)

        // 5. Score de richesse de texture (contre les photocopies)
        val textureRichness = computeTextureRichness(valueChannel)

        val specularMaskResult = specularMask.clone()

        // Cleanup
        hsv.release()
        bgrRoi.release()
        brightMask.release()
        lowSaturationMask.release()
        hsvSpecularMask.release()
        veryBrightMask.release()
        fusedSpecularMask.release()
        kernel.release()
        labeledMask.release()
        stats.release()
        centroids.release()
        specularMask.release()
        channels.forEach { it.release() }
        if (roiIsSubmat) roi.release()

        return ReflectionResult(
            specularRegionCount = validRegionCount,
            specularIntensity = specularIntensity,
            specularCentroid = Pair(centroidX, centroidY),
            lightUniformityScore = lightUniformity,
            textureRichnessScore = textureRichness,
            specularMask = specularMaskResult,
            hologramRegions = hologramRegions
                .sortedByDescending { (it.width * it.height) * it.intensity }
                .take(6)
        )
    }

    /**
     * Compare deux résultats de reflets successifs pour mesurer le dynamisme des reflets.
     *
     * Un document physique : les reflets bougent (centroïde change) quand le doc est incliné.
     * Une photo/écran : les reflets ne changent pas ou changent de façon uniforme.
     *
     * @return delta normalisé [0..1] — élevé = reflets dynamiques (bon signe)
     */
    fun computeSpecularDynamism(
        prev: ReflectionResult,
        curr: ReflectionResult,
        imageWidth: Float,
        imageHeight: Float
    ): Float {
        if (prev.specularRegionCount == 0 && curr.specularRegionCount == 0) return 0f
        if (curr.specularRegionCount == 0) return 0f

        val dx = curr.specularCentroid.first - prev.specularCentroid.first
        val dy = curr.specularCentroid.second - prev.specularCentroid.second
        val centroidDelta = sqrt(dx * dx + dy * dy)

        val diagonal = sqrt(imageWidth * imageWidth + imageHeight * imageHeight)
        val normalizedDelta = (centroidDelta / diagonal).coerceIn(0f, 0.4f)

        val intensityDelta = (abs(curr.specularIntensity - prev.specularIntensity) / 255f).coerceIn(0f, 0.4f)
        if (intensityDelta < 0.03f && normalizedDelta < 0.015f) return 0f

        val centroidScore = (normalizedDelta / 0.08f).coerceIn(0f, 1f)
        val intensityScore = (intensityDelta / 0.18f).coerceIn(0f, 1f)
        val regionScore = (curr.specularRegionCount / 3f).coerceIn(0f, 1f)

        val score = (
            centroidScore * 0.35f +
                intensityScore * 0.35f +
                regionScore * 0.30f
            ).coerceIn(0f, 1f)

        if (curr.specularRegionCount == 1) return score.coerceAtMost(0.45f)

        return score
    }

    /**
     * Calcule le score d'uniformité lumineuse.
     * Un écran émet une lumière très uniforme → faible variance locale → score élevé.
     * Un document physique a des variations locales → score faible.
     *
     * @return [0..1] — 1 = très uniforme (suspect écran)
     */
    private fun computeLightUniformity(valueChannel: Mat): Float {
        val mean = MatOfDouble()
        val stddev = MatOfDouble()
        Core.meanStdDev(valueChannel, mean, stddev)

        val globalStdDev = stddev.get(0, 0)[0].toFloat()
        val globalMean = mean.get(0, 0)[0].toFloat()

        // Coefficient de variation normalisé (CV)
        val cv = if (globalMean > 0) globalStdDev / globalMean else 0f

        // Faible CV → uniforme → suspect
        // Un CV < 0.15 est très uniforme (écran), CV > 0.30 est varié (document physique)
        val uniformityScore = (1f - (cv / 0.40f)).coerceIn(0f, 1f)

        mean.release()
        stddev.release()

        return uniformityScore
    }

    /**
     * Calcule le score de richesse de texture par analyse de variance locale.
     * Une photocopie/photo a une texture plate → faible variance locale.
     * Un document physique a du relief, hologramme, micro-impressions → variance élevée.
     *
     * @return [0..1] — 1 = texture riche (physique probable)
     */
    private fun computeTextureRichness(valueChannel: Mat): Float {
        val rows = valueChannel.rows()
        val cols = valueChannel.cols()

        if (rows < TEXTURE_BLOCK_SIZE * 2 || cols < TEXTURE_BLOCK_SIZE * 2) return 0.5f

        var localVarianceSum = 0f
        var blockCount = 0

        var y = 0
        while (y + TEXTURE_BLOCK_SIZE < rows) {
            var x = 0
            while (x + TEXTURE_BLOCK_SIZE < cols) {
                val block = Mat(valueChannel, Rect(x, y, TEXTURE_BLOCK_SIZE, TEXTURE_BLOCK_SIZE))
                val mean = MatOfDouble()
                val stddev = MatOfDouble()
                Core.meanStdDev(block, mean, stddev)
                localVarianceSum += stddev.get(0, 0)[0].toFloat()
                blockCount++
                block.release()
                mean.release()
                stddev.release()
                x += TEXTURE_BLOCK_SIZE
            }
            y += TEXTURE_BLOCK_SIZE
        }

        if (blockCount == 0) return 0.5f

        val avgLocalVariance = localVarianceSum / blockCount
        // Normaliser — une variance locale > 30 est considérée riche
        return (avgLocalVariance / 40f).coerceIn(0f, 1f)
    }

    private fun isValidRect(rect: Rect, frame: Mat): Boolean {
        return rect.x >= 0 && rect.y >= 0 &&
                rect.x + rect.width <= frame.width() &&
                rect.y + rect.height <= frame.height() &&
                rect.width > 0 && rect.height > 0
    }
}
