package com.zinccast.app

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.util.Log
import com.zinccast.app.core.AdBlocker
import com.zinccast.app.core.AndroidDirSync
import com.zinccast.app.core.Connectivity
import com.zinccast.app.core.FilePlaylistFs
import com.zinccast.app.core.LegacyMigrator
import com.zinccast.app.core.LiveStorage
import com.zinccast.app.core.MigrationOutcome
import com.zinccast.app.core.PlaylistStore
import com.zinccast.app.core.RustUrlNormalizer
import com.zinccast.app.core.Stores
import com.zinccast.app.core.ZincPlatform
import com.zinccast.app.core.ZincPrefs
import com.zinccast.app.core.queue.QueueRepository
import com.zinccast.app.media.MusicPlayback
import com.zinccast.core.ZincEngine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.Inet4Address

/**
 * Process-scoped owner of the Rust engine and the app's small persistent stores.
 *
 * Startup (docs/ZINC_CAST_STARTUP_AND_LOADING_FINAL_SPEC.md):
 * - [boot] runs the critical path off the main thread: native library load + TLS platform init,
 *   engine construction (Tokio runtime), and the first read of the local stores.
 * - Discovery is never part of boot; MainActivity starts it after the loader has finished.
 * - The result is cached for the process lifetime, so a warm start or activity recreation never
 *   shows the loader again. A failed boot can be retried.
 */
