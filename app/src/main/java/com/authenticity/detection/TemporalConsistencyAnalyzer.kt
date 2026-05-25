package com.authenticity.detection

import kotlin.math.*

/**
 * TemporalConsistencyAnalyzer
 *
 * Buffer glissant sur N frames. Calcule la stabilité temporelle de chaque signal.
 */
class TemporalConsistencyAnalyzer(private val windowSize: Int = 20) {

    // ── Buffers glissants ─────────────────────────────────────────────────────
    private val flowDivergenceBuffer  = CircularBuffer(windowSize)
    private val moireBuffer           = CircularBuffer(windowSize)
    private val specularDynamismBuffer = CircularBuffer(windowSize)
    private val brightnessBuffer      = CircularBuffer(windowSize)
    private val textureBuffer         = CircularBuffer(windowSize)
    private val imuCorrelationBuffer  = CircularBuffer(windowSize)

    data class TemporalScores(
        val flowDivergenceStability: Float,
        val moireStability: Float,
        val specularDynamismStability: Float,
        val smoothedFlowDivergence: Float,
        val smoothedMoireScore: Float,
        val smoothedSpecularDynamism: Float,
        val smoothedTextureScore: Float,
        val overallConsistencyScore: Float,
        val bufferFillRatio: Float,
        val hasAbruptTransition: Boolean
    )

    fun push(
        flowDivergence: Float,
        moireScore: Float,
        specularDynamism: Float,
        brightness: Float,
        textureScore: Float,
        imuCorrelation: Float = 0f
    ): TemporalScores {
        flowDivergenceBuffer.push(flowDivergence)
        moireBuffer.push(moireScore)
        specularDynamismBuffer.push(specularDynamism)
        brightnessBuffer.push(brightness)
        textureBuffer.push(textureScore)
        imuCorrelationBuffer.push(imuCorrelation)

        return compute()
    }

    private fun compute(): TemporalScores {
        val fillRatio = flowDivergenceBuffer.fillRatio()

        if (fillRatio < 0.25f) {
            return TemporalScores(
                flowDivergenceStability = 0f,
                moireStability = 0f,
                specularDynamismStability = 0f,
                smoothedFlowDivergence = flowDivergenceBuffer.mean(),
                smoothedMoireScore = moireBuffer.mean(),
                smoothedSpecularDynamism = specularDynamismBuffer.mean(),
                smoothedTextureScore = textureBuffer.mean(),
                overallConsistencyScore = 0f,
                bufferFillRatio = fillRatio,
                hasAbruptTransition = false
            )
        }

        val divMean   = flowDivergenceBuffer.mean()
        val divStd    = flowDivergenceBuffer.std()
        val moireMean = moireBuffer.mean()
        val moireStd  = moireBuffer.std()
        val specMean  = specularDynamismBuffer.mean()
        val specStd   = specularDynamismBuffer.std()

        val divStability  = (1f - (divStd  / max(divMean,  0.01f)).coerceIn(0f, 1f))
        val moireStab     = (1f - (moireStd / max(moireMean,0.01f)).coerceIn(0f, 1f))
        val specStab      = (1f - (specStd  / max(specMean, 0.01f)).coerceIn(0f, 1f))

        val physicalConsistency = (
            smoothScore(divMean,  0.15f, 0.6f) * 0.40f +
            (1f - moireMean).coerceIn(0f, 1f)  * 0.25f +
            smoothScore(specMean, 0.10f, 0.5f) * 0.25f +
            imuCorrelationBuffer.mean()         * 0.10f
        ).coerceIn(0f, 1f)

        val recentDiv = flowDivergenceBuffer.last(3).mean()
        val olderDiv  = flowDivergenceBuffer.first(windowSize / 2).mean()
        val hasAbrupt = abs(recentDiv - olderDiv) > 0.40f

        return TemporalScores(
            flowDivergenceStability   = divStability,
            moireStability            = moireStab,
            specularDynamismStability = specStab,
            smoothedFlowDivergence    = divMean,
            smoothedMoireScore        = moireMean,
            smoothedSpecularDynamism  = specMean,
            smoothedTextureScore      = textureBuffer.mean(),
            overallConsistencyScore   = physicalConsistency,
            bufferFillRatio           = fillRatio,
            hasAbruptTransition       = hasAbrupt
        )
    }

    private fun smoothScore(value: Float, low: Float, high: Float): Float {
        return when {
            value >= high -> 1f
            value <= 0f   -> 0f
            value < low   -> value / low * 0.5f
            else          -> 0.5f + (value - low) / (high - low) * 0.5f
        }
    }

    fun reset() {
        flowDivergenceBuffer.clear()
        moireBuffer.clear()
        specularDynamismBuffer.clear()
        brightnessBuffer.clear()
        textureBuffer.clear()
        imuCorrelationBuffer.clear()
    }

    private class CircularBuffer(private val capacity: Int) {
        private val data = FloatArray(capacity)
        private var head = 0
        private var count = 0

        fun push(value: Float) {
            data[head] = value
            head = (head + 1) % capacity
            if (count < capacity) count++
        }

        fun mean(): Float {
            if (count == 0) return 0f
            var s = 0f
            for (i in 0 until count) {
                s += data[(head - count + i + capacity) % capacity]
            }
            return s / count
        }

        fun std(): Float {
            if (count < 2) return 0f
            val m = mean()
            var variance = 0f
            for (i in 0 until count) {
                val v = data[(head - count + i + capacity) % capacity]
                variance += (v - m).pow(2)
            }
            return sqrt(variance / count)
        }

        fun last(n: Int): CircularBuffer {
            val subSize = min(n, count)
            val sub = CircularBuffer(subSize)
            for (i in (count - subSize) until count) {
                sub.push(data[(head - count + i + capacity) % capacity])
            }
            return sub
        }

        fun first(n: Int): CircularBuffer {
            val subSize = min(n, count)
            val sub = CircularBuffer(subSize)
            for (i in 0 until subSize) {
                sub.push(data[(head - count + i + capacity) % capacity])
            }
            return sub
        }

        fun fillRatio() = count.toFloat() / capacity
        fun clear() { head = 0; count = 0 }
    }
}
