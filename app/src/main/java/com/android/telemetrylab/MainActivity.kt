package com.android.telemetrylab


import android.os.Build
import android.os.Bundle
import android.content.pm.PackageManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.core.content.ContextCompat
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.HorizontalDivider
import com.android.telemetrylab.ui.theme.TelemetryLabTheme
import com.android.telemetrylab.util.JankStatsManager
import com.android.telemetrylab.viewModel.TelemetryViewModel

class MainActivity : ComponentActivity() {

    // Singleton manager for collecting JankStats data.
    private val jankStatsManager = JankStatsManager()

    // Launcher for runtime notification permission requests (required for API 33+ FGS).
    private val requestPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { isGranted: Boolean ->
            // Permission result handled silently. FGS attempts to run regardless.
        }

    /**
     * Checks for and requests the POST_NOTIFICATIONS permission at runtime.
     */
    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) { // API 33+
            if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED) {
                requestPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        // 1. Critical step: Request FGS notification permission.
        requestNotificationPermission()

        // 2. Initialize JankStats. Tracking starts passively until pipeline begins.
        jankStatsManager.start(window)

        setContent {
            TelemetryLabTheme {
                val viewModel: TelemetryViewModel = viewModel()

                // Inject the manager into the ViewModel early in the component lifecycle.
                LaunchedEffect(Unit) {
                    viewModel.setJankStatsManager(jankStatsManager)
                }

                TelemetryLabScreen(viewModel = viewModel)
            }
        }
    }

    override fun onStop() {
        super.onStop()
        // Pause tracking when the app is sent to the background.
        jankStatsManager.pauseTracking()
    }

    override fun onResume() {
        super.onResume()
        // Resume tracking if the pipeline is still active (handled by ViewModel logic).
        jankStatsManager.resumeTracking()
    }
}

// ----------------------------------------------------------------------
// Compose UI Components
// ----------------------------------------------------------------------

// Helper to reliably retrieve the host Activity context from any composable context.


@RequiresApi(Build.VERSION_CODES.O)
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TelemetryLabScreen(viewModel: TelemetryViewModel) {
    // Collect primary state flow
    val uiState by viewModel.uiState.collectAsState()

    Scaffold(topBar = { TopAppBar(title = { Text("Telemetry Lab") }) }) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Pipeline start/stop controls
            ToggleControl(viewModel, uiState.isRunning)
            Spacer(Modifier.height(16.dp))
            // Compute load slider
            LoadSlider(viewModel, uiState.computeLoad)
            Spacer(Modifier.height(16.dp))

            // Adaptive Banner visibility
            if (uiState.isPowerSaveMode) {
                PowerSaveBanner(uiState.computeLoad)
                Spacer(Modifier.height(16.dp))
            }

            // Real-Time Dashboard Metrics display
            Dashboard(uiState)

            Spacer(Modifier.height(16.dp))
            HorizontalDivider()
            Spacer(Modifier.height(16.dp))

            // Animation for continuous UI stress and visualization
            UITickList()
        }
    }
}

@RequiresApi(Build.VERSION_CODES.O)
@Composable
fun ToggleControl(viewModel: TelemetryViewModel, isRunning: Boolean) {
    Button(
        onClick = viewModel::togglePipeline,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp),
        colors = ButtonDefaults.buttonColors(
            // Change color to indicate state: Error for running, Primary for stopped/ready
            containerColor = if (isRunning) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            contentColor = if (isRunning) MaterialTheme.colorScheme.onError else MaterialTheme.colorScheme.onPrimary
        )
    ) {
        Text(if (isRunning) "STOP COMPUTATION" else "START COMPUTATION")
    }
}

