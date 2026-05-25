package com.authenticity.detection

import org.opencv.core.*
import org.opencv.imgproc.Imgproc
import kotlin.math.*

/**
 * ScreenSpoofDetector
 *
 * Détecte si le document est affiché sur un écran plutôt que physique.
 *
 * Méthodes utilisées :
 *
 * 1. MOIRÉ PATTERN : interférence entre la grille de pixels de l'écran et la grille
 *    de la caméra → motif ondulé périodique. Détectable via FFT (analyse fréquentielle).
 *
 * 2. BANDES DE REFRESH : les écrans rafraîchissent ligne par ligne → bandes horizontales
 *    périodiques visibles dans la variance verticale du signal.
 *
 * 3. LUMIÈRE UNIFORME : un écran émet sa propre lumière → luminosité très uniforme,
 *    absence d'ombres naturelles.
 *
 * 4. REFLET RECTANGULAIRE : les écrans ont souvent un reflet rectangulaire de la fenêtre
 *    ou de la lampe, très net et régulier.
 */
class ScreenSpoofDetector {

    companion object {
        private const val TAG = "ScreenSpoofDetector"

        // Seuil de fréquence pour détecter les bandes de refresh (Hz normalisé)
        private const val REFRESH_BAND_FREQ_LOW = 0.05f
        private const val REFRESH_BAND_FREQ_HIGH = 0.35f

        // Score au-dessus duquel on suspecte un écran
        const val SCREEN_SUSPICION_THRESHOLD = 0.65f
    }

    /**
     * Résultat de la détection d'écran
     */
    data class ScreenDetectionResult(
        val moireScore: Float,          // [0..1] — élevé = probable pattern moiré
        val refreshBandScore: Float,    // [0..1] — élevé = probable bandes de refresh
        val uniformityScore: Float,     // [0..1] — élevé = lumière trop uniforme
        val overallScreenScore: Float,  // score composite
        val isSuspicious: Boolean
    )

    /**
     * Analyse une frame pour détecter les signes d'affichage sur écran.
     *
     * @param frame     Frame BGR ou BGRA
     * @param docRect   Zone du document (optionnel)
     */
    fun detect(frame: Mat, docRect: Rect? = null): ScreenDetectionResult {
        // Extraire ROI
        val roi = if (docRect != null && isValidRect(docRect, frame)) {
            Mat(frame, docRect)
        } else {
            frame
        }

        val gray = Mat()
        when (roi.channels()) {
            4 -> Imgproc.cvtColor(roi, gray, Imgproc.COLOR_BGRA2GRAY)
            3 -> Imgproc.cvtColor(roi, gray, Imgproc.COLOR_BGR2GRAY)
            else -> roi.copyTo(gray)
        }

        val moireScore = detectMoirePattern(gray)
        val refreshScore = detectRefreshBands(gray)
        val uniformityScore = detectUniformLight(gray)

        val adjustedMoire = if (
            (moireScore > 0.55f && refreshScore > 0.35f) ||
            (moireScore > 0.55f && uniformityScore > 0.70f)
        ) {
            moireScore
        } else {
            moireScore * 0.5f
        }

        val overallScore = (
            adjustedMoire * 0.35f +
                refreshScore * 0.35f +
                uniformityScore * 0.30f
            ).coerceIn(0f, 1f)

        // Cleanup
        gray.release()
        if (docRect != null) roi.release()

        return ScreenDetectionResult(
            moireScore = moireScore,
            refreshBandScore = refreshScore,
            uniformityScore = uniformityScore,
            overallScreenScore = overallScore,
            isSuspicious = overallScore > SCREEN_SUSPICION_THRESHOLD
        )
    }

    /**
     * Détection du pattern moiré par analyse de la magnitude FFT.
     *
     * Un écran → pics de fréquence aux harmoniques de la fréquence pixel.
     * Un document physique → spectre de fréquence plus homogène.
     *
     * Stratégie simplifiée (sans FFT complète pour performance) :
     * On calcule la variance des gradients horizontaux et verticaux à différentes échelles.
     * Un moiré crée des pics très réguliers dans ce signal.
     */
    private fun detectMoirePattern(gray: Mat): Float {
        if (gray.rows() < 32 || gray.cols() < 32) return 0f

        // Resize pour normaliser (performance + évite sensibilité à la taille)
        val resized = Mat()
        Imgproc.resize(gray, resized, Size(256.0, 256.0))

        // Calculer les gradients Sobel H et V
        val sobelX = Mat()
        val sobelY = Mat()
        Imgproc.Sobel(resized, sobelX, CvType.CV_32F, 1, 0, 3)
        Imgproc.Sobel(resized, sobelY, CvType.CV_32F, 0, 1, 3)

        // Analyser la périodicité des gradients (approche : variance des variances de lignes)
        val moireH = analyzeLinePeriodicity(sobelX, horizontal = true)
        val moireV = analyzeLinePeriodicity(sobelY, horizontal = false)

        // Score de périodicité — un moiré fort → score élevé
        val moireScore = ((moireH + moireV) / 2f).coerceIn(0f, 1f)

        resized.release()
        sobelX.release()
        sobelY.release()

        return moireScore
    }

