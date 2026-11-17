package com.zinccast.app

/**
 * Discovered DLNA MediaRenderer data model.
 */
data class DiscoveredDevice(
    val udn: String,
    val friendlyName: String,
    val manufacturer: String,
    val modelName: String,
    val ip: String,
    val location: String,
    val avTransportUrl: String?,
    val renderingControlUrl: String?
) {
    val isCastable: Boolean get() = !avTransportUrl.isNullOrEmpty()
}

/**
 * Playback status reported by the Rust core.
 */
data class PlaybackStatus(
    val state: String,
    val rawTransportState: String,
    val mediaUrl: String?,
    val mediaTitle: String?,
    val positionMs: Long,
    val durationMs: Long?,
    val errorMessage: String?
) {
    val isPlaying: Boolean get() = state == "Playing"
    val isPaused: Boolean get() = state == "Paused"
    val isStopped: Boolean get() = state == "Stopped" || state == "Idle"
    val isError: Boolean get() = state == "Error" || !errorMessage.isNullOrEmpty()
}

/**
 * Action execution result from the Rust core.
 */
data class ActionResult(
    val ok: Boolean,
    val error: String? = null
)

/**
 * Discovery execution result from the Rust core.
 */
data class DiscoveryResult(
    val ok: Boolean,
    val devices: List<DiscoveredDevice>,
    val error: String? = null
)

/**
 * Lightweight, zero-dependency JSON parser.
 *
 * Ensures 100% identical parsing behaviour on both Android ART and JVM test runners
 * without relying on Android SDK stubs or external JARs.
 */
internal object MiniJson {
    fun parse(json: String): Any? {
        val trimmed = json.trim()
        val pos = IntArray(1) { 0 }
        return parseValue(trimmed, pos)
    }

    private fun skipWhitespace(s: String, pos: IntArray) {
        while (pos[0] < s.length && s[pos[0]].isWhitespace()) {
            pos[0]++
        }
    }

    private fun parseValue(s: String, pos: IntArray): Any? {
        skipWhitespace(s, pos)
        if (pos[0] >= s.length) return null
        return when (s[pos[0]]) {
            '{' -> parseObject(s, pos)
            '[' -> parseArray(s, pos)
            '"' -> parseString(s, pos)
            't', 'f' -> parseBoolean(s, pos)
            'n' -> parseNull(s, pos)
            else -> parseNumber(s, pos)
        }
    }

    private fun parseObject(s: String, pos: IntArray): Map<String, Any?> {
        val map = mutableMapOf<String, Any?>()
        pos[0]++ // skip '{'
        while (pos[0] < s.length) {
            skipWhitespace(s, pos)
            if (pos[0] < s.length && s[pos[0]] == '}') {
                pos[0]++
                break
            }
            val key = parseString(s, pos)
            skipWhitespace(s, pos)
            if (pos[0] < s.length && s[pos[0]] == ':') pos[0]++
            val value = parseValue(s, pos)
            map[key] = value
            skipWhitespace(s, pos)
            if (pos[0] < s.length && s[pos[0]] == ',') pos[0]++
        }
        return map
    }

    private fun parseArray(s: String, pos: IntArray): List<Any?> {
        val list = mutableListOf<Any?>()
        pos[0]++ // skip '['
        while (pos[0] < s.length) {
            skipWhitespace(s, pos)
            if (pos[0] < s.length && s[pos[0]] == ']') {
                pos[0]++
                break
            }
            list.add(parseValue(s, pos))
            skipWhitespace(s, pos)
            if (pos[0] < s.length && s[pos[0]] == ',') pos[0]++
        }
        return list
    }

    private fun parseString(s: String, pos: IntArray): String {
        skipWhitespace(s, pos)
        if (pos[0] >= s.length || s[pos[0]] != '"') return ""
        pos[0]++ // skip opening quote
        val sb = StringBuilder()
        while (pos[0] < s.length) {
            val c = s[pos[0]++]
            if (c == '"') break
            if (c == '\\' && pos[0] < s.length) {
                when (val esc = s[pos[0]++]) {
                    '"' -> sb.append('"')
                    '\\' -> sb.append('\\')
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    't' -> sb.append('\t')
                    else -> sb.append(esc)
                }
            } else {
                sb.append(c)
            }
        }
        return sb.toString()
    }

    private fun parseBoolean(s: String, pos: IntArray): Boolean {
        return if (s.startsWith("true", pos[0])) {
            pos[0] += 4
            true
        } else {
            pos[0] += 5
            false
        }
    }

    private fun parseNull(s: String, pos: IntArray): Any? {
        pos[0] += 4
        return null
    }

