package com.android.telemetrylab.service


import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.android.telemetrylab.viewModel.ServiceCommChannel
import kotlinx.coroutines.*
import kotlin.math.max

/**
 * Foreground Service responsible for simulating the high-load inference pipeline.
 * It runs the CPU-bound task on a background thread (Dispatchers.Default) and adapts
 * its frequency and load based on the system's power-save mode.
 */
class InferencePipelineService : Service() {

    companion object {
        const val NOTIFICATION_ID = 101
        const val NOTIFICATION_CHANNEL_ID = "inference_pipeline_channel"
        const val NOTIFICATION_CHANNEL_NAME = "Inference Pipeline"

        // Intent actions & extras used for communication from Activity/ViewModel
        const val ACTION_UPDATE_LOAD = "UPDATE_LOAD"
        const val EXTRA_COMPUTE_LOAD = "COMPUTE_LOAD"
    }

    private val serviceScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private var computationJob: Job? = null
    private var currentLoad: Int = 1 // The user's desired load (1-5)

    // --- Service Lifecycle ---

    override fun onCreate() {
        super.onCreate()
        // Always set up the channel before starting the foreground service.
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        intent?.let {
            val newLoad = it.getIntExtra(EXTRA_COMPUTE_LOAD, currentLoad)

            when (it.action) {
                ACTION_UPDATE_LOAD -> {
                    // Load change command: update load and refresh notification.
                    currentLoad = newLoad
                    updateNotification()
                }
                else -> {
                    // Initial start command: set load and begin the main task loop.
                    currentLoad = newLoad
                    startForegroundTask()
                }
            }
        }
        return START_STICKY // Recommended for persistent background services
    }

    override fun onDestroy() {
        // Clean up all background jobs and coroutine scope.
        computationJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // --- Foreground Service Notification ---

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                NOTIFICATION_CHANNEL_ID,
                NOTIFICATION_CHANNEL_NAME,
                // CRITICAL: Use IMPORTANCE_DEFAULT for visible FGS notification.
                NotificationManager.IMPORTANCE_DEFAULT
            )
            val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }

    /**
     * Creates the persistent notification, reflecting adaptive changes in load and Hz.
     */
    private fun createNotification(isPowerSave: Boolean): Notification {
        val effectiveLoad = if (isPowerSave) max(1, currentLoad - 1) else currentLoad
        val targetHz = if (isPowerSave) 10 else 20

        return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setContentTitle("Telemetry Lab Pipeline")
            // Show the actual operational state (Hz and adapted Load)
            .setContentText("Status: Running at $targetHz Hz (Load $effectiveLoad)")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setOngoing(true)
            .build()
    }

    /**
     * Updates the persistent FGS notification using the latest or provided power state.
     */
    private fun updateNotification(isPowerSaveMode: Boolean? = null) {
        val powerManager = getSystemService(POWER_SERVICE) as android.os.PowerManager
        // If state is not provided, query the current system state.
        val effectivePowerState = isPowerSaveMode ?: powerManager.isPowerSaveMode
        val notification = createNotification(effectivePowerState)
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(
            NOTIFICATION_ID,
            notification
        )
    }

    // --- Main Task Execution ---

    private fun startForegroundTask() {
        // Use the FGS type for API 34+ to comply with system requirements.
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        }

        val powerManager = getSystemService(POWER_SERVICE) as android.os.PowerManager
        val initialPowerState = powerManager.isPowerSaveMode
        val notification = createNotification(initialPowerState)

        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            notification,
            fgsType
        )

        // Launch the continuous work loop on a background thread pool.
        computationJob = serviceScope.launch {
            var lastPowerSaveState = initialPowerState

            while (isActive) {
                // 1. Adaptive Logic: Check system power state
                val isCurrentPowerSave = powerManager.isPowerSaveMode

                // Calculate adaptation parameters
                val targetHz = if (isCurrentPowerSave) 10 else 20 // Frequency adaptation
                val delayMs = 1000L / targetHz
                val effectiveLoad = if (isCurrentPowerSave) max(1, currentLoad - 1) else currentLoad // Load adaptation

                // 2. Execute High-Load Task
                performCpuTask(effectiveLoad)

                // 3. Report State Change to ViewModel
                if (isCurrentPowerSave != lastPowerSaveState) {
                    ServiceCommChannel.updatePowerSaveMode(isCurrentPowerSave)
                    lastPowerSaveState = isCurrentPowerSave
                }

                // 4. Update FGS notification to reflect the current state
                updateNotification(isCurrentPowerSave)

                // 5. Delay until the next cycle (50ms or 100ms)
                delay(delayMs)
            }
        }
    }

    /**
     * Performs a highly CPU-intensive 2D convolution, designed to induce measurable jank.
     */
    private fun performCpuTask(load: Int) {
        // Array size is maximized to ensure significant, reproducible jank.
        val arraySize = 2048
        val data = FloatArray(arraySize * arraySize) { Math.random().toFloat() }
        val kernel = floatArrayOf(1f, 2f, 1f, 2f, 4f, 2f, 1f, 2f, 1f)

        // Repeat the computation 'load' number of times to control intensity.
        repeat(load) {
            // Simplified 2D Convolution (heavy calculation)
            for (i in 1 until arraySize - 1) {
                for (j in 1 until arraySize - 1) {
                    var sum = 0f
                    var kIdx = 0
                    for (ki in -1..1) {
                        for (kj in -1..1) {
                            sum += data[(i + ki) * arraySize + (j + kj)] * kernel[kIdx++]
                        }
                    }
                    data[i * arraySize + j] = sum / 16f
                }
            }
        }
    }
}