@Composable
fun LoadSlider(viewModel: TelemetryViewModel, currentLoad: Int) {
    // Use local state for smooth slider dragging feedback
    val sliderPosition = remember { mutableFloatStateOf(currentLoad.toFloat()) }

    // Synchronize slider position back to the ViewModel state
    LaunchedEffect(sliderPosition.floatValue) {
        viewModel.setComputeLoad(sliderPosition.floatValue.toInt())
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(text = "Compute Load:", fontSize = 16.sp)
        Text(text = currentLoad.toString(), fontSize = 24.sp, style = MaterialTheme.typography.headlineSmall)
    }

    Slider(
        value = sliderPosition.floatValue,
        onValueChange = { sliderPosition.floatValue = it },
        steps = 3, // For steps 1 through 5 (1.0, 2.0, 3.0, 4.0, 5.0)
        valueRange = 1f..5f,
        modifier = Modifier.padding(horizontal = 8.dp)
    )
}

@Composable
fun Dashboard(metrics: com.android.telemetrylab.viewModel.DashboardMetrics) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        // Pipeline Status and real-time Hz/Load
        MetricCard(
            title = "Pipeline Status",
            value = if (metrics.isRunning) "Running at ${if (metrics.isPowerSaveMode) 10 else 20} Hz (Load ${metrics.computeLoad})" else "IDLE",
            color = if (metrics.isRunning) Color(0xFF66BB6A) else Color.LightGray // Green/Gray
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            // CPU Frequency Simulation
            MetricCard(
                title = "CPU Freq (Sim)",
                value = "${metrics.cpuFreqMHz} MHz (Avg: ${metrics.avgCpuFreqMHz} MHz)",
                modifier = Modifier.weight(1f).padding(end = 4.dp),
                color = Color(0xFF42A5F5) // Blue
            )
            // Real-Time Jank Measurement
            MetricCard(
                title = "Jank % (Current)",
                value = "%.2f%%".format(metrics.jankPercentage),
                // Highlight critical jank in red/orange
                color = if (metrics.jankPercentage > 5.0f) Color(0xFFEF5350) else Color(0xFFFFA726),
                modifier = Modifier.weight(1f).padding(start = 4.dp)
            )
        }
        // Total Frame and Janky Frame count
        MetricCard(
            title = "Frame Count (Total)",
            value = "${metrics.totalFrames} Total / ${metrics.jankyFrames} Janky",
            color = Color(0xFFFFF176) // Light Yellow
        )
    }
}

@Composable
fun MetricCard(title: String, value: String, modifier: Modifier = Modifier.fillMaxWidth(), color: Color = MaterialTheme.colorScheme.surfaceVariant) {
    Card(
        modifier = modifier.padding(vertical = 4.dp),
        colors = CardDefaults.cardColors(containerColor = color)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(4.dp))
            Text(value, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
fun PowerSaveBanner(currentLoad: Int) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = Color(0xFFFFF176)) // Light Yellow warning color
    ) {
        Text(
            // Clearly state the adaptive changes being made
            text = "⚠️ Power-save mode: 10 Hz / Load reduced to ${currentLoad.coerceAtLeast(1).coerceAtMost(currentLoad - 1).coerceAtLeast(1)}",
            modifier = Modifier.padding(8.dp),
            color = Color.Black,
            fontSize = 14.sp
        )
    }
}

@Composable
fun UITickList() {
    // Animation driver for continuous UI thread work (stress test)
    val infiniteTransition = rememberInfiniteTransition(label = "TickTransition")

    val alpha by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1000, easing = FastOutSlowInEasing)
        ),
        label = "AlphaAnimation"
    )
    val color = MaterialTheme.colorScheme.primary.copy(alpha = alpha)

    Canvas(modifier = Modifier.size(100.dp)) {
        // Draw a pulsating circle to visually represent continuous composition
        val radius = size.minDimension / 2 * (0.5f + alpha * 0.5f)
        val center = Offset(size.width / 2, size.height / 2)

        drawCircle(
            color = color,
            radius = radius,
            center = center
        )
        drawCircle(
            color = Color.Gray.copy(alpha = 0.5f),
            radius = size.minDimension / 3,
            center = center
        )
    }
}

@RequiresApi(Build.VERSION_CODES.O)
@Preview(showBackground = true)
@Composable
fun TelemetryLabScreenPreview(){
    TelemetryLabTheme {
        // Preview content requires a mocked ViewModel
    }
}