    private fun parseNumber(s: String, pos: IntArray): Number {
        val start = pos[0]
        while (pos[0] < s.length && (s[pos[0]].isDigit() || s[pos[0]] == '-' || s[pos[0]] == '.' || s[pos[0]] == 'e' || s[pos[0]] == 'E' || s[pos[0]] == '+')) {
            pos[0]++
        }
        val sub = s.substring(start, pos[0])
        return if (sub.contains('.')) sub.toDoubleOrNull() ?: 0.0 else sub.toLongOrNull() ?: 0L
    }
}

/**
 * ZincCore — Strongly-typed Kotlin bridge interface to the shared Rust core library (`libzinc_core.so`).
 */
object ZincCore {

    private val libraryLoaded: Boolean

    init {
        libraryLoaded = try {
            System.loadLibrary("zinc_core")
            true
        } catch (e: UnsatisfiedLinkError) {
            System.err.println("ZincCore: Failed to load native library zinc_core: ${e.message}")
            false
        }
    }

    /**
     * Checks if the native `zinc_core` library was successfully loaded.
     */
    fun isLoaded(): Boolean = libraryLoaded

    // =========================================================================
    // Phase 1 Baseline Diagnostic APIs
    // =========================================================================

    fun getVersion(): String {
        checkLoaded()
        return nativeGetVersion()
    }

    fun ping(nonce: Long): Long {
        checkLoaded()
        return nativePing(nonce)
    }

    fun formatGreeting(caller: String): String {
        checkLoaded()
        return nativeFormatGreeting(caller)
    }

    fun getCoreInfo(): String {
        checkLoaded()
        return nativeGetCoreInfo()
    }

    // =========================================================================
    // Phase 2 DLNA Device Discovery APIs
    // =========================================================================

    /**
     * Initiates SSDP discovery scan and parses results.
     */
    fun startDiscovery(timeoutSecs: Int = 3): DiscoveryResult {
        checkLoaded()
        val jsonStr = nativeStartDiscovery(timeoutSecs)
        return try {
            val root = MiniJson.parse(jsonStr) as? Map<*, *> ?: emptyMap<String, Any?>()
            val ok = (root["ok"] as? Boolean) ?: false
            val error = (root["error"] as? String)?.takeIf { it.isNotEmpty() }
            val devicesRaw = root["devices"] as? List<*> ?: emptyList<Any?>()
            val devices = parseDeviceList(devicesRaw)
            DiscoveryResult(ok, devices, error)
        } catch (e: Exception) {
            DiscoveryResult(false, emptyList(), "Failed to parse discovery response: ${e.message}")
        }
    }

    /**
     * Returns the currently active discovered devices from the Rust registry.
     */
    fun getDiscoveredDevices(): List<DiscoveredDevice> {
        checkLoaded()
        val jsonStr = nativeGetDiscoveredDevices()
        return try {
            val root = MiniJson.parse(jsonStr) as? Map<*, *> ?: emptyMap<String, Any?>()
            val devicesRaw = root["devices"] as? List<*> ?: emptyList<Any?>()
            parseDeviceList(devicesRaw)
        } catch (e: Exception) {
            emptyList()
        }
    }

    /**
     * Selects a device by its UDN as the active target for casting.
     */
    fun selectDevice(udn: String): ActionResult {
        checkLoaded()
        val jsonStr = nativeSelectDevice(udn)
        return parseActionResult(jsonStr)
    }

    /**
     * Returns the currently selected device, or null if none is selected.
     */
    fun getSelectedDevice(): DiscoveredDevice? {
        checkLoaded()
        val jsonStr = nativeGetSelectedDevice()
        return try {
            val root = MiniJson.parse(jsonStr) as? Map<*, *> ?: return null
            val devMap = root["device"] as? Map<*, *> ?: return null
            parseDevice(devMap)
        } catch (e: Exception) {
            null
        }
    }

    // =========================================================================
    // Phase 2 Direct URL Casting & AVTransport Control APIs
    // =========================================================================

    /**
     * Casts a direct media URL to the selected DLNA MediaRenderer.
     */
    fun castUrl(url: String, title: String? = null): ActionResult {
        checkLoaded()
        val jsonStr = nativeCastUrl(url, title ?: "")
        return parseActionResult(jsonStr)
    }

    fun play(): ActionResult {
        checkLoaded()
        val jsonStr = nativePlay()
        return parseActionResult(jsonStr)
    }

    fun pause(): ActionResult {
        checkLoaded()
        val jsonStr = nativePause()
        return parseActionResult(jsonStr)
    }

    fun stop(): ActionResult {
        checkLoaded()
        val jsonStr = nativeStop()
        return parseActionResult(jsonStr)
    }

    fun seek(positionMs: Long): ActionResult {
        checkLoaded()
        val jsonStr = nativeSeek(positionMs)
        return parseActionResult(jsonStr)
    }

    fun getPlaybackStatus(): PlaybackStatus {
        checkLoaded()
        val jsonStr = nativeGetPlaybackStatus()
        return parsePlaybackStatus(jsonStr)
    }

