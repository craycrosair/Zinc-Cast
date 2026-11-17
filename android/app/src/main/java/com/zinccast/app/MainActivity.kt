package com.zinccast.app

import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.util.concurrent.Executors

/**
 * Zinc Cast Native Android Casting Activity (Phase 2).
 *
 * Implements DLNA SSDP device discovery, device selection, direct URL casting,
 * AVTransport playback controls, and lifecycle-safe Wi-Fi MulticastLock handling.
 */
class MainActivity : AppCompatActivity() {

    private val bgExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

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

    private var selectedDeviceUdn: String? = null
    private var isUserSeeking = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        bindViews()
        setupListeners()
        loadDiagnostics()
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
            if (selectedDeviceUdn == null) {
                showError("Please select a target DLNA MediaRenderer before casting")
                return@setOnClickListener
            }
            castMedia(url)
        }

        btnPlay.setOnClickListener { executeTransportAction("Play") { ZincCore.play() } }
        btnPause.setOnClickListener { executeTransportAction("Pause") { ZincCore.pause() } }
        btnStop.setOnClickListener { executeTransportAction("Stop") { ZincCore.stop() } }
        btnRefreshStatus.setOnClickListener { refreshPlaybackStatus() }

        seekPlayback.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {}

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                isUserSeeking = true
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                isUserSeeking = false
                val percent = seekBar?.progress ?: 0
                val durationMs = parseDurationFromLabel()
                if (durationMs > 0) {
                    val targetMs = (durationMs * (percent / 100.0)).toLong()
                    executeTransportAction("Seek") { ZincCore.seek(targetMs) }
                }
            }
        })
    }

    // =========================================================================
    // DLNA Device Discovery
    // =========================================================================

    private fun startDiscovery() {
        clearError()
        btnScan.isEnabled = false
        progressDiscovery.visibility = View.VISIBLE
        textDiscoveryStatus.text = "Acquiring multicast lock and scanning SSDP (3s)..."

        bgExecutor.execute {
            // Acquire Wi-Fi MulticastLock strictly during active discovery window
            val lockAcquired = MulticastLockManager.acquire(this@MainActivity)

            try {
                val result = ZincCore.startDiscovery(3)

                mainHandler.post {
                    btnScan.isEnabled = true
                    progressDiscovery.visibility = View.GONE

                    if (result.ok) {
                        textDiscoveryStatus.text = "Scan complete: ${result.devices.size} device(s) found"
                        renderDeviceList(result.devices)
                    } else {
                        val errMsg = result.error ?: "Discovery failed"
                        textDiscoveryStatus.text = "Scan error: $errMsg"
                        showError(errMsg)
                    }
                }
            } catch (e: Exception) {
                mainHandler.post {
                    btnScan.isEnabled = true
                    progressDiscovery.visibility = View.GONE
                    showError("Discovery error: ${e.message}")
                }
            } finally {
                // Guaranteed release on success, timeout, or error
                MulticastLockManager.release()
            }
        }
    }

    private fun renderDeviceList(devices: List<DiscoveredDevice>) {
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

            text1.text = device.friendlyName
            text1.textSize = 15f
            text1.setTextColor(Color.parseColor("#212121"))

            val statusTag = if (device.isCastable) "[AVTransport Active]" else "[No AVTransport]"
            text2.text = "${device.manufacturer} ${device.modelName} • ${device.ip} $statusTag"
            text2.textSize = 12f
            text2.setTextColor(if (device.isCastable) Color.parseColor("#2E7D32") else Color.parseColor("#C62828"))

            itemView.setOnClickListener {
                selectDevice(device)
            }

            containerDevices.addView(itemView)
        }
    }

    private fun selectDevice(device: DiscoveredDevice) {
        clearError()
        bgExecutor.execute {
            val result = ZincCore.selectDevice(device.udn)
            mainHandler.post {
                if (result.ok) {
                    selectedDeviceUdn = device.udn
                    textSelectedDevice.text = "Target: ${device.friendlyName} (${device.ip})"
                    badgeSelectedStatus.text = "READY"
                    badgeSelectedStatus.setBackgroundColor(Color.parseColor("#C8E6C9"))
                    badgeSelectedStatus.setTextColor(Color.parseColor("#2E7D32"))
                    refreshPlaybackStatus()
                } else {
                    showError("Failed to select device: ${result.error}")
                }
            }
        }
    }

    // =========================================================================
    // Direct Media URL Casting & Transport Control
    // =========================================================================

    private fun castMedia(url: String) {
        clearError()
        btnCastUrl.isEnabled = false
        updatePlaybackBadge("LOADING", Color.parseColor("#1565C0"), Color.parseColor("#E3F2FD"))

        bgExecutor.execute {
            val result = ZincCore.castUrl(url, "Zinc Cast Stream")
            mainHandler.post {
                btnCastUrl.isEnabled = true
                if (result.ok) {
                    textTrackTitle.text = url
                    refreshPlaybackStatus()
                } else {
                    showError("Cast error: ${result.error}")
                    updatePlaybackBadge("ERROR", Color.parseColor("#C62828"), Color.parseColor("#FFEBEE"))
                }
            }
        }
    }

    private fun executeTransportAction(actionName: String, action: () -> ActionResult) {
        clearError()
        bgExecutor.execute {
            val result = action()
            mainHandler.post {
                if (result.ok) {
                    refreshPlaybackStatus()
                } else {
                    showError("$actionName failed: ${result.error}")
                }
            }
        }
    }

    private fun refreshPlaybackStatus() {
        bgExecutor.execute {
            val status = ZincCore.refreshPlaybackStatus()
            mainHandler.post {
                updatePlaybackUi(status)
            }
        }
    }

    private fun updatePlaybackUi(status: PlaybackStatus) {
        val state = status.state.uppercase()
        when (state) {
            "PLAYING" -> updatePlaybackBadge("PLAYING", Color.parseColor("#2E7D32"), Color.parseColor("#C8E6C9"))
            "PAUSED" -> updatePlaybackBadge("PAUSED", Color.parseColor("#F57F17"), Color.parseColor("#FFF9C4"))
            "STOPPED" -> updatePlaybackBadge("STOPPED", Color.parseColor("#546E7A"), Color.parseColor("#ECEFF1"))
            "LOADING" -> updatePlaybackBadge("LOADING", Color.parseColor("#1565C0"), Color.parseColor("#E3F2FD"))
            "ERROR" -> updatePlaybackBadge("ERROR", Color.parseColor("#C62828"), Color.parseColor("#FFEBEE"))
            else -> updatePlaybackBadge("IDLE", Color.parseColor("#757575"), Color.parseColor("#EEEEEE"))
        }

        if (!status.mediaUrl.isNullOrEmpty()) {
            textTrackTitle.text = status.mediaTitle ?: status.mediaUrl
        }

        val posSecs = status.positionMs / 1000
        textPositionTime.text = formatTime(posSecs)

        if (status.durationMs != null && status.durationMs > 0) {
            val durSecs = status.durationMs / 1000
            textDurationTime.text = formatTime(durSecs)
            if (!isUserSeeking) {
                val progress = ((status.positionMs.toDouble() / status.durationMs) * 100).toInt()
                seekPlayback.progress = progress.coerceIn(0, 100)
            }
        }

        if (status.isError && !status.errorMessage.isNullOrEmpty()) {
            showError(status.errorMessage)
        }
    }

    private fun updatePlaybackBadge(label: String, textColor: Int, bgColor: Int) {
        badgePlaybackState.text = label
        badgePlaybackState.setTextColor(textColor)
        badgePlaybackState.setBackgroundColor(bgColor)
    }

    private fun parseDurationFromLabel(): Long {
        val label = textDurationTime.text.toString()
        val parts = label.split(":")
        if (parts.size == 2) {
            val m = parts[0].toLongOrNull() ?: 0L
            val s = parts[1].toLongOrNull() ?: 0L
            return (m * 60 + s) * 1000
        }
        return 0L
    }

    private fun formatTime(seconds: Long): String {
        val m = seconds / 60
        val s = seconds % 60
        return String.format("%02d:%02d", m, s)
    }

    // =========================================================================
    // Error Handling
    // =========================================================================

    private fun showError(message: String) {
        textErrorBanner.text = message
        textErrorBanner.visibility = View.VISIBLE
    }

    private fun clearError() {
        textErrorBanner.text = ""
        textErrorBanner.visibility = View.GONE
    }

    // =========================================================================
    // Diagnostics (Phase 1 Baseline)
    // =========================================================================

    private fun loadDiagnostics() {
        val primaryAbi = if (Build.SUPPORTED_ABIS.isNotEmpty()) Build.SUPPORTED_ABIS[0] else "Unknown"
        textDeviceAbi.text = "Device Primary ABI: $primaryAbi (API ${Build.VERSION.SDK_INT})"

        if (ZincCore.isLoaded()) {
            try {
                val version = ZincCore.getVersion()
                textRustVersion.text = "Rust Core Version: $version"

                val testNonce = 0x1234567890ABCDEFL
                val pingResponse = ZincCore.ping(testNonce)
                val expectedResponse = testNonce xor 0x5A17CA5700000001L
                val pingSuccess = pingResponse == expectedResponse
                textRustPing.text = "Rust Ping: input=0x${testNonce.toString(16)}, output=0x${pingResponse.toString(16)} (Verified=$pingSuccess)"
            } catch (e: Exception) {
                textRustVersion.text = "Error calling Rust core: ${e.message}"
            }
        } else {
            textRustVersion.text = "Error: Native library libzinc_core.so could not be loaded."
        }
    }

    // =========================================================================
    // Lifecycle Safety
    // =========================================================================

    override fun onStop() {
        super.onStop()
        // Guarantees multicast lock release whenever activity leaves foreground
        MulticastLockManager.release()
    }

    override fun onDestroy() {
        super.onDestroy()
        MulticastLockManager.release()
        bgExecutor.shutdown()
    }
}