class ZincApplication : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @Volatile
    private var engineRef: ZincEngine? = null
    private var bootDeferred: Deferred<ZincEngine>? = null

    /** Work that goes on without a screen: a film that is converted while a TV plays it. */
    internal fun launchInApp(work: suspend CoroutineScope.() -> Unit) = appScope.launch(block = work)

    /** The engine. Only valid after [boot] has completed ([isEngineReady]). */
    val engine: ZincEngine
        get() = engineRef ?: error("ZincEngine accessed before boot completed")

    val isEngineReady: Boolean get() = engineRef != null

    /** What the engine shares from this phone; every conditional revoke goes through it (DL-31). */
    val phoneShares = com.zinccast.app.media.PhoneShares(object : com.zinccast.app.media.PhoneShares.Backend {
        override fun stopSharing() { engineRef?.stopSharing() }
        override fun isSharing(): Boolean = engineRef?.isSharing() == true
    })

    /** Remembers how far a TV is in a video. */
    val tvPlaces by lazy { com.zinccast.app.media.TvPlaces(this) }

    /** The queue and the sleep timer of the TV outlive the main screen ([com.zinccast.app.cast.TvAlone]). */
    val tvQueue = com.zinccast.app.cast.TvQueue()
    val tvPress = com.zinccast.app.cast.TvPress(android.os.SystemClock::elapsedRealtime)
    val tvSleep = com.zinccast.app.player.SleepTimer()
    /** The channels that Next and Previous go through on the TV. */
    val tvChannels = com.zinccast.app.cast.TvChannels()

    lateinit var prefs: ZincPrefs
        private set
    /** Ad blocking in the Browser. The lists can be downloaded again, so they stay out of backups. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val adBlock by lazy {
        AdBlocker(
            dir = File(noBackupFilesDir, "adblock"),
            choices = prefs,
            scope = appScope,
            io = Dispatchers.IO.limitedParallelism(1),
            ready = { boot().await() },
            download = { url, validators -> boot().await().fetchFilterList(url, validators) },
            isOnline = { Connectivity.isOnline(this) },
        )
    }

    /** What is on, for the live playlist on screen. */
    val guides by lazy {
        com.zinccast.app.core.TvGuides(
            dir = File(filesDir, "live_guides"),
            scope = appScope,
            io = Dispatchers.IO,
            fetch = { url, wanted, from, to -> boot().await().fetchGuide(url, wanted, from, to) },
            isOnline = { Connectivity.isOnline(this) },
        )
    }

    lateinit var stores: Stores
        private set
    lateinit var queues: QueueRepository
        private set
    lateinit var live: LiveStorage
        private set

    @OptIn(ExperimentalCoroutinesApi::class)
    val liveWriter = Dispatchers.IO.limitedParallelism(1)

    /** Favourites, recent channels and the search over all playlists. */
    val liveShelf by lazy { com.zinccast.app.core.LiveShelf({ live }, { stores.recentChannels }, { com.zinccast.app.core.PlaylistSource(it.id, it.title, it.url ?: "file-import:${it.id}") }, liveWriter) }

    val liveReady = CompletableDeferred<MigrationOutcome>()

    @OptIn(ExperimentalCoroutinesApi::class)
    /** Memory pressure: in-memory caches give back what they hold (DL-12). */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // No onLowMemory handler: ComponentCallbacks2 documents it as equivalent to
        // TRIM_MEMORY_COMPLETE, which maps to CLEAR here.
        com.zinccast.app.core.MemoryTrim.onTrimMemory(level)
    }

    override fun onCreate() {
        super.onCreate()
        prefs = ZincPrefs(this)
        // Dark is the approved default; Light and Match system are opt-in (Settings › Appearance).
        androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(ZincPrefs.nightModeFor(prefs.appearance))
        stores = Stores(this)
        queues = QueueRepository.create(
            baseDirFsFactory = { kind ->
                FilePlaylistFs(File(filesDir, "queues/${kind.fileKey}"), AndroidDirSync::sync)
            },
            scope = appScope,
            ioFactory = { Dispatchers.IO.limitedParallelism(1) },
        )
        queues.loadAll()
        MusicPlayback.init(this)
        live = PlaylistStore.forApp(filesDir, AndroidDirSync::sync, log = { Log.i("ZincLive", it) })
    }

    /** Starts (or joins) the boot critical path. Safe to call repeatedly; a failed boot restarts. */
    fun boot(): Deferred<ZincEngine> {
        bootDeferred?.let { existing ->
            if (!existing.isCompleted || existing.getCompletionExceptionOrNull() == null) return existing
        }
        val result = CompletableDeferred<ZincEngine>()
        bootDeferred = result
        appScope.launch {
            try {
                val engine = withContext(Dispatchers.Default) {
                    ZincPlatform.init(this@ZincApplication)
                    val e = ZincEngine()
                    stores.warmUp()
                    e
                }
                engineRef = engine
                registerWifiCallback()
                result.complete(engine)

                appScope.launch(liveWriter) {
                    try {
                        val outcome = LegacyMigrator(
                            fs = live.fs,
                            legacyFs = live.legacyFs,
                            store = live.store,
                            cache = live.cache,
                            normalizer = RustUrlNormalizer(),
                            log = { Log.i("ZincLive", it) },
                        ).run()
                        val typeAndCounts = when (outcome) {
                            is MigrationOutcome.Migrated -> "Migrated(carried=${outcome.carried}, unsupp=${outcome.unsupportedScheme}, tooLong=${outcome.tooLong}, malformed=${outcome.malformed}, unavFavs=${outcome.unavailableFavorites})"
                            is MigrationOutcome.NoLegacy -> "NoLegacy"
                            is MigrationOutcome.AlreadyMigrated -> "AlreadyMigrated"
                            is MigrationOutcome.Deferred -> "Deferred"
                            is MigrationOutcome.Unreadable -> "Unreadable"
                            is MigrationOutcome.KeptLegacyFile -> "KeptLegacyFile"
                            is MigrationOutcome.Failed -> "Failed(step=${outcome.step})"
                        }
                        Log.i(TAG, "Live migration outcome: $typeAndCounts")
                        liveReady.complete(outcome)
                    } catch (t: Throwable) {
                        Log.e(TAG, "Live migration error: ${t.javaClass.simpleName}")
                        runCatching { live.store.load() }
                        liveReady.complete(MigrationOutcome.Failed("boot", t, null))
                    }
                }
            } catch (t: Throwable) {
                Log.e(TAG, "Boot failed", t)
                result.completeExceptionally(t)
            }
        }
        return result
    }

    private fun registerWifiCallback() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .build()
        cm.registerNetworkCallback(request, object : ConnectivityManager.NetworkCallback() {
            override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) {
                val ipv4 = lp.linkAddresses
                    .map { it.address }
                    .firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
                    ?.hostAddress
                report(true, ipv4)
            }

            override fun onLost(network: Network) {
                report(false, null)
            }
        })
    }

    private fun report(available: Boolean, ipv4: String?) {
        try {
            engineRef?.notifyNetworkChanged(available, ipv4)
        } catch (e: Exception) {
            Log.w(TAG, "notifyNetworkChanged failed: ${e.message}")
        }
    }

    companion object {
        private const val TAG = "ZincApplication"
    }
}

val Context.zinc: ZincApplication get() = applicationContext as ZincApplication