    fun refreshPlaybackStatus(): PlaybackStatus {
        checkLoaded()
        val jsonStr = nativeRefreshPlaybackStatus()
        return parsePlaybackStatus(jsonStr)
    }

    fun setVolume(volume: Int): ActionResult {
        checkLoaded()
        val jsonStr = nativeSetVolume(volume)
        return parseActionResult(jsonStr)
    }

    fun getVolume(): Int {
        checkLoaded()
        return nativeGetVolume()
    }

    // =========================================================================
    // Parsing Helpers
    // =========================================================================

    private fun parseActionResult(jsonStr: String): ActionResult {
        return try {
            val root = MiniJson.parse(jsonStr) as? Map<*, *> ?: emptyMap<String, Any?>()
            val ok = (root["ok"] as? Boolean) ?: false
            val error = (root["error"] as? String)?.takeIf { it.isNotEmpty() }
            ActionResult(ok, error)
        } catch (e: Exception) {
            ActionResult(false, e.message)
        }
    }

    private fun parsePlaybackStatus(jsonStr: String): PlaybackStatus {
        return try {
            val root = MiniJson.parse(jsonStr) as? Map<*, *> ?: emptyMap<String, Any?>()
            val statusMap = (root["status"] as? Map<*, *>) ?: root
            val state = (statusMap["state"] as? String) ?: "Idle"
            val rawState = (statusMap["raw_transport_state"] as? String) ?: "NO_MEDIA_PRESENT"
            val mediaUrl = (statusMap["media_url"] as? String)?.takeIf { it.isNotEmpty() }
            val mediaTitle = (statusMap["media_title"] as? String)?.takeIf { it.isNotEmpty() }
            val positionMs = (statusMap["position_ms"] as? Number)?.toLong() ?: 0L
            val durationMs = (statusMap["duration_ms"] as? Number)?.toLong()
            val errorMsg = (statusMap["error_message"] as? String)?.takeIf { it.isNotEmpty() }
                ?: (root["error"] as? String)?.takeIf { it.isNotEmpty() }

            PlaybackStatus(state, rawState, mediaUrl, mediaTitle, positionMs, durationMs, errorMsg)
        } catch (e: Exception) {
            PlaybackStatus("Error", "UNKNOWN", null, null, 0L, null, e.message)
        }
    }

    private fun parseDeviceList(rawList: List<*>): List<DiscoveredDevice> {
        val list = mutableListOf<DiscoveredDevice>()
        for (item in rawList) {
            val map = item as? Map<*, *> ?: continue
            list.add(parseDevice(map))
        }
        return list
    }

    private fun parseDevice(map: Map<*, *>): DiscoveredDevice {
        return DiscoveredDevice(
            udn = (map["udn"] as? String) ?: "",
            friendlyName = (map["friendly_name"] as? String) ?: "Unknown Renderer",
            manufacturer = (map["manufacturer"] as? String) ?: "",
            modelName = (map["model_name"] as? String) ?: "",
            ip = (map["ip"] as? String) ?: "",
            location = (map["location"] as? String) ?: "",
            avTransportUrl = (map["av_transport_url"] as? String)?.takeIf { it.isNotEmpty() },
            renderingControlUrl = (map["rendering_control_url"] as? String)?.takeIf { it.isNotEmpty() }
        )
    }

    private fun checkLoaded() {
        if (!libraryLoaded) {
            throw IllegalStateException("Native library 'zinc_core' is not loaded.")
        }
    }

    // =========================================================================
    // Native JNI declarations
    // =========================================================================

    @JvmStatic
    private external fun nativeGetVersion(): String

    @JvmStatic
    private external fun nativePing(nonce: Long): Long

    @JvmStatic
    private external fun nativeFormatGreeting(caller: String): String

    @JvmStatic
    private external fun nativeGetCoreInfo(): String

    @JvmStatic
    private external fun nativeStartDiscovery(timeoutSecs: Int): String

    @JvmStatic
    private external fun nativeGetDiscoveredDevices(): String

    @JvmStatic
    private external fun nativeSelectDevice(udn: String): String

    @JvmStatic
    private external fun nativeGetSelectedDevice(): String

    @JvmStatic
    private external fun nativeCastUrl(url: String, title: String): String

    @JvmStatic
    private external fun nativePlay(): String

    @JvmStatic
    private external fun nativePause(): String

    @JvmStatic
    private external fun nativeStop(): String

    @JvmStatic
    private external fun nativeSeek(positionMs: Long): String

    @JvmStatic
    private external fun nativeGetPlaybackStatus(): String

    @JvmStatic
    private external fun nativeRefreshPlaybackStatus(): String

    @JvmStatic
    private external fun nativeSetVolume(volume: Int): String

    @JvmStatic
    private external fun nativeGetVolume(): Int
}
