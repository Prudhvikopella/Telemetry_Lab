package com.android.telemetrylab.util

import android.view.Window
import androidx.metrics.performance.FrameData
import androidx.metrics.performance.JankStats
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/**
 * Data class to hold the real-time metrics reported by JankStats.
 */
data class JankMetrics(
    val jankPercentage: Float = 0f,
    val totalFrames: Long = 0,
    val jankyFrames: Long = 0
)

/**
 * Manages the lifecycle and data reporting for the AndroidX JankStats library.
 *
 * Design Note: This manager operates in a **passive state** by default. It only
 * tracks frames when explicitly told to do so by the ViewModel, ensuring metric
 * collection aligns perfectly with the pipeline's active time.
 */
class JankStatsManager {
    private var jankStats: JankStats? = null
    // State flow to expose metrics to the ViewModel for real-time updates.
    private val _jankMetrics = MutableStateFlow(JankMetrics())
    val jankMetrics: StateFlow<JankMetrics> = _jankMetrics

    private var totalFrames = 0L
    private var jankyFrames = 0L

    /**
     * The listener called by JankStats on every frame draw.
     */
    private val jankListener = JankStats.OnFrameListener { frameData: FrameData ->
        totalFrames++
        if (frameData.isJank) {
            jankyFrames++
        }

        // Update the StateFlow for the ViewModel with the latest percentage and counts.
        _jankMetrics.update {
            it.copy(
                totalFrames = totalFrames,
                jankyFrames = jankyFrames,
                jankPercentage = if (totalFrames > 0) (jankyFrames.toFloat() / totalFrames) * 100 else 0f
            )
        }
    }

    /**
     * Initializes JankStats and attaches it to the Activity's Window.
     * Tracking is explicitly disabled immediately after creation (passive start).
     */
    fun start(window: Window) {
        if (jankStats == null) {
            jankStats = JankStats.createAndTrack(window, jankListener)
        }
        // Crucial: Keep tracking disabled until the pipeline starts.
        jankStats?.isTrackingEnabled = false
    }

    /**
     * Resets metrics and pauses tracking. Called when the compute pipeline is stopped.
     */
    fun pauseTracking() {
        jankStats?.isTrackingEnabled = false
        // Reset counters and the exposed state so the next run starts from zero.
        totalFrames = 0
        jankyFrames = 0
        _jankMetrics.value = JankMetrics()
    }

    /**
     * Resumes tracking. Called when the compute pipeline is started.
     */
    fun resumeTracking() {
        jankStats?.isTrackingEnabled = true
    }

    /**
     * Stops tracking and releases resources. Called when the ViewModel is cleared.
     */
    fun release() {
        jankStats?.isTrackingEnabled = false
        jankStats = null
        totalFrames = 0
        jankyFrames = 0
        _jankMetrics.value = JankMetrics()
    }
}