    /**
     * Analyse la périodicité des gradients ligne par ligne.
     * Un pattern moiré → forte variation périodique entre lignes adjacentes.
     */
    private fun analyzeLinePeriodicity(gradient: Mat, horizontal: Boolean): Float {
        val n = if (horizontal) gradient.rows() else gradient.cols()
        if (n < 4) return 0f

        val lineVariances = FloatArray(n)
        for (i in 0 until n) {
            val line = if (horizontal) gradient.row(i) else gradient.col(i)
            val mean = MatOfDouble()
            val stddev = MatOfDouble()
            Core.meanStdDev(line, mean, stddev)
            lineVariances[i] = stddev.get(0, 0)[0].toFloat()
            line.release()
            mean.release()
            stddev.release()
        }

        // Calculer la variance des variances (méta-variance)
        val metaMean = lineVariances.average().toFloat()
        val metaVariance = lineVariances.map { (it - metaMean).pow(2) }.average().toFloat()
        val metaStdDev = sqrt(metaVariance)

        // Coefficient de variation — élevé = périodicité marquée = moiré probable
        val cv = if (metaMean > 0) metaStdDev / metaMean else 0f

        // Normaliser — empiriquement, CV > 0.5 est suspect
        return (cv / 0.8f).coerceIn(0f, 1f)
    }

    /**
     * Détection des bandes de refresh d'écran.
     *
     * Les écrans LCD/OLED ont un taux de rafraîchissement → en photo/vidéo,
     * des bandes horizontales légèrement plus sombres ou claires apparaissent.
     *
     * Stratégie : analyser la moyenne horizontale de chaque ligne,
     * chercher une périodicité dans cette séquence de moyennes.
     */
    private fun detectRefreshBands(gray: Mat): Float {
        if (gray.rows() < 20) return 0f

        val rowMeans = FloatArray(gray.rows())
        for (r in 0 until gray.rows()) {
            val row = gray.row(r)
            rowMeans[r] = Core.mean(row).`val`[0].toFloat()
            row.release()
        }

        // Calcul de l'autocorrélation simplifiée sur les moyennes de lignes
        // pour détecter une périodicité (bandes de refresh)
        val acScore = computeAutocorrelationScore(rowMeans)

        return acScore
    }

    /**
     * Calcule un score de périodicité via autocorrélation.
     * Un signal périodique → pics d'autocorrélation forts à des lags réguliers.
     */
    private fun computeAutocorrelationScore(signal: FloatArray): Float {
        val n = signal.size
        if (n < 8) return 0f

        val mean = signal.average().toFloat()
        val demeaned = FloatArray(n) { signal[it] - mean }
        val variance = demeaned.map { it * it }.average().toFloat()
        if (variance < 1f) return 0f

        var maxAc = 0f
        // Chercher des pics d'autocorrélation pour des lags entre 3 et n/3
        for (lag in 3 until n / 3) {
            var ac = 0f
            for (i in 0 until n - lag) {
                ac += demeaned[i] * demeaned[i + lag]
            }
            ac /= ((n - lag) * variance)
            if (ac > maxAc) maxAc = ac
        }

        // Normaliser [0..1] — un score > 0.5 indique une périodicité forte
        return (maxAc / 0.7f).coerceIn(0f, 1f)
    }

    /**
     * Détection de lumière trop uniforme (caractéristique des écrans).
     * Un document physique : éclairage ambiant avec ombres et variations → variance élevée.
     * Un écran : auto-éclairant, très uniforme → faible variance.
     */
    private fun detectUniformLight(gray: Mat): Float {
        val mean = MatOfDouble()
        val stddev = MatOfDouble()
        Core.meanStdDev(gray, mean, stddev)

        val globalMean = mean.get(0, 0)[0].toFloat()
        val globalStdDev = stddev.get(0, 0)[0].toFloat()

        mean.release()
        stddev.release()

        // Si luminosité très élevée ET faible variance → suspect
        val isHighBrightness = globalMean > 150f
        val isLowVariance = globalStdDev < 30f

        return when {
            isHighBrightness && isLowVariance -> 0.9f
            isHighBrightness && globalStdDev < 50f -> 0.6f
            isLowVariance -> 0.5f
            else -> (1f - (globalStdDev / 80f)).coerceIn(0f, 0.4f)
        }
    }

    private fun isValidRect(rect: Rect, frame: Mat): Boolean {
        return rect.x >= 0 && rect.y >= 0 &&
                rect.x + rect.width <= frame.width() &&
                rect.y + rect.height <= frame.height() &&
                rect.width > 0 && rect.height > 0
    }
}
