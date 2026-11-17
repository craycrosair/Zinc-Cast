package com.zinccast.app

import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.zinccast.app.core.events
import com.zinccast.core.EngineEvent
import com.zinccast.core.MediaSupport
import com.zinccast.core.PlaybackState
import com.zinccast.core.PlaybackStatus
import com.zinccast.core.Renderer
import com.zinccast.core.ZincEngine
import com.zinccast.core.ZincException
import com.zinccast.core.coreVersion
import com.zinccast.core.errorCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Zinc Cast casting screen.
 *
 * The layout and visual design are unchanged from Phase 2. The logic now uses the typed
 * UniFFI API:
 * - Every network operation is a `suspend` call on [lifecycleScope]. Nothing blocks the main
 *   thread, and leaving the screen cancels in-flight work, which drops the Rust futures.
 * - Playback state is driven by engine events, collected only while the screen is STARTED.
 * - Errors are typed [ZincException]s with stable codes.
 * - The Wi-Fi MulticastLock is held only for the duration of an SSDP scan.
 */
class MainActivity : AppCompatActivity() {

    private val engine: ZincEngine get() = (application as ZincApplication).engine

    // UI Elements
    private lateinit var textErrorBanner: TextView
    private lateinit var progressDiscovery: ProgressBar
    private lateinit var btnScan: Button
    private lateinit var textDiscoveryStatus: TextView
    private lateinit var containerDevices: LinearLayout
    private lateinit var textSelectedDevice: TextView
    private lateinit var badgeSelectedStatus: TextView

    private lateinit var editMediaUrl: EditText
    private lateinit var btnPresetBbb: Button
    private lateinit var btnPresetTos: Button
    private lateinit var btnPresetAudio: Button
    private lateinit var btnCastUrl: Button

    private lateinit var badgePlaybackState: TextView
    private lateinit var textTrackTitle: TextView
    private lateinit var seekPlayback: SeekBar
    private lateinit var textPositionTime: TextView
    private lateinit var textDurationTime: TextView
    private lateinit var btnPlay: Button
    private lateinit var btnPause: Button
    private lateinit var btnStop: Button
    private lateinit var btnRefreshStatus: Button

    private lateinit var textRustVersion: TextView
    private lateinit var textRustPing: TextView
    private lateinit var textDeviceAbi: TextView

