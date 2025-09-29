# HIPER Android Performance Mini-Assignment: Telemetry Lab  

This project demonstrates:  
- **Compute-intensive background execution**  
- **Real-time performance instrumentation (JankStats)**  
- **System-aware adaptivity (Battery Saver)**  

---

## 1. Threading & Backpressure Approach  

### Threading Model  
- **UI Thread**  
  - Hosts the **Jetpack Compose UI**  
  - Runs the **JankStatsManager**, which passively monitors frame rendering performance  

- **Service Thread**  
  - Runs the `InferencePipelineService` (managed by the OS)  

- **Default Dispatcher (Worker Threads)**  
  - The heavy computation loop (`2048 × 2048` array convolution) executes here via:  
    ```kotlin
    CoroutineScope(Dispatchers.Default)
    ```  
  - Keeps CPU-intensive work off the Service Thread → prevents freezing  

---

### Backpressure & Adaptive Approach  

We treat **system power constraints** as a form of **backpressure**.  

- **Detection**  
  - Continuously checks system state with:  
    ```kotlin
    PowerManager.isPowerSaveMode
    ```

- **Adaptation (Two-Fold)**  
  When **Battery Saver = ON**, the service applies:  
  1. **Frequency Reduction** → Loop execution halved from **20 Hz (50 ms delay)** → **10 Hz (100 ms delay)**  
  2. **Load Reduction** → Compute intensity reduced by one level (**Load N → Load N−1**)  
     - Minimum load floor = **1**  

- **Communication**  
  - `ServiceCommChannel (SharedFlow)` ensures:  
    - Instant, reliable, low-latency notification of state changes  
    - Immediate UI updates in the **ViewModel**  

---

## 2. Rationale: FGS vs. WorkManager  

### Foreground Service (FGS) – **Chosen**  
### WorkManager – **Rejected**  

| **Requirement** | **FGS (Chosen) Rationale** | **WorkManager (Rejected) Rationale** |
|-----------------|-----------------------------|---------------------------------------|
| **High Frequency (20 Hz)** | ✅ Precise, reliable scheduling with `coroutine delay()` → essential for “active pipeline” feel | ❌ Designed for deferred, opportunistic work → no guarantee of high-frequency execution |
| **Real-Time Instrumentation (Jank)** | ✅ Lifecycle tightly syncs with `JankStatsManager.resumeTracking()` → Jank data only when pipeline is active | ❌ Job scheduling managed by OS → makes external instrumentation sync difficult |
| **User-Visible State** | ✅ Provides **mandatory user-visible notification** (Hz/Load status in real-time) | ❌ Silent execution by default → limited visibility, less control |

---

## 📌 Key Takeaways  
- **Foreground Service** ensures **continuous, reliable, high-frequency execution**.  
- **Battery Saver adaptivity** prevents wasteful computation under power constraints.  
- **SharedFlow channel** guarantees **instantaneous state sync** between service and UI.  
