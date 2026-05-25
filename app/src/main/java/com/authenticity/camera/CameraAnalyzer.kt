package com.authenticity.camera

import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.util.Log
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.authenticity.detection.*
import com.authenticity.model.*
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.imgproc.Imgproc
import java.util.concurrent.atomic.AtomicBoolean

/**
 * CameraAnalyzer
 *
 * Bridge between CameraX and the liveness analysis engine.
 * Converts YUV_420_888 frames to OpenCV Mats and coordinates the analysis pipeline.
 */
class CameraAnalyzer(
    private val onFrameAnalyzed: (FrameAnalysis) -> Unit,
    private val onDocumentDetected: (DocumentDetector.DetectionResult?) -> Unit,
    private val onChallengeStateChanged: (ChallengeState) -> Unit,
    private val session: LivenessSession,
    private val challengeManager: ChallengeManager,
    imuCorrelator: ImuLivenessCorrelator? = null
) : ImageAnalysis.Analyzer {

    companion object {
        private const val TAG = "CameraAnalyzer"
        private const val ANALYSIS_SKIP_FRAMES = 4
        private const val DEBUG_LOGS = false
    }

    private val livenessAnalyzer = LivenessAnalyzer().also {
        it.imuCorrelator = imuCorrelator
    }
    private val documentDetector = DocumentDetector()
    private var frameCounter = 0
    private val isAnalyzing = AtomicBoolean(true)

    @Volatile private var lastChallengeState: ChallengeState? = null

    fun pause()  { isAnalyzing.set(false) }
    fun resume() { isAnalyzing.set(true) }

    fun reset() {
        livenessAnalyzer.reset()
        frameCounter = 0
    }

    override fun analyze(image: ImageProxy) {
        frameCounter++
        if (frameCounter % (ANALYSIS_SKIP_FRAMES + 1) != 0 || !isAnalyzing.get()) {
            image.close()
            return
        }

        if (frameCounter % 30 == 0) {
            Log.d("PERF_DEMO", "Analyzed frames=$frameCounter")
        }

        var mat: Mat? = null
        try {
            mat = imageProxyToMat(image)
            if (mat == null || mat.empty()) return

            // 1. Document detection for UI feedback
            val detection = documentDetector.detect(mat)
            onDocumentDetected(detection)
            if (DEBUG_LOGS) {
                Log.d("DEBUG_DEMO", "Document detection = ${detection != null}, confidence=${detection?.confidence}")
            }

            // 2. Comprehensive liveness analysis
            session.currentStep = challengeManager.state.value.currentStep
            val frameAnalysis = livenessAnalyzer.analyzeFrame(mat, session, detection)
            onFrameAnalyzed(frameAnalysis)
            if (DEBUG_LOGS) {
                Log.d("DEBUG_DEMO", "FrameAnalysis detected=${frameAnalysis.documentDetected}, flow=${frameAnalysis.flowDivergence}, moire=${frameAnalysis.moireScore}, perspective=${frameAnalysis.perspectiveChange}")
            }

            // 3. Update ChallengeManager with new metrics
            val metrics = FrameMetrics(
                documentDetected  = frameAnalysis.documentDetected,
                flowMagnitude     = frameAnalysis.flowMagnitude,
                flowDivergence    = frameAnalysis.flowDivergence,
                perspectiveChange = frameAnalysis.perspectiveChange,
                homographyScale   = frameAnalysis.homographyScale,
                isDeviceStill     = frameAnalysis.isDeviceStill,
                trackedPoints     = frameAnalysis.trackedPoints
            )
            challengeManager.onFrameMetrics(metrics)

            // 4. Propagate challenge state
            val cState = challengeManager.state.value
            lastChallengeState = cState
            onChallengeStateChanged(cState)

        } catch (e: Exception) {
            Log.e(TAG, "Analysis error: ${e.message}", e)
        } finally {
            mat?.release()
            image.close()
        }
    }

    fun computeVerdict(): ScoreReport =
        livenessAnalyzer.computeVerdict(session, lastChallengeState)

    // ── Conversion YUV → Mat ──────────────────────────────────────────────────

    private fun imageProxyToMat(image: ImageProxy): Mat? {
        var yuvMat: Mat? = null
        var bgrMat: Mat? = null
        return try {
            val nv21 = imageProxyToNV21(image)
            yuvMat = Mat(image.height + image.height / 2, image.width, CvType.CV_8UC1)
            yuvMat.put(0, 0, nv21)
            
            bgrMat = Mat()
            Imgproc.cvtColor(yuvMat, bgrMat, Imgproc.COLOR_YUV2BGR_NV21)
            
            rotateMat(bgrMat, image.imageInfo.rotationDegrees)
        } catch (e: Exception) {
            Log.e(TAG, "Mat conversion failed, attempting bitmap fallback: ${e.message}")
            imageProxyToBitmap(image)?.let { bmp ->
                val m = Mat()
                Utils.bitmapToMat(bmp, m)
                val bgr = Mat()
                Imgproc.cvtColor(m, bgr, Imgproc.COLOR_RGBA2BGR)
                m.release()
                bmp.recycle()
                bgr
            }
        } finally {
            yuvMat?.release()
            bgrMat?.release()
        }
    }

    /**
     * Stride-aware YUV_420_888 to NV21 conversion.
     * Prevents image distortion caused by row padding.
     */
    private fun imageProxyToNV21(image: ImageProxy): ByteArray {
        val width = image.width
        val height = image.height
        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]

        val yBuffer = yPlane.buffer
        val uBuffer = uPlane.buffer
        val vBuffer = vPlane.buffer

        val yRowStride = yPlane.rowStride
        val uRowStride = uPlane.rowStride
        val vRowStride = vPlane.rowStride

        val uPixelStride = uPlane.pixelStride
        val vPixelStride = vPlane.pixelStride

        val nv21 = ByteArray(width * height * 3 / 2)

        // Copy Y plane
        if (yRowStride == width) {
            yBuffer.get(nv21, 0, width * height)
        } else {
            for (row in 0 until height) {
                yBuffer.position(row * yRowStride)
                yBuffer.get(nv21, row * width, width)
            }
        }

        // Copy UV plane (interleaved for NV21: V, U, V, U...)
        for (row in 0 until height / 2) {
            for (col in 0 until width / 2) {
                val vPos = row * vRowStride + col * vPixelStride
                val uPos = row * uRowStride + col * uPixelStride

                nv21[width * height + row * width + col * 2] = vBuffer.get(vPos)
                nv21[width * height + row * width + col * 2 + 1] = uBuffer.get(uPos)
            }
        }
        return nv21
    }

    private fun imageProxyToBitmap(image: ImageProxy): Bitmap? = try {
        val nv21 = imageProxyToNV21(image)
        val yuv = android.graphics.YuvImage(nv21, ImageFormat.NV21, image.width, image.height, null)
        val out = java.io.ByteArrayOutputStream()
        yuv.compressToJpeg(android.graphics.Rect(0, 0, image.width, image.height), 90, out)
        val b = out.toByteArray()
        android.graphics.BitmapFactory.decodeByteArray(b, 0, b.size)
    } catch (e: Exception) {
        Log.e(TAG, "Bitmap fallback failed: ${e.message}")
        null
    }

    private fun rotateMat(mat: Mat, degrees: Int): Mat {
        if (degrees == 0) return mat.clone()
        val rotated = Mat()
        val code = when (degrees) {
            90  -> Core.ROTATE_90_CLOCKWISE
            180 -> Core.ROTATE_180
            270 -> Core.ROTATE_90_COUNTERCLOCKWISE
            else -> return mat.clone()
        }
        Core.rotate(mat, rotated, code)
        return rotated
    }
}
