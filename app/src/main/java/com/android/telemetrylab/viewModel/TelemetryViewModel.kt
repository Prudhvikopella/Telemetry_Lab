package com.android.telemetrylab.viewModel

import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.android.telemetrylab.service.InferencePipelineService
import com.android.telemetrylab.util.JankMetrics
import com.android.telemetrylab.util.JankStatsManager
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * Data class representing all metrics displayed on the dashboard.
 */
data class DashboardMetrics(
    val isRunning: Boolean = false,
    val computeLoad: Int = 1,
    val isPowerSaveMode: Boolean = false,

    // Real Metrics (from JankStats)
    val jankPercentage: Float = 0f,
    val totalFrames: Long = 0,
    val jankyFrames: Long = 0,

    // Simulated Metrics
    val cpuFreqMHz: Int = 0,
    val avgCpuFreqMHz: Int = 0,
    private val freqHistory: List<Int> = emptyList()
) {
    /** Helper to add a new CPU frequency reading and recalculate the rolling average. */
    fun updateCpuFreq(newFreq: Int): DashboardMetrics {
        // Keep a rolling history of 30 samples for a stable average.
        val newHistory = (freqHistory + newFreq).takeLast(30)
        return this.copy(
            cpuFreqMHz = newFreq,
            freqHistory = newHistory,
            avgCpuFreqMHz = newHistory.average().roundToInt()
        )
    }
}

/**
 * Singleton communication channel used to send crucial state updates from the Service to the ViewModel.
 */
object ServiceCommChannel {
    // SharedFlow is used to reliably deliver the Power Save Mode state change.
    val flow = MutableSharedFlow<Boolean>(
        replay = 0,
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    /** Helper function for the Service to update the Power Save Mode state. */
    suspend fun updatePowerSaveMode(isPowerSave: Boolean) {
        flow.emit(isPowerSave)
    }
}


/**
 * Orchestrates the application state, controls the Foreground Service, and synthesizes
 * performance data from JankStats and simulated sources.
 */
class TelemetryViewModel(application: Application) : AndroidViewModel(application) {

    private val context: Context = application.applicationContext
    private var jankStatsManager: JankStatsManager? = null
    private var jankCollectionJob: Job? = null

    // --- State and UI Bindings ---
    private val _uiState = MutableStateFlow(DashboardMetrics())
    val uiState: StateFlow<DashboardMetrics> = _uiState.asStateFlow()

    init {
        // Start listening for Power Save Mode changes reported by the FGS.
        // This is the source of truth for our adaptive state.
        viewModelScope.launch {
            ServiceCommChannel.flow.collect { isPowerSave ->
                _uiState.update { it.copy(isPowerSaveMode = isPowerSave) }
            }
        }
        // Start simulated CPU data feed, which runs independently of the pipeline.
        startSimulatedCpuFeed()
    }


    // --- Public Control Functions ---

    /**
     * Injects the JankStatsManager instance from the Activity and starts the data collector.
     */
    fun setJankStatsManager(manager: JankStatsManager) {
        this.jankStatsManager = manager
        // Pause immediately to maintain the passive tracking contract.
        manager.pauseTracking()
        startJankMetricsCollection()
    }

    /**
     * Updates the user's desired compute load (1-5) and notifies the running FGS.
     */
    fun setComputeLoad(load: Int) {
        val validatedLoad = load.coerceIn(1, 5)
        _uiState.update { it.copy(computeLoad = validatedLoad) }

        // Send load update to the Foreground Service if it's currently active.
        if (_uiState.value.isRunning) {
            val intent = Intent(context, InferencePipelineService::class.java).apply {
                action = InferencePipelineService.ACTION_UPDATE_LOAD
                putExtra(InferencePipelineService.EXTRA_COMPUTE_LOAD, validatedLoad)
            }
            context.startService(intent)
        }
    }

    /**
     * Toggles the state of the inference pipeline (Start/Stop).
     */
    @RequiresApi(Build.VERSION_CODES.O)
    fun togglePipeline() {
        if (_uiState.value.isRunning) {
            stopPipeline()
        } else {
            startPipeline()
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun startPipeline() {
        _uiState.update { it.copy(isRunning = true) }

        // 1. Enable JankStats tracking to measure performance from this moment.
        jankStatsManager?.resumeTracking()

        // 2. Start the Foreground Service (FGS) to begin background compute.
        val intent = Intent(context, InferencePipelineService::class.java).apply {
            putExtra(InferencePipelineService.EXTRA_COMPUTE_LOAD, _uiState.value.computeLoad)
        }
        context.startForegroundService(intent)
    }

    private fun stopPipeline() {
        // 1. Stop the FGS
        val intent = Intent(context, InferencePipelineService::class.java)
        context.stopService(intent)

        // 2. Disable and reset JankStats tracking.
        jankStatsManager?.pauseTracking()

        // 3. Reset all dashboard metrics.
        _uiState.update {
            it.copy(
                isRunning = false,
                cpuFreqMHz = 0,
                avgCpuFreqMHz = 0,
                freqHistory = emptyList(),
                jankPercentage = 0f,
                totalFrames = 0L,
                jankyFrames = 0L
            )
        }
    }


    // --- Instrumentation and Monitoring ---

    /**
     * Launches a collector to receive frame data from the JankStatsManager and update the UI.
     */
    private fun startJankMetricsCollection() {
        jankStatsManager?.let { manager ->
            jankCollectionJob?.cancel()
            jankCollectionJob = viewModelScope.launch {
                manager.jankMetrics.collect { metrics: JankMetrics ->
                    _uiState.update {
                        it.copy(
                            jankPercentage = metrics.jankPercentage,
                            totalFrames = metrics.totalFrames,
                            jankyFrames = metrics.jankyFrames
                        )
                    }
                }
            }
        }
    }

    /**
     * Simulates dynamic CPU frequency based on the current load for dashboard display.
     */
    private fun startSimulatedCpuFeed() {
        viewModelScope.launch {
            while (true) {
                if (_uiState.value.isRunning) {
                    val baseFreq = 1500
                    val loadFactor = _uiState.value.computeLoad
                    // Target frequency scales linearly with load (e.g., Load 5 targets ~2.5 GHz)
                    val targetFreq = baseFreq + loadFactor * 200

                    // Add minor random fluctuation for realism
                    val fluctuation = Random.nextInt(-100, 100)
                    val newFreq = targetFreq + fluctuation

                    _uiState.update { it.updateCpuFreq(newFreq) }
                } else {
                    // Reset or show low idle frequency when pipeline is stopped
                    _uiState.update { it.updateCpuFreq(0) }
                }
                delay(500) // Update simulation every half second
            }
        }
    }

    override fun onCleared() {
        // Ensure all background resources are cleanly released when the ViewModel is destroyed.
        jankStatsManager?.release()
        jankCollectionJob?.cancel()
        stopPipeline() // Ensure the service is stopped to clean up the FGS notification
        super.onCleared()
    }
}