    private var isUserSeeking = false
    private var lastDurationMs: Long = 0
    private var scanJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        bindViews()
        setupListeners()
        loadDiagnostics()
        restoreState()
        observeEvents()
    }

    private fun bindViews() {
        textErrorBanner = findViewById(R.id.text_error_banner)
        progressDiscovery = findViewById(R.id.progress_discovery)
        btnScan = findViewById(R.id.btn_scan)
        textDiscoveryStatus = findViewById(R.id.text_discovery_status)
        containerDevices = findViewById(R.id.container_devices)
        textSelectedDevice = findViewById(R.id.text_selected_device)
        badgeSelectedStatus = findViewById(R.id.badge_selected_status)

        editMediaUrl = findViewById(R.id.edit_media_url)
        btnPresetBbb = findViewById(R.id.btn_preset_bbb)
        btnPresetTos = findViewById(R.id.btn_preset_tos)
        btnPresetAudio = findViewById(R.id.btn_preset_audio)
        btnCastUrl = findViewById(R.id.btn_cast_url)

        badgePlaybackState = findViewById(R.id.badge_playback_state)
        textTrackTitle = findViewById(R.id.text_track_title)
        seekPlayback = findViewById(R.id.seek_playback)
        textPositionTime = findViewById(R.id.text_position_time)
        textDurationTime = findViewById(R.id.text_duration_time)
        btnPlay = findViewById(R.id.btn_play)
        btnPause = findViewById(R.id.btn_pause)
        btnStop = findViewById(R.id.btn_stop)
        btnRefreshStatus = findViewById(R.id.btn_refresh_status)

        textRustVersion = findViewById(R.id.text_rust_version)
        textRustPing = findViewById(R.id.text_rust_ping)
        textDeviceAbi = findViewById(R.id.text_device_abi)
    }

    private fun setupListeners() {
        btnScan.setOnClickListener { startDiscovery() }

        btnPresetBbb.setOnClickListener {
            editMediaUrl.setText("http://commondatastorage.googleapis.com/gtv-videos-bucket/sample/BigBuckBunny.mp4")
        }

        btnPresetTos.setOnClickListener {
            editMediaUrl.setText("http://commondatastorage.googleapis.com/gtv-videos-bucket/sample/TearsOfSteel.mp4")
        }

        btnPresetAudio.setOnClickListener {
            editMediaUrl.setText("https://actions.google.com/sounds/v1/water/rain_heavy.ogg")
        }

        btnCastUrl.setOnClickListener {
            val url = editMediaUrl.text.toString().trim()
            if (url.isEmpty()) {
                showError("Please enter a valid HTTP/HTTPS media URL")
                return@setOnClickListener
            }
            if (engine.selectedRenderer() == null) {
                showError("Please select a target DLNA MediaRenderer before casting")
                return@setOnClickListener
            }
            castMedia(url)
        }

        btnPlay.setOnClickListener { runAction("Play") { engine.play() } }
        btnPause.setOnClickListener { runAction("Pause") { engine.pause() } }
        btnStop.setOnClickListener { runAction("Stop") { engine.stop() } }
        btnRefreshStatus.setOnClickListener { runAction("Refresh") { engine.refreshStatus() } }

        seekPlayback.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {}

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                isUserSeeking = true
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                isUserSeeking = false
                val percent = seekBar?.progress ?: 0
                if (lastDurationMs > 0) {
                    val targetMs = (lastDurationMs * (percent / 100.0)).toLong()
                    runAction("Seek") { engine.seek(targetMs.toULong()) }
                }
            }
        })
    }

    /** Re-renders state the process-scoped engine already holds (e.g. after rotation). */
    private fun restoreState() {
        val known = engine.renderers()
        if (known.isNotEmpty()) renderDeviceList(known)
        engine.selectedRenderer()?.let { showSelected(it) }
        updatePlaybackUi(engine.playbackStatus())
    }

    private fun observeEvents() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                engine.events().collect { handleEvent(it) }
            }
        }
    }

    private fun handleEvent(event: EngineEvent) {
        when (event) {
            is EngineEvent.RendererDiscovered,
            is EngineEvent.RendererUpdated,
            is EngineEvent.RendererLost -> renderDeviceList(engine.renderers())
            is EngineEvent.RendererConflict ->
                showError("Ignored a second device claiming ${event.id} from ${event.rejectedAddress} (trusted: ${event.trustedAddress})")
            is EngineEvent.PlaybackStateChanged -> updatePlaybackUi(event.status)
            is EngineEvent.PositionUpdated -> updatePosition(event.positionMs.toLong(), event.durationMs?.toLong())
            is EngineEvent.CastFailed -> showError("Cast error: ${event.error.message}")
            is EngineEvent.PlaybackStalled ->
                showError("Renderer stuck in ${event.rawState} for ${event.stalledForMs.toLong() / 1000}s. Try Stop, then cast again.")
            is EngineEvent.MediaSupportAdvisory ->
                if (event.support == MediaSupport.NOT_ADVERTISED) {
                    textDiscoveryStatus.text = "Note: renderer does not advertise ${event.mime}; attempting anyway"
                }
            else -> Unit
        }
    }

    // =========================================================================
    // DLNA Device Discovery
    // =========================================================================

    private fun startDiscovery() {
        if (scanJob?.isActive == true) return
        clearError()
        btnScan.isEnabled = false
        progressDiscovery.visibility = View.VISIBLE
        textDiscoveryStatus.text = "Acquiring multicast lock and scanning SSDP (3s)..."

        scanJob = lifecycleScope.launch {
            // Acquire Wi-Fi MulticastLock strictly during the active discovery window.
            MulticastLockManager.acquire(this@MainActivity)
            try {
                val devices = engine.scan(3000u)
                textDiscoveryStatus.text = "Scan complete: ${devices.size} device(s) found"
                renderDeviceList(devices)
            } catch (e: ZincException) {
                textDiscoveryStatus.text = "Scan error: ${describe(e)}"
                showError(describe(e))
            } finally {
                // Released on success, error and cancellation (screen left).
                MulticastLockManager.release()
                btnScan.isEnabled = true
                progressDiscovery.visibility = View.GONE
            }
        }
    }

    private fun renderDeviceList(devices: List<Renderer>) {
        containerDevices.removeAllViews()

        if (devices.isEmpty()) {
            val emptyText = TextView(this).apply {
                text = "No DLNA MediaRenderers found. Verify TV is on and connected to this Wi-Fi network."
                textSize = 13f
                setTextColor(Color.parseColor("#757575"))
                setPadding(0, 8, 0, 8)
            }
            containerDevices.addView(emptyText)
            return
        }

        for (device in devices) {
            val itemView = layoutInflater.inflate(android.R.layout.simple_list_item_2, containerDevices, false)
            val text1 = itemView.findViewById<TextView>(android.R.id.text1)
            val text2 = itemView.findViewById<TextView>(android.R.id.text2)

            text1.text = device.name
            text1.textSize = 15f
            text1.setTextColor(Color.parseColor("#212121"))

            // Only renderers with a policy-validated AVTransport endpoint are registered.
            text2.text = "${device.manufacturer} ${device.model} • ${device.address} [AVTransport Active]"
            text2.textSize = 12f
            text2.setTextColor(Color.parseColor("#2E7D32"))

            itemView.setOnClickListener { selectDevice(device) }
            containerDevices.addView(itemView)
        }
    }

    private fun selectDevice(device: Renderer) {
        clearError()
        lifecycleScope.launch {
            try {
                showSelected(engine.selectRenderer(device.id))
                engine.refreshStatus()
            } catch (e: ZincException) {
                showError("Failed to select device: ${describe(e)}")
            }
        }
    }

    private fun showSelected(device: Renderer) {
        textSelectedDevice.text = "Target: ${device.name} (${device.address})"
        badgeSelectedStatus.text = "READY"
        badgeSelectedStatus.setBackgroundColor(Color.parseColor("#C8E6C9"))
        badgeSelectedStatus.setTextColor(Color.parseColor("#2E7D32"))
    }

    // =========================================================================
    // Direct Media URL Casting & Transport Control
    // =========================================================================

    private fun castMedia(url: String) {
        clearError()
        btnCastUrl.isEnabled = false
        updatePlaybackBadge("LOADING", Color.parseColor("#1565C0"), Color.parseColor("#E3F2FD"))

        lifecycleScope.launch {
            try {
                engine.cast(url, "Zinc Cast Stream")
                textTrackTitle.text = url
            } catch (e: ZincException) {
                showError("Cast error: ${describe(e)}")
                updatePlaybackBadge("ERROR", Color.parseColor("#C62828"), Color.parseColor("#FFEBEE"))
            } finally {
                btnCastUrl.isEnabled = true
            }
        }
    }

    private fun runAction(actionName: String, action: suspend () -> Unit) {
        clearError()
        lifecycleScope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: ZincException) {
                showError("$actionName failed: ${describe(e)}")
            }
        }
    }

    private fun updatePlaybackUi(status: PlaybackStatus) {
        when (status.state) {
            PlaybackState.PLAYING -> updatePlaybackBadge("PLAYING", Color.parseColor("#2E7D32"), Color.parseColor("#C8E6C9"))
            PlaybackState.PAUSED -> updatePlaybackBadge("PAUSED", Color.parseColor("#F57F17"), Color.parseColor("#FFF9C4"))
            PlaybackState.STOPPED -> updatePlaybackBadge("STOPPED", Color.parseColor("#546E7A"), Color.parseColor("#ECEFF1"))
            PlaybackState.LOADING -> updatePlaybackBadge("LOADING", Color.parseColor("#1565C0"), Color.parseColor("#E3F2FD"))
            PlaybackState.UNKNOWN ->
                if (status.lastError != null) {
                    updatePlaybackBadge("ERROR", Color.parseColor("#C62828"), Color.parseColor("#FFEBEE"))
                } else {
                    updatePlaybackBadge("IDLE", Color.parseColor("#757575"), Color.parseColor("#EEEEEE"))
                }
            PlaybackState.IDLE -> updatePlaybackBadge("IDLE", Color.parseColor("#757575"), Color.parseColor("#EEEEEE"))
        }

        if (!status.mediaUrl.isNullOrEmpty()) {
            textTrackTitle.text = status.mediaTitle ?: status.mediaUrl
        }
        updatePosition(status.positionMs.toLong(), status.durationMs?.toLong())
        status.lastError?.let { showError(it.message) }
    }

    private fun updatePosition(positionMs: Long, durationMs: Long?) {
        textPositionTime.text = formatTime(positionMs / 1000)
        if (durationMs != null && durationMs > 0) {
            lastDurationMs = durationMs
            textDurationTime.text = formatTime(durationMs / 1000)
            if (!isUserSeeking) {
                val progress = ((positionMs.toDouble() / durationMs) * 100).toInt()
                seekPlayback.progress = progress.coerceIn(0, 100)
            }
        }
    }

    private fun updatePlaybackBadge(label: String, textColor: Int, bgColor: Int) {
        badgePlaybackState.text = label
        badgePlaybackState.setTextColor(textColor)
        badgePlaybackState.setBackgroundColor(bgColor)
    }

    private fun formatTime(seconds: Long): String {
        val m = seconds / 60
        val s = seconds % 60
        return String.format("%02d:%02d", m, s)
    }

    // =========================================================================
    // Error Handling
    // =========================================================================

    private fun describe(e: ZincException): String = "${errorCode(e)}: ${e.message}"

    private fun showError(message: String) {
        textErrorBanner.text = message
        textErrorBanner.visibility = View.VISIBLE
    }

    private fun clearError() {
        textErrorBanner.text = ""
        textErrorBanner.visibility = View.GONE
    }

    // =========================================================================
    // Diagnostics
    // =========================================================================

    private fun loadDiagnostics() {
        val primaryAbi = if (Build.SUPPORTED_ABIS.isNotEmpty()) Build.SUPPORTED_ABIS[0] else "Unknown"
        textDeviceAbi.text = "Device Primary ABI: $primaryAbi (API ${Build.VERSION.SDK_INT})"
        textRustVersion.text = "Rust Core Version: ${coreVersion()}"
        textRustPing.text = "Bridge: UniFFI (libzinc_ffi.so) • TLS: Android system trust store"
    }

    // =========================================================================
    // Lifecycle Safety
    // =========================================================================

    override fun onStop() {
        super.onStop()
        // The lock is also released by the scan coroutine's finally block. Releasing here
        // guarantees it whenever the activity leaves the foreground.
        MulticastLockManager.release()
    }
}
