package com.authenticity.detection

import org.opencv.core.*
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * QualityAnalyzer
 *
 * Évalue la qualité d'acquisition du document avant l'analyse de liveness.
 */
class QualityAnalyzer {

    companion object {
        const val QUALITY_THRESHOLD = 0.45f
    }

    data class QualityResult(
        val overallQuality: Float,
        val blurScore: Float,
        val brightnessScore: Float,
        val exposureScore: Float,
        val documentSizeScore: Float,
        val motionBlurScore: Float,
        val isAcceptable: Boolean
    )

    fun analyze(frame: Mat, docRect: Rect?): QualityResult {
        if (frame.empty()) {
            return QualityResult(0f, 0f, 0f, 0f, 0f, 0f, false)
        }

        val validRect = docRect != null && isValidRect(docRect, frame)
        val roi = if (validRect) Mat(frame, docRect) else frame

        val gray = Mat()
        when (roi.channels()) {
            4 -> Imgproc.cvtColor(roi, gray, Imgproc.COLOR_BGRA2GRAY)
            3 -> Imgproc.cvtColor(roi, gray, Imgproc.COLOR_BGR2GRAY)
            else -> roi.copyTo(gray)
        }

        val hsv = Mat()
        val bgr = Mat()
        when (roi.channels()) {
            4 -> Imgproc.cvtColor(roi, bgr, Imgproc.COLOR_BGRA2BGR)
            else -> roi.copyTo(bgr)
        }
        Imgproc.cvtColor(bgr, hsv, Imgproc.COLOR_BGR2HSV)

        val hsvChannels = mutableListOf<Mat>()
        Core.split(hsv, hsvChannels)
        val valueChannel = hsvChannels[2]

        val blurScore = computeBlurScore(gray)
        val brightnessScore = computeBrightnessScore(valueChannel)
        val exposureScore = computeExposureScore(valueChannel)
        val documentSizeScore = computeDocumentSizeScore(frame, docRect)
        val motionBlurScore = computeMotionBlurScore(gray)

        val overallQuality = (
            blurScore * 0.30f +
            brightnessScore * 0.15f +
            exposureScore * 0.15f +
            documentSizeScore * 0.15f +
            motionBlurScore * 0.25f
        ).coerceIn(0f, 1f)

        gray.release()
        hsv.release()
        bgr.release()
        hsvChannels.forEach { it.release() }
        if (validRect) roi.release()

        return QualityResult(
            overallQuality = overallQuality,
            blurScore = blurScore,
            brightnessScore = brightnessScore,
            exposureScore = exposureScore,
            documentSizeScore = documentSizeScore,
            motionBlurScore = motionBlurScore,
            isAcceptable = overallQuality >= QUALITY_THRESHOLD
        )
    }

    private fun computeBlurScore(gray: Mat): Float {
        val laplacian = Mat()
        Imgproc.Laplacian(gray, laplacian, CvType.CV_32F)
        val mean = MatOfDouble()
        val std = MatOfDouble()
        Core.meanStdDev(laplacian, mean, std)
        val variance = std.get(0, 0)[0].toFloat() * std.get(0, 0)[0].toFloat()
        laplacian.release()
        mean.release()
        std.release()
        return (variance / 600f).coerceIn(0f, 1f)
    }

    private fun computeBrightnessScore(valueChannel: Mat): Float {
        val meanV = Core.mean(valueChannel).`val`[0].toFloat()
        return (1f - abs(meanV - 150f) / 110f).coerceIn(0f, 1f)
    }

    private fun computeExposureScore(valueChannel: Mat): Float {
        val overMask = Mat()
        Imgproc.threshold(valueChannel, overMask, 245.0, 255.0, Imgproc.THRESH_BINARY)
        val ratio = Core.countNonZero(overMask).toFloat() / max(1, valueChannel.rows() * valueChannel.cols())
        overMask.release()
        return (1f - ratio / 0.20f).coerceIn(0f, 1f)
    }

    private fun computeDocumentSizeScore(frame: Mat, docRect: Rect?): Float {
        if (docRect == null || !isValidRect(docRect, frame)) return 0f
        val ratio = (docRect.width.toFloat() * docRect.height.toFloat()) /
            (frame.width().toFloat() * frame.height().toFloat())
        return when {
            ratio in 0.18f..0.70f -> 1f
            ratio in 0.10f..0.18f -> 0.75f
            ratio in 0.70f..0.85f -> 0.65f
            ratio in 0.05f..0.10f -> 0.45f
            else -> 0.20f
        }.coerceIn(0f, 1f)
    }

    private fun computeMotionBlurScore(gray: Mat): Float {
        val gradX = Mat()
        val gradY = Mat()
        val absGradX = Mat()
        val absGradY = Mat()
        Imgproc.Sobel(gray, gradX, CvType.CV_32F, 1, 0, 3)
        Imgproc.Sobel(gray, gradY, CvType.CV_32F, 0, 1, 3)
        Core.convertScaleAbs(gradX, absGradX)
        Core.convertScaleAbs(gradY, absGradY)

        val meanX = Core.mean(absGradX).`val`[0].toFloat()
        val meanY = Core.mean(absGradY).`val`[0].toFloat()
        val strength = ((meanX + meanY) * 0.5f / 35f).coerceIn(0f, 1f)
        val balance = (min(meanX, meanY) / max(max(meanX, meanY), 1f)).coerceIn(0f, 1f)

        gradX.release()
        gradY.release()
        absGradX.release()
        absGradY.release()

        return (strength * 0.7f + balance * 0.3f).coerceIn(0f, 1f)
    }

    private fun isValidRect(rect: Rect, frame: Mat): Boolean {
        return rect.x >= 0 && rect.y >= 0 &&
            rect.x + rect.width <= frame.width() &&
            rect.y + rect.height <= frame.height() &&
            rect.width > 0 && rect.height > 0
    }
}
