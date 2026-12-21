package com.K1rAQu.Machlator

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Launcher. Five tabs:
 *   GAME     — start, picture (render size, widescreen, FPS limit), shader cache;
 *   GRAPHICS — Vulkan driver, GPU Turbo, frame generation (LSFG), a note on the in-game graphics presets;
 *   SYSTEM   — file access, game folder (its logs/ subfolder holds the logs) and the game file check, in-game HUD /
 *              on-screen controller, about;
 *   DEBUG    — everything that exists for diagnosing a run (time-limited run, debug logs, Turnip / ir3 flags), behind
 *              one switch: off = the game starts as if none of it was set;
 *   LOGS     — the last log.
 * The interface is English by default; the EN / RU switch in the top bar changes it (L10n) and rebuilds the activity.
 */
class MainActivity : Activity() {
    companion object {
        private const val REQ_MANAGE_STORAGE = 1001
        private const val REQ_EXPORT_LOG = 1003
        private const val REQ_EXPORT_LAYOUT = 1004
        private const val REQ_IMPORT_LAYOUT = 1005
                // "_v2": the tab order changed in 0.1.98 (an old index would open another page).
        private const val KEY_UI_TAB = "ui_tab_v2"
        /** The executable "Start" opens in a bundle with several (absolute path); absent = ask. */
        private const val KEY_LAUNCH_TARGET = "launch_target"
        private const val KEY_STEAM_MODE = "steam_mode"
        /** The player set "Start with Steam" themselves; until then it follows the default (on for a Steam install). */
        private const val KEY_STEAM_MODE_CHOSEN = "steam_mode_chosen"
        private const val KEY_DEBUG_CLEANUP_1208 = "debug_cleanup_20261208"  // once: every debugging switch off

        /** GameLibrary id of the game this screen is for; without it the game opened last. */
        const val EXTRA_GAME_ID = "game_id"
        /** Set by the library's Play button after its confirmation: the page starts the game once it is built. */
        const val EXTRA_AUTOSTART = "autostart"

        private val TABS: List<Pair<Icon, String>>
            get() = listOf(Icon.PLAY to str(R.string.game_2), Icon.DISPLAY to str(R.string.graphics),
                Icon.CHIP to str(R.string.system), Icon.BUG to str(R.string.debug), Icon.LOG to str(R.string.logs))
        private const val TAB_PLAY = 0
        private const val TAB_GFX = 1
        private const val TAB_SYSTEM = 2
        private const val TAB_DEBUG = 3
        private const val TAB_LOGS = 4

        /** RAM the kernel manages, MiB (/proc/meminfo MemTotal: a little under the advertised size), 0 = unreadable. */
        private val DEVICE_RAM_MB: Int by lazy {
            try {
                File("/proc/meminfo").useLines { lines ->
                    lines.first { it.startsWith("MemTotal:") }.split(Regex("\\s+"))[1].toLong() / 1024
                }.toInt()
            } catch (_: Exception) {
                0
            }
        }

        /**
         * "Memory the game sees" choices, MiB (0 = the device's real RAM). Only sizes below the phone's own RAM: an
         * 8 GB phone (~7.4 GiB managed) is not offered "8 GB", which would be more than it has.
         */
        private val GAME_RAM_OPTIONS_MB: List<Int>
            get() = listOf(0) + listOf(8192, 6144, 4096).filter { DEVICE_RAM_MB == 0 || it < DEVICE_RAM_MB }
        private val GAME_RAM_LABELS: List<String>
            get() = GAME_RAM_OPTIONS_MB.map { if (it == 0) str(R.string.auto) else str(R.string.gb_2, it / 1024) }
    }

    private lateinit var ui: UiKit
    /** The game this screen is for (set first thing in onCreate; the activity finishes when there is none). */
    private lateinit var game: GameEntry
    private fun gameExe(): File = File(game.exePath)

    /** True if the game bundles the Steam API: detected by [MacBundles.inspect], known from the store, or found on disk. */
    private fun hasSteamApi(): Boolean {
        if (!::game.isInitialized) return false
        if (game.store == "Steam" || game.installedBy == "steam") return true
        val contents = File(game.appDir, "Contents")
        if (File(contents, "MacOS/steam_appid.txt").exists()) return true
        if (File(contents, "Game/steam_appid.txt").exists()) return true
        fun hasSteamLib(dir: File) = dir.listFiles()?.any {
            val n = it.name.lowercase(Locale.ROOT)
            n == "steam_api.bundle" || n == "libsteam_api.dylib"
        } == true
        for (d in listOf("PlugIns", "Frameworks", "MacOS")) if (hasSteamLib(File(contents, d))) return true
        val game = File(contents, "Game")
        if (game.isDirectory) for (inner in game.listFiles().orEmpty()) {
            if (!inner.name.endsWith(".app")) continue
            val ic = File(inner, "Contents")
            for (d in listOf("PlugIns", "Frameworks", "MacOS")) if (hasSteamLib(File(ic, d))) return true
        }
        return false
    }

    /** The Discord SDK library the game bundles next to its executable or in its Frameworks, null when none. */
    private fun discordSdkLibrary(): String? {
        val contents = File(game.appDir, "Contents")
        for (dir in listOf(File(contents, "MacOS"), File(contents, "Frameworks"))) {
            dir.listFiles()?.firstOrNull { f ->
                val n = f.name.lowercase(Locale.ROOT)
                n.contains("discord") && n.endsWith(".dylib")
            }?.let { return it.name }
        }
        return null
    }

    // Persistent state (SharedPreferences: only the launcher writes these)
    private var renderHeight = GameActivity.DEFAULT_RENDER_HEIGHT
    private var textureChoice: Int? = null      // RuntimeVars.TEXTURE_SIDES; null = not chosen by the player
    private var sparseChoice: Boolean? = null   // only for a game with a memory profile; null = not chosen
    private var alarmSec = 0
    private var driverId = DriverStore.SYSTEM_ID
    private val tuFlags = mutableSetOf<String>()
    private var tuAutotune = ""
    private var ir3Debug = ""
    private var debugMode = false
    private var debugLog = false
    private var shaderDebug = false
    private var gpuBreadcrumbs = false
    private var splitDraws = MachlatorJni.SPLIT_DRAWS_AUTO  // Debug: split large indexed draws (Auto / Off / On)
    private var perfDiag = false
    private var abFlags = 0  // MachlatorJni.AB_*: old code paths for A/B runs (debug mode only)
    /** Memory the game is told the machine has, MiB; 0 = the device's real RAM. This game's own (LiveSettings). */
    private var gameRamMb: Int
        get() = live.gameRamMb.let { if (it in GAME_RAM_OPTIONS_MB) it else 0 }
        set(v) {
            live.gameRamMb = v
        }
    private var discordStub = true
    private var steamDrmFree = false
    /** Mac App Store game: the en0 address of the Mac it was downloaded on (RunnerConfig::mac_address); "" = none. */
    private var macAddress = ""
    /** True if the bundle is known to check a Mac App Store receipt (observed exit(173) even without _MASReceipt). */
    private var appStoreCheck = false
    private var appStoreBox: LinearLayout? = null
    /** "Steam" (Valve's client through the Steam host) or "Offline" (the runtime's offline libsteam_api), per game. */
    private var steamMode = false

    // Values the in-game panel changes too (a file both processes read; reloaded on every resume).
    private var live = LiveSettings()
    private var widescreen: Boolean
        get() = live.widescreen
        set(v) { live.widescreen = v }

    // Views
    /**
     * The pages by tab, each built when it is first opened (user, 2026-12-10: opening a game's screen was slow). Up to
     * 0.3.10 all five were built before the screen's first frame, though it shows one; only the start page is needed
     * to show the screen and to start the game.
     */
    private val pages = arrayOfNulls<View>(5)
    private lateinit var pageHost: FrameLayout
    private var pageWidth = 0
    private var wideLayout = false
    /** A page is being put together: what its controls report while they are made is not a change to save or show. */
    private var buildingPage = false

    private fun page(index: Int): View {
        pages[index]?.let { return it }
        buildingPage = true
        val content = try {
            when (index) {
                TAB_PLAY -> buildPlayPage()
                TAB_GFX -> buildGraphicsPage()
                TAB_SYSTEM -> buildSystemPage()
                TAB_DEBUG -> buildDebugPage()
                else -> buildLogsPage()
            }
        } finally {
            buildingPage = false
        }
        if (wideLayout) {
            if (index == TAB_PLAY || index == TAB_GFX || index == TAB_SYSTEM) (content as? LinearLayout)?.let { ui.twoColumns(it, 0, pageWidth) }
            if (index == TAB_DEBUG && ::debugBody.isInitialized) ui.twoColumns(debugBody, 0, pageWidth)
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            addView(content)
            visibility = View.GONE
        }
        pages[index] = scroll
        pageHost.addView(scroll, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        return scroll
    }
    private var markTab: (Int) -> Unit = {}
    private lateinit var playStatusBox: LinearLayout
    private lateinit var saves: SavesUi
    private lateinit var resolutionBtn: Button
    private lateinit var tuAutotuneBtn: Button
    private lateinit var ir3DebugBtn: Button
    private lateinit var driversBox: LinearLayout
    private lateinit var tuDebugValue: TextView
    private lateinit var tuDebugExtra: EditText
    private lateinit var envVarsField: EditText
    private lateinit var launchOptionsField: EditText
    private lateinit var javaOptionsField: EditText
    private lateinit var turboSelect: (Int) -> Unit
    private lateinit var lsfgStatusText: TextView
    private lateinit var debugBody: LinearLayout
    private lateinit var permStatusText: TextView
    private lateinit var permButton: Button
    /**
     * What the game's files say about MetalFX (MetalFxProbe); null until known. [mfxRan]: the game has run its upscaler
     * (user, 2026-12-14: the choice of its implementation and FSR 3.1 frame generation only then, not for a game that
     * merely carries an engine's MetalFX code). [mfxSync] repaints the blocks that depend on these when the search ends
     * or a run of the game changed the answer.
     */
    private var mfx: MetalFxProbe.Support? = null
    private var mfxRan = false
    private val mfxSync = ArrayList<() -> Unit>()
    private var mfxProbeStarted = false

    private fun mfxCacheFile(): File = File(dataDir(), "metalfx.txt")

    /** The cached answer at once, then a search on a worker thread (seconds for a large game, once per file change). */
    private fun startMfxProbe() {
        if (mfx == null) mfx = MetalFxProbe.cached(mfxCacheFile())
        mfxRan = MetalFxProbe.hasRun(dataDir())
        if (mfxProbeStarted || !::game.isInitialized) return
        mfxProbeStarted = true
        val app = File(game.appDir)
        val cache = mfxCacheFile()
        Thread({
            val s = runCatching { MetalFxProbe.forGame(app, cache) }.getOrNull()
            runOnUiThread {
                if (s == null || isFinishing || isDestroyed) return@runOnUiThread
                mfx = s
                mfxSync.forEach { it() }
            }
        }, "mlr-metalfx-probe").start()
    }

    private val mfxFrameGen: Boolean get() = mfx?.frameInterpolation == true

    private lateinit var startButton: Button
    // Above the start button: why the game cannot start (red), tap = details.
    private lateinit var startBlockBox: LinearLayout
    private lateinit var logMetaText: TextView
    private lateinit var logPreviewText: TextView
    // Setters of the controls that mirror LiveSettings (the game may have changed the values meanwhile).
    private val liveSync = ArrayList<() -> Unit>()

    private var selectedLogFile: File? = null

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun prefs() = LogStorage.gamePrefs(this)
    private fun dataDir(): File = GameLibrary.dataDir(this, game.id)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        L10n.load(this)
        // Opened by a game that quit and asked for another app of its own ([Relaunch]): that app's page, started at once.
        val relaunchExe = intent.getStringExtra(Relaunch.EXTRA_EXE)
        if (relaunchExe != null) {
            intent.removeExtra(Relaunch.EXTRA_EXE)
            val target = if (savedInstanceState == null) GameLibrary.forProgram(this, relaunchExe, intent.getStringExtra(Relaunch.EXTRA_FROM)) else null
            if (target != null) {
                intent.putExtra(EXTRA_GAME_ID, target.id)
                intent.putExtra(EXTRA_AUTOSTART, true)
                relaunchArgs = intent.getStringArrayExtra(Relaunch.EXTRA_ARGS) ?: emptyArray()
                relaunchDataDir = intent.getStringExtra(Relaunch.EXTRA_DATA_DIR)?.takeIf { it.isNotEmpty() }
                relaunchLogDir = intent.getStringExtra(Relaunch.EXTRA_LOG_DIR)?.takeIf { it.isNotEmpty() && File(it).isDirectory }
                StoreLog.i("MLR_STORE", "relaunch: ${target.name} (${target.appDir}) with ${relaunchArgs?.size} arguments, data ${relaunchDataDir ?: "its own"}")
            } else if (savedInstanceState == null) {
                Toast.makeText(this, str(R.string.the_game_asked_to_start_which, relaunchExe), Toast.LENGTH_LONG).show()
            }
        }
        val entry = GameLibrary.select(this, intent.getStringExtra(EXTRA_GAME_ID) ?: GameLibrary.lastGameId(this))
        if (entry == null) {
            // No such game (removed meanwhile, or the screen was opened without one): back to the library.
            startActivity(Intent(this, LibraryActivity::class.java))
            finish()
            return
        }
        game = entry
        GameLibrary.clearUpdated(this, entry.id)
        ui = UiKit(this, oncePerPress = true)
        ui.fullScreen(window)
        ui.fadeBetweenScreens(this)
        loadPrefs()

        // Portrait: the game's header, the pages, a bar of pages at the bottom. Landscape (height is scarce): a rail at
        // the left with "back" and the pages, a one-line header, and each page's cards in two columns.
        val wide = ui.landscape
        val root = LinearLayout(this).apply {
            orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            setBackgroundColor(Ui.BG)
        }
        val main = if (wide) LinearLayout(this).apply { orientation = LinearLayout.VERTICAL } else root
        main.addView(buildTopBar(wide))

        pageHost = FrameLayout(this)
        pageWidth = resources.displayMetrics.widthPixels - ui.railWidth - dp(32) - dp(40)  // rail, padding, cut-out allowance
        wideLayout = wide
        // The start page now; the others when their tab is first opened (page).
        page(TAB_PLAY)
        // What the game's files say about MetalFX: the start page's summary reads it, the graphics page shows it.
        startMfxProbe()
        main.addView(pageHost, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        val nav = buildNavBar(wide)
        if (wide) {
            root.addView(nav, LinearLayout.LayoutParams(ui.railWidth, LinearLayout.LayoutParams.MATCH_PARENT))
            root.addView(main, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        } else {
            root.addView(nav)
        }
        // targetSdk 35 draws edge-to-edge: keep the header below the status bar and the tabs above the
        // gesture bar (the nav background still extends under it).
        root.setOnApplyWindowInsetsListener { v, insets ->
            // The status bar is hidden and the screen runs under the camera cut-out (the player's wish): only the
            // navigation bar is kept clear.
            val bars = insets.getInsets(WindowInsets.Type.navigationBars())
            v.setPadding(bars.left, 0, bars.right, 0)
            if (wide) pageHost.setPadding(0, 0, 0, bars.bottom) else nav.setPadding(dp(4), 0, dp(4), bars.bottom)
            insets
        }
        // Over the page: the picture of a start (LoadingView, the one the game screen opens with). It is shown the
        // moment a start goes to the game screen and stays until that screen has drawn, so the way into the game is
        // one still picture instead of this page, then an empty screen, then the loading screen.
        launchSplash = LoadingView(this, game.name, GameLibrary.iconFile(this, game.id)).apply {
            starting()
            visibility = View.GONE
        }
        setContentView(FrameLayout(this).apply {
            addView(root)
            addView(launchSplash, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        })
        // A game opened from the library always starts on its main page (the player's wish, 0.1.58); only a screen the system
        // rebuilt (rotation, the process brought back) returns to the page it showed.
        selectTab((savedInstanceState?.getInt(KEY_UI_TAB, TAB_PLAY) ?: TAB_PLAY).coerceIn(0, TABS.size - 1))
        // Only on the first creation: a rebuilt screen (rotation) must not start the game a second time.
        if (savedInstanceState == null && intent.getBooleanExtra(EXTRA_AUTOSTART, false)) {
            intent.removeExtra(EXTRA_AUTOSTART)
            // "Play" in the library (user, 2026-12-10): the game starts without this page showing first; the page
            // goes away once the game screen is up, so the way back leads to the library. It shows only when the start
            // stops here (missing files, a choice to make): the player then needs it.
            autostart = true
            // The start's picture from the first frame (the library showed the same one when "Play" was pressed; up to
            // 0.2.92 this was an empty screen until the game's own appeared). It goes away, and the page shows, only when
            // the start stops here.
            launchSplash.visibility = View.VISIBLE
            root.post { startWhenNoGameRuns(0) }
            root.postDelayed({ if (!isFinishing && !isDestroyed && !startingGame && relaunchArgs == null) launchSplash.visibility = View.GONE }, 1500L)
        }
    }

    private lateinit var launchSplash: LoadingView

    /** Set when another app of the game asked for this one ([Relaunch]): its arguments, for the next start only. */
    private var relaunchArgs: Array<String>? = null
    /** With [relaunchArgs]: the data folder of the app that asked (one HOME, as on a Mac); null = this game's own. */
    private var relaunchDataDir: String? = null
    /**
     * With [relaunchArgs]: the logs folder of the app that asked, where this start's log goes too. A program a game
     * unpacks into its own data and starts (Path of Exile's updater: a copy in tmp, then the client it installs into
     * Application Support) has its .app in the app's private storage, so its logs folder was out of the player's reach
     * (0.4.6: no log of those starts could be sent).
     */
    private var relaunchLogDir: String? = null

    /**
     * The autostart. After a [Relaunch] the process of the game that asked is still ending: the start waits for it
     * (up to 30 s; a game saving as it quits takes a few), else "a game is already running" would stop it.
     */
    private fun startWhenNoGameRuns(tries: Int) {
        if (isFinishing || isDestroyed) return
        if (relaunchArgs != null && tries < 100 && GameRemoval.gameRunning(this)) {
            launchSplash.postDelayed({ startWhenNoGameRuns(tries + 1) }, 300L)
            return
        }
        launchGame()
        if (!startingGame) {
            launchSplash.visibility = View.GONE
            relaunchArgs = null
            relaunchDataDir = null
            relaunchLogDir = null
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_UI_TAB, currentTab)
    }

    override fun onResume() {
        super.onResume()
        if (!::game.isInitialized) return
        // Back on this screen: "Start" works again, and the picture of the start that led away goes.
        val returnedFromGame = startingGame
        if (startingGame) {
            startingGame = false
            finishWhenCovered = false  // the game screen never covered this page: it stays
            if (::launchSplash.isInitialized) launchSplash.visibility = View.GONE
        }
        // Another screen of this process may have selected another game meanwhile.
        GameLibrary.select(this, game.id)
        // The in-game panel may have changed these while the launcher was in the background.
        live = LiveSettings.load(this)
        live.debugMode = debugMode
        liveSync.forEach { it() }
        // The game may have run its MetalFX upscaler for the first time meanwhile.
        val ran = MetalFxProbe.hasRun(dataDir())
        if (ran != mfxRan) {
            mfxRan = ran
            mfxSync.forEach { it() }
        }
        // A game that starts with Steam: the host signs in while the player looks at this screen, so "Start" does not
        // wait for the whole sign-in (user, 2026-12-08: the wait was too long). Nothing when it already runs.
        if (steamMode && canUseSteamMode() && SteamRuntime.installedVersion(this) != null && SteamHost.signedIn(this) &&
            !SteamHost.alive(this)) {
            runCatching { SteamHost.start(this, steamAppId(), null) }
        }
        refreshStatus()
        refreshDrivers()
        refreshLsfg()
        loadLatestOrSelectedLog(forceLatest = true)
    }

    override fun onPause() {
        super.onPause()
        if (!::game.isInitialized) return
        savePrefs()
    }

    // ---------------------------------------------------------------- prefs

    private fun loadPrefs() {
        val p = prefs()
        live = LiveSettings.load(this)
        renderHeight = GameActivity.resolutionForHeight(
            p.getInt(LogStorage.KEY_RENDER_HEIGHT, GameActivity.DEFAULT_RENDER_HEIGHT),
        ).third
        alarmSec = when (p.getInt(LogStorage.KEY_ALARM_SEC, 0)) { 30 -> 30; 15 -> 15; else -> 0 }
        driverId = p.getString(LogStorage.KEY_VK_DRIVER, DriverStore.SYSTEM_ID) ?: DriverStore.SYSTEM_ID
        tuFlags.clear()
        tuFlags += TuDebugFlags.parse(p.getString(LogStorage.KEY_TU_DEBUG, "") ?: "")
        tuAutotune = (p.getString(LogStorage.KEY_TU_AUTOTUNE, "") ?: "")
            .let { v -> if (TuDebugFlags.AUTOTUNE_ALGOS.any { it.name == v }) v else "" }
        ir3Debug = (p.getString(LogStorage.KEY_IR3_DEBUG, "") ?: "")
            .let { v -> if (TuDebugFlags.IR3_DEBUG_OPTIONS.any { it.name == v }) v else "" }
        debugLog = p.getBoolean(LogStorage.KEY_DEBUG_LOG, false)
        shaderDebug = p.getBoolean(LogStorage.KEY_SHADER_DEBUG, false)
        perfDiag = p.getBoolean(LogStorage.KEY_PERF_DIAG, false)
        gpuBreadcrumbs = p.getBoolean(LogStorage.KEY_GPU_BREADCRUMBS, false)
        splitDraws = p.getInt(LogStorage.KEY_SPLIT_DRAWS, MachlatorJni.SPLIT_DRAWS_AUTO)
            .let { if (it == MachlatorJni.SPLIT_DRAWS_OFF || it == MachlatorJni.SPLIT_DRAWS_ON) it else MachlatorJni.SPLIT_DRAWS_AUTO }
        abFlags = p.getInt(LogStorage.KEY_AB_FLAGS, 0).let { f ->
            // A CPU count above this phone's cores (settings carried over from another phone) falls back to "System".
            val count = (f and MachlatorJni.EXP_CPU_COUNT_MASK) ushr MachlatorJni.EXP_CPU_COUNT_SHIFT
            val g = if (count > LiveSettings.CPU_COUNT) f and MachlatorJni.EXP_CPU_COUNT_MASK.inv() else f
            // Switches retired in the 2026-12-08 clean-up are dropped, so a saved one cannot stay on unseen.
            g and MachlatorJni.DEBUG_FLAGS_KNOWN
        }
        discordStub = p.getBoolean(LogStorage.KEY_DISCORD_STUB, true)
        steamDrmFree = p.getBoolean(LogStorage.KEY_STEAM_DRM_FREE, false)
        macAddress = p.getString(LogStorage.KEY_MAC_ADDRESS, "") ?: ""
        if (macAddress.isEmpty()) {
            val savedGlobal = getSharedPreferences(LogStorage.PREFS_NAME, MODE_PRIVATE)
                .getString(LogStorage.KEY_LAST_MAC_ADDRESS, "") ?: ""
            if (isMacAddress(savedGlobal)) macAddress = savedGlobal
        }
        appStoreCheck = p.getBoolean(LogStorage.KEY_APP_STORE_CHECK, false)
        // On by default for a Steam store install, or a copied Steam bundle when the Steam client is ready.
        steamMode = if (p.getBoolean(KEY_STEAM_MODE_CHOSEN, false)) p.getBoolean(KEY_STEAM_MODE, false)
            else isSteamInstall() || (canUseSteamMode() && SteamRuntime.installedVersion(this) != null && SteamHost.signedIn(this))
        // First start of a build with the debug switch: an installation that already has saved settings keeps
        // behaving exactly as before (its diagnostics, flags and run limit stay applied); a fresh one starts clean.
        debugMode = if (p.contains(LogStorage.KEY_DEBUG_MODE)) p.getBoolean(LogStorage.KEY_DEBUG_MODE, false)
        else p.contains(LogStorage.KEY_PERF_DIAG) || p.contains(LogStorage.KEY_TU_DEBUG)
        // 2026-12-08 clean-up (the user's request: no debugging left on): once, every debugging switch is turned off.
        // The Turnip flags and the run limit are kept as values; they apply only while debug mode is on again.
        if (!p.getBoolean(KEY_DEBUG_CLEANUP_1208, false)) {
            debugMode = false
            perfDiag = false
            debugLog = false
            shaderDebug = false
            gpuBreadcrumbs = false
            abFlags = abFlags and MachlatorJni.EXP_CPU_COUNT_MASK
            p.edit()
                .putBoolean(LogStorage.KEY_DEBUG_MODE, false)
                .putBoolean(LogStorage.KEY_PERF_DIAG, false)
                .putBoolean(LogStorage.KEY_DEBUG_LOG, false)
                .putBoolean(LogStorage.KEY_SHADER_DEBUG, false)
                .putBoolean(LogStorage.KEY_GPU_BREADCRUMBS, false)
                .putInt(LogStorage.KEY_AB_FLAGS, abFlags)
                .putBoolean(KEY_DEBUG_CLEANUP_1208, true)
                .apply()
        }
        live.debugMode = debugMode
        textureChoice = if (p.contains(LogStorage.KEY_TEXTURE_MAX))
            p.getInt(LogStorage.KEY_TEXTURE_MAX, 0).takeIf { it in RuntimeVars.TEXTURE_SIDES } else null
        sparseChoice = if (p.contains(LogStorage.KEY_SPARSE_HEAPS)) p.getBoolean(LogStorage.KEY_SPARSE_HEAPS, false) else null
        if (!p.getBoolean(LogStorage.KEY_VARS_MOVED, false)) {
            // Up to 0.5.6 debug variables, which counted only in debug mode. A game with a memory profile starts with that.
            val profile = GameProfiles.hasMemoryProfile(game.bundleId)
            val moved = RuntimeVars.moveOut(p.getString(LogStorage.KEY_ENV_VARS, "") ?: "", profile)
            if (debugMode && !profile && moved.textureSide > 0) textureChoice = moved.textureSide
            p.edit().putBoolean(LogStorage.KEY_VARS_MOVED, true).putString(LogStorage.KEY_ENV_VARS, moved.text)
                .apply { textureChoice?.let { putInt(LogStorage.KEY_TEXTURE_MAX, it) } }.apply()
        }
    }

    private fun savePrefs() {
        if (buildingPage) return
        prefs().edit()
            .remove(LogStorage.KEY_LOG_DIR)
            .putInt(LogStorage.KEY_ALARM_SEC, alarmSec)
            .putBoolean(LogStorage.KEY_DEBUG_MODE, debugMode)
            .putBoolean(LogStorage.KEY_DEBUG_LOG, debugLog)
            .putBoolean(LogStorage.KEY_SHADER_DEBUG, shaderDebug)
            .putInt(LogStorage.KEY_RENDER_HEIGHT, renderHeight)
            .apply {
                textureChoice?.let { putInt(LogStorage.KEY_TEXTURE_MAX, it) }
                sparseChoice?.let { putBoolean(LogStorage.KEY_SPARSE_HEAPS, it) }
            }
            .putString(LogStorage.KEY_VK_DRIVER, driverId)
            .putBoolean(LogStorage.KEY_PERF_DIAG, perfDiag)
            .putBoolean(LogStorage.KEY_GPU_BREADCRUMBS, gpuBreadcrumbs)
            .putInt(LogStorage.KEY_SPLIT_DRAWS, splitDraws)
            .putInt(LogStorage.KEY_AB_FLAGS, abFlags)
            .putBoolean(LogStorage.KEY_DISCORD_STUB, discordStub)
            .putBoolean(LogStorage.KEY_STEAM_DRM_FREE, steamDrmFree)
            .putString(LogStorage.KEY_MAC_ADDRESS, macAddress)
            .putBoolean(LogStorage.KEY_APP_STORE_CHECK, appStoreCheck)
            .putBoolean(KEY_STEAM_MODE, steamMode)
            .putString(LogStorage.KEY_TU_DEBUG, TuDebugFlags.ALL.map { it.name }.filter { it in tuFlags }.joinToString(","))
            .putString(LogStorage.KEY_TU_DEBUG_EXTRA, tuDebugExtraText().trim())
            .putString(LogStorage.KEY_TU_AUTOTUNE, tuAutotune)
            .putString(LogStorage.KEY_IR3_DEBUG, ir3Debug)
            .putString(LogStorage.KEY_ENV_VARS, envVarsText())
            .putString(LogStorage.KEY_LAUNCH_OPTIONS, launchOptionsText())
            .putString(LogStorage.KEY_JAVA_OPTIONS, javaOptionsText())
            .apply()
        val trimmedMac = macAddress.trim()
        if (isMacAddress(trimmedMac)) {
            getSharedPreferences(LogStorage.PREFS_NAME, MODE_PRIVATE).edit()
                .putString(LogStorage.KEY_LAST_MAC_ADDRESS, trimmedMac)
                .apply()
        }
        live.save(this)
    }

    /** The extra TU_DEBUG flags: the debug page's field once that page exists, the stored text until then. */
    private fun tuDebugExtraText(): String =
        if (::tuDebugExtra.isInitialized) tuDebugExtra.text.toString()
        else prefs().getString(LogStorage.KEY_TU_DEBUG_EXTRA, "") ?: ""

    private fun tuDebugString(): String = TuDebugFlags.join(tuFlags, tuDebugExtraText())

    /** The debug tab's environment variables: its field once that page exists, the stored text until then. */
    private fun envVarsText(): String =
        if (::envVarsField.isInitialized) envVarsField.text.toString().trim()
        else prefs().getString(LogStorage.KEY_ENV_VARS, "") ?: ""

    /** The game's launch options and its Java options: the System tab's fields once they exist, the stored text until then. */
    private fun launchOptionsText(): String =
        if (::launchOptionsField.isInitialized) launchOptionsField.text.toString().trim()
        else prefs().getString(LogStorage.KEY_LAUNCH_OPTIONS, "") ?: ""
    private fun javaOptionsText(): String =
        if (::javaOptionsField.isInitialized) javaOptionsField.text.toString().trim()
        else prefs().getString(LogStorage.KEY_JAVA_OPTIONS, "") ?: ""

    /** A game in Java: its bundle carries a Java of its own (Contents/PlugIns/<jre>/Contents/Home) or a folder of jars. */
    private fun isJavaGame(): Boolean {
        if (!::game.isInitialized) return false
        val contents = File(game.appDir, "Contents")
        return File(contents, "Java").isDirectory ||
            File(contents, "PlugIns").listFiles()?.any { File(it, "Contents/Home").isDirectory } == true
    }

    /** The game's folder: the library entry's (another folder = add the game again in the library). */
    private fun gameRootPath(): String = game.dataRoot.trim()

    /** A runtime switch the debug variables window offers: the line it puts in the variables field, and what it does. */
    // Every variable a player is asked to set for a test belongs in this window, so that nobody types it by hand (owner,
    // 2026-12-19): a new MACHLATOR_* on/off variable of the runtime gets its line in runtimeSwitches() with the same change.
    // What the runtime does by itself is [onByDefault]: its box is ticked, and taking the tick out writes the line that
    // turns it off (owner, 2026-12-20: before, a tick turned such a thing off).
    private class RuntimeSwitch(val name: String, val value: String, val hint: String, val onByDefault: Boolean = false)

    private fun runtimeSwitches(): List<Pair<String, List<RuntimeSwitch>>> = listOf(
        str(R.string.saves) to listOf(
            RuntimeSwitch("MACHLATOR_CLOUD_SAVES", "off", str(R.string.on_by_default_the_game_s), onByDefault = true)),
        str(R.string.shaders) to listOf(
            RuntimeSwitch("MACHLATOR_SHADER_AUDIT", "1", str(R.string.the_shader_translator_s_warnings_in)),
            RuntimeSwitch("MACHLATOR_AIR_STATIC_INIT_TRACE", "1", str(R.string.logs_the_shaders_static_initializers_the)),
            RuntimeSwitch("MACHLATOR_BUILD_ALL_PIPELINES", "1", str(R.string.builds_every_pipeline_the_game_makes)),
            RuntimeSwitch("MACHLATOR_DRAW_TRAIL", "1", str(R.string.a_test_for_games_that_end)),
            GameProfiles.hangsWithLrz(game.bundleId).let { itself ->
                RuntimeSwitch(RuntimeVars.TURNIP_NOLRZ, if (itself) "0" else "1", if (itself) str(R.string.on_by_default_for_this_game) else str(R.string.turns_off_turnip_s_lrz_an), onByDefault = itself)
            },
            RuntimeSwitch("MACHLATOR_TURNIP_NO_OVERLAP", "1", str(R.string.a_test_for_games_that_lose)),
            RuntimeSwitch("MACHLATOR_TURNIP_ONE_WAVE", "1", str(R.string.the_stricter_form_of_the_test)),
            RuntimeSwitch("MACHLATOR_TURNIP_HELPER_TEX", "0", str(R.string.on_by_default_turnip_adreno_8xx), onByDefault = true),
            RuntimeSwitch("MACHLATOR_TURNIP_NO_SCALAR_ALU", "1", str(R.string.a_test_for_games_that_lose_2)),
            RuntimeSwitch("MACHLATOR_TURNIP_LOOP_UBO", "1", str(R.string.a_speed_test_for_turnip_len)),
            RuntimeSwitch("MACHLATOR_OCCLUSION_QUERIES", "0", str(R.string.on_by_default_the_graphics_chip), onByDefault = true),
            RuntimeSwitch("MACHLATOR_KEEP_PIPELINES", "1", str(R.string.a_test_for_games_that_end_2)),
            RuntimeSwitch("MACHLATOR_TEXBUF_CHECK", "1", str(R.string.turnip_shaders_check_the_range_of)),
            RuntimeSwitch("MACHLATOR_SERIAL_COMPUTE", "1", str(R.string.the_game_s_compute_work_runs)),
            RuntimeSwitch("MACHLATOR_HOST_PROLOGUE", "0", str(R.string.switch_host_prologue), onByDefault = true),
            RuntimeSwitch("MACHLATOR_SG_FENCE_DROP", "1", str(R.string.switch_sg_fence_drop)))
            .plus(if (!GameProfiles.isCyberpunk(game.bundleId)) emptyList() else listOf(
                RuntimeSwitch("MACHLATOR_PROBE_SKIP", "1", str(R.string.switch_probe_skip)),
                RuntimeSwitch("MACHLATOR_AO_TILE", "1", str(R.string.switch_ao_tile)))),
        str(R.string.picture_checks) to listOf(
            RuntimeSwitch("MACHLATOR_VRS", "1", str(R.string.test_the_game_s_3d_scene)),
            RuntimeSwitch("MACHLATOR_VRS_4X4", "1", str(R.string.the_same_test_at_4x4_pixels)),
            RuntimeSwitch("MACHLATOR_SPLIT_PASS", "0", str(R.string.on_by_default_no_man_s), onByDefault = true),
            RuntimeSwitch("MACHLATOR_SKIP_COPY_WAIT", "0", str(R.string.on_by_default_no_man_s_2), onByDefault = true),
            RuntimeSwitch("MACHLATOR_SPARE_BAKES", "0", str(R.string.on_by_default_no_man_s_3), onByDefault = true),
            RuntimeSwitch("MACHLATOR_BINDLESS_FALLBACK", "magenta", str(R.string.textures_the_game_samples_but_never)),
            RuntimeSwitch("MACHLATOR_SWAP_CLEAR", "1", str(R.string.the_screen_s_pass_is_cleared)),
            RuntimeSwitch("MACHLATOR_NO_DEPTH", "1", str(R.string.depth_test_off_for_the_screen)),
            RuntimeSwitch("MACHLATOR_NO_BLEND", "1", str(R.string.blending_off_a_draw_whose_alpha))),
        str(R.string.memory) to listOf(
            RuntimeSwitch(RuntimeVars.DRIVER_HEAP, "0", str(R.string.on_by_default_our_fast_allocator), onByDefault = true),
            RuntimeSwitch("MACHLATOR_ENGINE_OBJECTS", "0", str(R.string.on_by_default_unreal_engine_4), onByDefault = true),
            RuntimeSwitch("MACHLATOR_HEAP_SCAN", "1", str(R.string.every_30_s_logs_how_much)),
            RuntimeSwitch(RuntimeVars.SPARSE_HEAPS, "1", str(R.string.experimental_the_game_s_placement_heaps)),
            RuntimeSwitch("MACHLATOR_SPARSE_KEEP", "1", str(R.string.only_with_machlator_sparse_heaps_memory)),
            RuntimeSwitch("MACHLATOR_SPARSE_SYNC", "1", str(R.string.only_with_machlator_sparse_heaps_every)))
            // This game has a switch of its own for it (memoryProfilePanel).
            .filter { it.name != RuntimeVars.SPARSE_HEAPS || !GameProfiles.hasMemoryProfile(game.bundleId) },
        str(R.string.processor) to listOf(
            RuntimeSwitch("MACHLATOR_FSR4_NPU_LOG", "2", str(R.string.fsr_4_lite_on_the_npu)),
            RuntimeSwitch("MACHLATOR_CLOCK_SPIN", "1", str(R.string.a_game_thread_that_waits_for))),
        "OpenGL" to listOf(
            RuntimeSwitch("MACHLATOR_GL_ERRORS", "0", str(R.string.on_by_default_opengl_errors_go), onByDefault = true),
            RuntimeSwitch("ZINK_DEBUG", "noshobj,nobgc", str(R.string.opengl_games_the_driver_builds_a)),
            RuntimeSwitch("MACHLATOR_GL_PROBE", "1", str(R.string.a_few_seconds_after_the_start))),
        str(R.string.crashes) to listOf(
            RuntimeSwitch("MACHLATOR_ADDRESS_REPORT", "1", str(R.string.when_the_graphics_driver_fails_the)),
            RuntimeSwitch("MACHLATOR_INDIRECT_PLAIN", "1", str(R.string.turnip_draws_whose_size_the_graphics)),
            RuntimeSwitch("MACHLATOR_INDIRECT_COUNT", "1", str(R.string.turnip_the_graphics_chip_leaves_out)),
            RuntimeSwitch("MACHLATOR_SCHEDULED_LATE", "1", str(R.string.a_game_that_shows_its_frame)),
            RuntimeSwitch("MACHLATOR_TRACE_SIGNALS", "1", str(R.string.logs_every_fault_the_game_s)),
            RuntimeSwitch("MACHLATOR_HEAP_GUARD", "1", str(R.string.watches_the_small_memory_blocks_of))),
    )

    private fun runtimeSwitchesLabel(): String {
        val set = LogStorage.parseEnvVars(envVarsText()).associate { it.substringBefore('=') to it.substringAfter('=') }
        // Changed ones only: what is on by itself is named when the player turned it off ("DRIVER_HEAP=0").
        val on = runtimeSwitches().flatMap { it.second }.filter { it.name in set }
            .map { it.name.removePrefix("MACHLATOR_") + set[it.name].let { v -> if (v == "1") "" else "=$v" } }
        return if (on.isEmpty()) str(R.string.runtime_switches_none)
        else str(R.string.runtime_switches) + on.joinToString(", ")
    }

    /** The runtime's switches as check boxes: each one is a line of the variables field. A tick counts at once. */
    private fun chooseRuntimeSwitchesDialog(label: TextView) {
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val set = LogStorage.parseEnvVars(envVarsText()).associate { it.substringBefore('=') to it.substringAfter('=') }
        runtimeSwitches().forEachIndexed { i, (title, switches) ->
            list.addView(ui.label(title, Ui.ACCENT, top = if (i == 0) 0 else 14))
            for (s in switches) {
                list.addView(ui.check(if (s.onByDefault) s.name else "${s.name}=${s.value}", s.hint,
                    RuntimeVars.ticked(set[s.name], s.value, s.onByDefault)) { on ->
                    envVarsField.setText(RuntimeVars.with(envVarsField.text.toString(), s.name,
                        RuntimeVars.valueFor(on, s.value, s.onByDefault)))
                    label.text = runtimeSwitchesLabel()
                    savePrefs()
                }, ui.full(View(this), 0))
            }
        }
        val box = ui.panel()
        box.addView(ui.header("", str(R.string.runtime_switches_2)))
        box.addView(ScrollView(this).apply { addView(list) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        val dialog = ui.dialog(this, box)
        box.addView(ui.primary(str(R.string.done)) { dialog.dismiss() }, ui.full(View(this), 12))
        dialog.show()
    }

    /** The TU_DEBUG flags as check boxes in a window of their own. A tick counts at once; the button only closes. */
    private fun chooseTuDebugDialog() {
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        TuDebugFlags.GROUPS.forEachIndexed { i, group ->
            list.addView(ui.label(group.title, Ui.ACCENT, top = if (i == 0) 0 else 14))
            for (flag in group.flags) {
                list.addView(ui.check(flag.name, flag.hint, flag.name in tuFlags) { on ->
                    if (on) tuFlags += flag.name else tuFlags -= flag.name
                    refreshTuDebug()
                    savePrefs()
                }, ui.full(View(this), 0))
            }
        }
        val box = ui.panel()
        box.addView(ui.header("", "TU_DEBUG"))
        // The list gives way to the header and the button when the window is as tall as the screen.
        box.addView(ScrollView(this).apply { addView(list) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        val dialog = ui.dialog(this, box)
        box.addView(ui.primary(str(R.string.done)) { dialog.dismiss() }, ui.full(View(this), 12))
        dialog.show()
    }

    private fun autotuneButtonLabel(): String = "TU_AUTOTUNE_ALGO: ${TuDebugFlags.autotuneLabel(tuAutotune)}"

    private fun chooseAutotuneDialog() {
        val algos = TuDebugFlags.AUTOTUNE_ALGOS
        val items = algos.map { (if (it.name.isEmpty()) "default" else it.name) + " — " + it.hint }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("TU_AUTOTUNE_ALGO")
            .setSingleChoiceItems(items, algos.indexOfFirst { it.name == tuAutotune }) { dlg, which ->
                tuAutotune = algos[which].name
                tuAutotuneBtn.text = autotuneButtonLabel()
                savePrefs()
                refreshStatus()
                dlg.dismiss()
            }
            .setNegativeButton(str(R.string.cancel), null)
            .show()
    }

    private fun ir3DebugButtonLabel(): String = "IR3_SHADER_DEBUG: ${TuDebugFlags.ir3DebugLabel(ir3Debug)}"

    private fun chooseIr3DebugDialog() {
        val opts = TuDebugFlags.IR3_DEBUG_OPTIONS
        val items = opts.map { (if (it.name.isEmpty()) str(R.string.not_set) else it.name) + " — " + it.hint }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("IR3_SHADER_DEBUG")
            .setSingleChoiceItems(items, opts.indexOfFirst { it.name == ir3Debug }) { dlg, which ->
                ir3Debug = opts[which].name
                ir3DebugBtn.text = ir3DebugButtonLabel()
                savePrefs()
                refreshStatus()
                dlg.dismiss()
            }
            .setNegativeButton(str(R.string.cancel), null)
            .show()
    }

    // ---------------------------------------------------------------- chrome

    /** Back to the library, the game's icon, its name and what it is. */
    private fun buildTopBar(compact: Boolean): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        if (compact) {
            // Landscape: one line (icon, name, what it is); "back" is on the rail.
            setPadding(dp(16), dp(8), dp(20), dp(4))
            val bmp = GameIcons.get(this@MainActivity, game.id)
            if (bmp != null) {
                addView(android.widget.ImageView(this@MainActivity).apply { setImageBitmap(bmp) }, LinearLayout.LayoutParams(dp(26), dp(26)))
            }
            addView(TextView(this@MainActivity).apply {
                text = game.name
                setTextColor(Ui.TEXT)
                textSize = 16f
                typeface = Ui.BOLD
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(dp(10), 0, 0, 0)
            })
            addView(TextView(this@MainActivity).apply {
                text = GameLibrary.about(game)
                setTextColor(Ui.MUTED)
                textSize = 12.5f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(dp(12), 0, 0, 0)
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            return@apply
        }
        setPadding(dp(12), dp(10), dp(20), dp(10))
        addView(ui.iconButton(Icon.BACK, Ui.TEXT, filled = false) { backToLibrary() }.apply {
            contentDescription = str(R.string.library)
        })
        val bmp = GameIcons.get(this@MainActivity, game.id)
        if (bmp != null) {
            addView(android.widget.ImageView(this@MainActivity).apply { setImageBitmap(bmp) },
                LinearLayout.LayoutParams(dp(40), dp(40)).apply { leftMargin = dp(4) })
        }
        addView(LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, 0, 0)
            addView(TextView(this@MainActivity).apply {
                text = game.name
                setTextColor(Ui.TEXT)
                textSize = 18f
                typeface = Ui.BOLD
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            addView(TextView(this@MainActivity).apply {
                text = GameLibrary.about(game)
                setTextColor(Ui.MUTED)
                textSize = 12.5f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    }

    /** A game installed from the Steam store (Store tab). */
    private fun isSteamInstall(): Boolean = ::game.isInitialized && game.installedBy == "steam" && steamAppId() > 0

    /** Any Steam game whose Steam App ID is known (Store install or copied bundle with steam_appid.txt). */
    private fun canUseSteamMode(): Boolean = ::game.isInitialized && hasSteamApi() && steamAppId() > 0

    /**
     * "Start with Steam": one switch in the Start panel of the Game tab (user, 2026-12-08: the System tab's Steam
     * panel took too much room). On: the game's Steam library talks to Valve's Steam client (the store's Steam settings
     * download it); off: the game runs offline. The value is the same preference as before (KEY_STEAM_MODE).
     */
    private fun steamToggle(): View? {
        if (!canUseSteamMode()) return null
        fun desc() = if (SteamRuntime.installedVersion(this) != null) {
            str(R.string.on_the_game_works_through_the)
        } else {
            str(R.string.the_steam_client_is_not_downloaded_2)
        }
        val (row, _) = ui.toggle(str(R.string.start_with_steam), desc(), steamMode) {
            steamMode = it
            prefs().edit().putBoolean(KEY_STEAM_MODE_CHOSEN, true).apply()
            savePrefs()
        }
        // Up to 0.2.35 the text was read once, when the screen was built: a client downloaded afterwards (the store's
        // Steam settings) still showed as "not downloaded" on this screen. Read again on every return to the screen.
        val descView = ((row.getChildAt(0) as? LinearLayout)?.getChildAt(1) as? TextView)
        if (descView != null) liveSync += { descView.text = desc() }
        return row
    }

    private fun backToLibrary(tab: Int = LibraryActivity.TAB_GAMES) {
        startActivity(Intent(this, LibraryActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(LibraryActivity.EXTRA_TAB, tab))
        finish()
    }

    private fun buildNavBar(rail: Boolean): View {
        val back = if (rail) ui.iconButton(Icon.BACK, Ui.TEXT, filled = false) { backToLibrary() }.apply {
            contentDescription = str(R.string.library)
        } else null
        val (bar, mark) = ui.bottomNav(TABS, vertical = rail, top = back) { selectTab(it) }
        markTab = mark
        return bar
    }

    private var currentTab = TAB_PLAY

    /** A page has been shown: from then on a change of tab brings its page in with a short animation (UiKit.showPage). */
    private var tabShown = false

    private fun selectTab(index: Int) {
        val changed = index != currentTab
        currentTab = index
        val fresh = pages[index] == null
        val shown = page(index)
        ui.showPage(pages.asList(), shown, animate = tabShown && changed)
        tabShown = true
        markTab(index)
        if (fresh && index != TAB_PLAY) {
            // A page made just now: filled the way onResume fills the pages that exist.
            refreshStatus()
            refreshDrivers()
            refreshLsfg()
        }
        if (index == TAB_LOGS) loadLatestOrSelectedLog(forceLatest = false)
    }

    private fun pageColumn(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(8), dp(16), dp(24))
    }

    // ---------------------------------------------------------------- page: play

    private fun buildPlayPage(): View {
        val col = pageColumn()

        val hero = ui.panel(Ui.ACCENT)
        hero.addView(ui.header("01", str(R.string.start), "macOS · arm64"))
        playStatusBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, dp(4))
        }
        hero.addView(playStatusBox)
        startBlockBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = RoundDrawable(Ui.DANGER_SOFT, 0, 0f, dp(16).toFloat())
            setPadding(dp(14), dp(12), dp(14), dp(12))
            visibility = View.GONE
        }
        hero.addView(startBlockBox, ui.full(View(this), 10))
        steamToggle()?.let { hero.addView(it) }
        startButton = ui.primary(str(R.string.start_2)) { launchGame() }
        hero.addView(startButton, ui.full(View(this), 12))
        // A game installed from Steam: its add-ons and language pack are chosen in the Steam tab's window, which this
        // opens (user, 2026-12-10: an installed game had no way to its add-ons).
        if (isSteamInstall()) hero.addView(ui.ghost(str(R.string.add_ons_and_language_steam), Ui.MUTED) {
            startActivity(Intent(this, LibraryActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(LibraryActivity.EXTRA_TAB, LibraryActivity.TAB_STORE)
                .putExtra(LibraryActivity.EXTRA_STEAM_PARTS, steamAppId()))
            finish()
        }, ui.full(View(this), 8))
        // A bundle with more than one thing to start (the game and its own launcher, say): which one "Start" opens.
        // The bundle is looked through off the UI thread (folders listed, a header read per file; slower still for a
        // game on a USB drive): up to 0.3.49 that happened here, before the page's first frame. The choice appears
        // when the answer is there, and only for a bundle that has one to make.
        val targetsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        hero.addView(targetsBox)
        val app = File(game.appDir)
        val mainExe = gameExe()
        Thread({
            val targets = runCatching { MacBundles.launchTargets(app, mainExe) }.getOrDefault(emptyList())
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                launchTargets = targets
                if (targets.size < 2) return@runOnUiThread
                targetsBox.addView(ui.label(str(R.string.what_to_start)))
                val saved = prefs().getString(KEY_LAUNCH_TARGET, null)
                val options = listOf(str(R.string.ask_every_time)) + targets.map { targetLabel(it) }
                targetsBox.addView(ui.select(options, (targets.indexOfFirst { it.file.absolutePath == saved } + 1).coerceAtLeast(0)) { i ->
                    prefs().edit().apply { if (i == 0) remove(KEY_LAUNCH_TARGET) else putString(KEY_LAUNCH_TARGET, targets[i - 1].file.absolutePath) }.apply()
                }.first)
            }
        }, "mlr-launch-targets").start()
        col.addView(hero, ui.panelLp())

        val pic = ui.panel(Ui.ACCENT2)
        pic.addView(ui.header("02", str(R.string.picture), "RENDER"))
        pic.addView(ui.label(str(R.string.render_resolution), top = 0))
        resolutionBtn = ui.ghost(resolutionLabel(), Ui.ACCENT) { chooseResolutionDialog() }
        pic.addView(resolutionBtn, ui.full(View(this), 0))
        // The screen's shape the game gets (user, 2026-12-09; up to 0.2.44 a 16:9 / widescreen switch).
        pic.addView(ui.label(str(R.string.aspect_ratio)))
        val (aspectSeg, setAspect) = ui.segmented(LiveSettings.ASPECT_LABELS, ScreenShape.ORDER.indexOf(live.aspectMode)) { i ->
            live.aspectMode = ScreenShape.ORDER[i]
            resolutionBtn.text = resolutionLabel()
            savePrefs()
            refreshStatus()
        }
        pic.addView(aspectSeg)
        pic.addView(ui.body(str(R.string.the_height_stays_the_chosen_render),
            Ui.DIM, 11f))
        liveSync += {
            setAspect(ScreenShape.ORDER.indexOf(live.aspectMode))
            resolutionBtn.text = resolutionLabel()
        }
        val (fpsBox, fpsBar) = ui.slider(str(R.string.fps_limit), LiveSettings.FPS_SLIDER_OFF, LiveSettings.FPS_LIMIT_MAX,
            LiveSettings.fpsToSlider(live.fpsLimit), { LiveSettings.fpsSliderText(it) },
            onChange = { live.fpsLimit = LiveSettings.fpsFromSlider(it) },
            onDone = { live.save(this); refreshStatus() },
            step = LiveSettings.FPS_STEP,
        )
        pic.addView(fpsBox)
        pic.addView(ui.body(str(R.string.an_even_game_frame_pace_with), Ui.DIM, 11f))
        liveSync += {
            syncBar(fpsBar, ui.sliderProgress(LiveSettings.fpsToSlider(live.fpsLimit), LiveSettings.FPS_SLIDER_OFF,
                LiveSettings.FPS_LIMIT_MAX, LiveSettings.FPS_STEP))
        }
        pic.addView(ui.label(str(R.string.screen_rate_for_the_game)))
        val (rateSeg, setRate) = ui.segmented(LiveSettings.SCREEN_RATE_LABELS, live.screenRate) { i ->
            live.screenRate = i
            live.save(this)
        }
        pic.addView(rateSeg)
        pic.addView(ui.body(str(R.string.what_the_game_takes_for_its), Ui.DIM, 11f))
        liveSync += { setRate(live.screenRate) }
        val (thermalRow, thermalSw) = ui.toggle(str(R.string.thermal_guard),
            str(R.string.when_the_phone_is_about_to),
            live.thermalGuard) { on ->
            live.thermalGuard = on
            live.save(this)
        }
        pic.addView(thermalRow)
        liveSync += { if (thermalSw.isChecked != live.thermalGuard) thermalSw.isChecked = live.thermalGuard }
        col.addView(pic, ui.panelLp())

        val pso = ui.panel(Ui.ACCENT)
        pso.addView(ui.header("03", str(R.string.shaders), "PSO"))
        // What the game drew before is recorded and compiled again after an update or a change of driver; this is when.
        pso.addView(ui.label(str(R.string.what_to_compile_before_the_game), top = 0))
        val startText = ui.body(LiveSettings.startupBuildText(live.startupBuild), Ui.DIM, 11f)
        val (startSeg, setStartSeg) = ui.segmented(LiveSettings.START_LABELS, live.startupBuild) {
            live.startupBuild = it
            live.save(this)
            startText.text = LiveSettings.startupBuildText(it)
        }
        pso.addView(startSeg)
        pso.addView(startText)
        liveSync += {
            setStartSeg(live.startupBuild)
            startText.text = LiveSettings.startupBuildText(live.startupBuild)
        }
        // How hard the compiles may heat the phone (compile_gov in the runtime): all cores while cool, then fewer
        // threads with rests between jobs as the CPU warms up; the modes differ in where that starts.
        pso.addView(ui.label(str(R.string.compiling_speed_and_heat)))
        val (compileSeg, setCompileSeg) = ui.segmented(LiveSettings.COMPILE_LABELS, live.compileMode) {
            live.compileMode = it
            live.save(this)
        }
        pso.addView(compileSeg)
        pso.addView(ui.body(str(R.string.fast_all_cores_up_to_85), Ui.DIM, 11f))
        liveSync += { setCompileSeg(live.compileMode) }
        pso.addView(ui.row(
            ui.ghost(str(R.string.compile_now)) { launchGame(psoWarmupOnly = true) },
            ui.ghost(str(R.string.clear_cache), Ui.DANGER) { clearCacheDialog() },
        ))
        col.addView(pso, ui.panelLp())
        // The game's saves live in the app's private folder: export / import / restore them here.
        saves = SavesUi(this, ui, game)
        col.addView(saves.build("04"), ui.panelLp())
        return col
    }

    /** Long side / short side of this device's screen. */
    private fun screenAspect(): Double {
        val b = windowManager.currentWindowMetrics.bounds
        return maxOf(b.width(), b.height()).toDouble() / minOf(b.width(), b.height()).coerceAtLeast(1)
    }

    private fun resolutionLabel(): String {
        val (name, w, h) = GameActivity.resolutionForHeight(renderHeight)
        val mode = live.aspectMode
        val ww = GameActivity.renderWidth(mode, h, w, screenAspect())
        if (ww == w) return "$name · $w×$h"
        return "$name · ${ww}×$h (${LiveSettings.aspectLabel(mode)})"
    }

    private fun chooseResolutionDialog() {
        val items = GameActivity.RESOLUTIONS.map { (name, w, h) -> "$name — $w×$h" }.toTypedArray()
        val current = GameActivity.RESOLUTIONS.indexOfFirst { it.third == renderHeight }
        AlertDialog.Builder(this)
            .setTitle(str(R.string.render_resolution))
            .setSingleChoiceItems(items, current) { dlg, which ->
                renderHeight = GameActivity.RESOLUTIONS[which].third
                resolutionBtn.text = resolutionLabel()
                savePrefs()
                refreshStatus()
                dlg.dismiss()
            }
            .setNegativeButton(str(R.string.cancel), null)
            .show()
    }

    // ---------------------------------------------------------------- page: graphics

    /** The longest side of a texture the game starts with: the player's choice, else what its memory profile says. */
    private fun textureMaxSide(): Int =
        textureChoice ?: GameProfiles.textureSideByItself(game.bundleId, DEVICE_RAM_MB)

    private fun sparseHeaps(): Boolean = GameProfiles.hasMemoryProfile(game.bundleId) &&
        (sparseChoice ?: GameProfiles.sparseHeapsByItself(game.bundleId, DEVICE_RAM_MB))

    private fun addTextureQuality(panel: LinearLayout) {
        // Every game's (owner, 2026-12-19; up to 0.5.6 a debug variable): MACHLATOR_TEXTURE_MAX, taken at the next start.
        panel.addView(ui.label(str(R.string.texture_quality), top = 8))
        panel.addView(ui.segmented(
            RuntimeVars.TEXTURE_SIDES.map { if (it == 0) str(R.string.full) else "$it" },
            RuntimeVars.TEXTURE_SIDES.indexOf(textureMaxSide()).coerceAtLeast(0)) { i ->
            textureChoice = RuntimeVars.TEXTURE_SIDES[i]
            savePrefs()
        }.first)
        panel.addView(ui.body(str(R.string.if_the_game_runs_out_of),
            Ui.DIM, 11f))
    }

    /** A game that runs out of memory on phones: what saves some, on by itself with 12 GB or less (owner, 2026-12-19). */
    private fun memoryProfilePanel(): View {
        val panel = ui.panel(Ui.ACCENT2)
        panel.addView(ui.header("", str(R.string.game_profile), "RAM"))
        panel.addView(ui.body(if (GameProfiles.savesMemoryByItself(game.bundleId, DEVICE_RAM_MB))
            str(R.string.this_game_needs_a_lot_of)
            else str(R.string.this_game_needs_a_lot_of_2), Ui.MUTED, 11.5f))
        addTextureQuality(panel)
        panel.addView(ui.toggle(str(R.string.memory_only_where_it_is_used),
            str(R.string.the_game_reserves_more_video_memory),
            sparseHeaps()) {
            sparseChoice = it
            savePrefs()
        }.first)
        return panel
    }

    private fun buildGraphicsPage(): View {
        val col = pageColumn()

        val drv = ui.panel(Ui.ACCENT2)
        drv.addView(ui.header("01", str(R.string.vulkan_driver), "ADRENOTOOLS"))
        driversBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        drv.addView(driversBox)
        drv.addView(ui.ghost(str(R.string.install_or_remove_drivers_components)) {
            backToLibrary(LibraryActivity.TAB_COMPONENTS)
        }, ui.full(View(this), 12))
        drv.addView(ui.body(
            str(R.string.the_driver_this_game_runs_on),
            Ui.DIM, 12f,
        ))
        col.addView(drv, ui.panelLp())

        val turbo = ui.panel(Ui.DANGER)
        turbo.addView(ui.header("02", "GPU Turbo", "KGSL"))
        val adreno = File("/dev/kgsl-3d0").exists()
        val (turboSeg, sel) = ui.segmented(LiveSettings.TURBO_LABELS, live.gpuTurbo, Ui.DANGER) { i ->
            // Not an Adreno phone: there is no KGSL device to ask (the runtime's request would only log a failure).
            live.gpuTurbo = if (adreno) i else LiveSettings.TURBO_OFF
            if (!adreno) turboSelect(LiveSettings.TURBO_OFF)
            savePrefs()
            refreshStatus()
        }
        turboSelect = sel
        liveSync += { turboSelect(live.gpuTurbo) }
        turbo.addView(turboSeg, ui.full(turboSeg, 8))
        turbo.addView(ui.body(
            str(R.string.adreno_only_kgsl_max_clock_while),
            Ui.DIM, 11f,
        ))
        if (!adreno) {
            turbo.addView(ui.body(str(R.string.not_available_this_phone_s_gpu), Ui.DIM, 11f))
        }
        col.addView(turbo, ui.panelLp())

        col.addView(buildFrameGenPanel(), ui.panelLp())

        // The engine's graphics switches moved into the game itself (gear -> "Game graphics": presets per group,
        // applied while the game runs). The user.ini editor and the Potato preset of earlier builds are gone; a
        // user.ini they left behind is still applied at every start, so it is shown here until it is removed.
        val gfx = ui.panel(Ui.ACCENT2)
        gfx.addView(ui.header("04", str(R.string.game_graphics), str(R.string.in_game_2)))
        // The presets are made of Cyberpunk 2077's engine variables (GameGraphics): only that game has them in its
        // panel. Up to 0.2.90 every game's page promised them.
        if (GameProfiles.hasGraphicsPresetsNote(game.profileId)) gfx.addView(ui.body(
            str(R.string.shadows_fog_reflections_lighting_anti_aliasing),
            Ui.MUTED, 11.5f,
        ))
        if (!GameProfiles.hasMemoryProfile(game.bundleId)) addTextureQuality(gfx)
        // Unreal Engine 5 games: Nanite off (user, 2026-12-15), taken at the next start through the game's saved Engine.ini.
        if (game.engine == "UE5" || game.engine.startsWith("UE 5")) {
            val (naniteRow, naniteSw) = ui.toggle(LiveSettings.NANITE_OFF_TITLE, LiveSettings.NANITE_OFF_TEXT, live.naniteOff) {
                live.naniteOff = it
                live.save(this)
            }
            gfx.addView(naniteRow)
            liveSync += { if (naniteSw.isChecked != live.naniteOff) naniteSw.isChecked = live.naniteOff }
            // r.PSOPrecaching=0 + r.ShaderPipelineCache.Enabled=0 (owner, 2026-12-16): no pipelines built ahead of time.
            val (psoRow, psoSw) = ui.toggle(LiveSettings.PSO_PRECACHE_OFF_TITLE, LiveSettings.PSO_PRECACHE_OFF_TEXT,
                live.psoPrecacheOff) {
                live.psoPrecacheOff = it
                live.save(this)
            }
            gfx.addView(psoRow)
            liveSync += { if (psoSw.isChecked != live.psoPrecacheOff) psoSw.isChecked = live.psoPrecacheOff }
        }
        // The game's MetalFX upscaler: which implementation runs it (0.1.237); also in the in-game panel. Only for a game
        // that has run one (user, 2026-12-14): elsewhere the choice changes nothing and stays hidden.
        startMfxProbe()
        val mfxBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        gfx.addView(mfxBox)
        val mfxAbsent = ui.body("", Ui.DIM, 11f)
        gfx.addView(mfxAbsent)
        fun paintMfxBox() {
            val named = mfx?.upscalerNamed
            mfxBox.visibility = if (mfxRan) View.VISIBLE else View.GONE
            mfxAbsent.visibility = if (named != null && !mfxRan) View.VISIBLE else View.GONE
            mfxAbsent.text = if (named == true)
                str(R.string.the_game_s_files_have_a)
            else str(R.string.the_game_has_no_metalfx_upscaler)
        }
        mfxSync += { paintMfxBox() }
        paintMfxBox()
        mfxBox.addView(ui.label(str(R.string.metalfx_upscaler_game), top = 8))
        val mfxChoices = MtlfxUpscaler.choices()
        fun mfxIndex() = MtlfxUpscaler.indexIn(mfxChoices, MtlfxUpscaler.inUse(live.mtlfxUpscaler))
        val (mfxSeg, setMfx) = ui.segmented(mfxChoices.map { MtlfxUpscaler.label(it) }, mfxIndex(), Ui.ACCENT2) { i ->
            // Tapped again, FSR 4 Lite keeps its switch for the NPU.
            if (i != mfxIndex()) live.mtlfxUpscaler = mfxChoices[i]
            live.save(this)
            liveSync.forEach { it() }
        }
        val npuBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun paintNpu() {
            npuBox.removeAllViews()
            if (!MtlfxUpscaler.isLite(live.mtlfxUpscaler)) return
            val pack = Components.npuPack(this)
            if (pack == null) {
                npuBox.addView(ui.body(
                    if (!Components.npuPossible()) str(R.string.fsr_4_lite_runs_on_the)
                    else str(R.string.fsr_4_lite_runs_on_the_2),
                    Ui.MUTED, 11.5f))
                return
            }
            npuBox.addView(ui.toggle(str(R.string.fsr_4_lite_on_the_npu_2),
                str(R.string.more_fps_slower_controls_the_picture),
                live.mtlfxUpscaler == MtlfxUpscaler.FSR4_LITE_NPU) { on ->
                live.mtlfxUpscaler = if (on) MtlfxUpscaler.FSR4_LITE_NPU else MtlfxUpscaler.FSR4_LITE
                live.save(this)
            }.first)
            if (Components.npuPacks(this).size > 1) npuBox.addView(ui.ghost(str(R.string.npu_files_2) + pack.title) {
                Components.chooseNpuPack(this) { paintNpu() }
            }, ui.full(npuBox, 8))
            else npuBox.addView(ui.body(pack.title, Ui.MUTED, 11.5f))
            Components.npuWarning(pack.arch)?.let { npuBox.addView(ui.body(it, Ui.WARN, 11.5f)) }
        }
        fun paintMfx() {
            setMfx(mfxIndex())
            paintNpu()
        }
        liveSync += { paintMfx() }
        mfxBox.addView(mfxSeg, ui.full(mfxSeg, 8))
        mfxBox.addView(npuBox)
        paintMfx()
        mfxBox.addView(ui.body(
            str(R.string.when_metalfx_is_the_upscaler_chosen),
            Ui.DIM, 11f,
        ))
        val oldIni = File(dataDir(), "config_overrides/user.ini")
        if (oldIni.exists()) {
            val note = ui.body(str(R.string.a_user_ini_from_an_old), Ui.DANGER, 11.5f)
            gfx.addView(note)
            var del: View? = null
            del = ui.ghost(str(R.string.delete_the_old_user_ini), Ui.DANGER) {
                oldIni.delete()
                note.text = str(R.string.the_old_user_ini_was_deleted)
                note.setTextColor(Ui.MUTED)
                del?.visibility = View.GONE
            }
            gfx.addView(del, ui.full(View(this), 8))
        }
        addGpuFaultNote(gfx)
        col.addView(gfx, ui.panelLp())
        if (GameProfiles.hasMemoryProfile(game.bundleId)) col.addView(memoryProfilePanel(), ui.panelLp())

        // Low latency and ADPF: launcher settings since 0.1.198 (the markers machlator_no_low_latency / machlator_adpf
        // are gone), also in the in-game panel, applied while the game runs.
        val pace = ui.panel(Ui.ACCENT)
        pace.addView(ui.header("05", str(R.string.latency_and_power), "LATENCY / ADPF"))
        val (latRow, latSw) = ui.toggle(
            str(R.string.low_latency),
            str(R.string.without_frame_generation_the_next_frame),
            live.lowLatency,
        ) { live.lowLatency = it; live.save(this) }
        liveSync += { if (latSw.isChecked != live.lowLatency) latSw.isChecked = live.lowLatency }
        pace.addView(latRow)
        pace.addView(ui.label(str(R.string.adpf_android_performance_hints), top = 6))
        val (adpfSeg, setAdpf) = ui.segmented(LiveSettings.ADPF_LABELS, live.adpf, Ui.ACCENT2) { i ->
            live.adpf = i
            live.save(this)
        }
        liveSync += { setAdpf(live.adpf) }
        pace.addView(adpfSeg, ui.full(adpfSeg, 8))
        pace.addView(ui.body(
            str(R.string.android_learns_how_much_of_the),
            Ui.DIM, 11f,
        ))
        col.addView(pace, ui.panelLp())
        return col
    }

    /**
     * shader_cache/v<N>/gpu_faults.txt: one "<tag> e<epoch> d=<driver> <context>" line per GPU fault the runtime blamed
     * on a shader. With two lines for one driver (runtime kGpuFaultStrikes) the shader runs there as an empty stub
     * and the picture is incomplete: in 0.1.176-0.1.189 the volumetric fog (cs:9e8b) was such a stub on Turnip for
     * hours unnoticed. The list is shown here with a reset. Lines of an older retry epoch still show until the next
     * game start drops them.
     */
    private fun addGpuFaultNote(panel: LinearLayout) {
        val files = shaderCacheDir().listFiles { f -> f.isDirectory && f.name.matches(Regex("v\\d+")) }
            ?.map { File(it, "gpu_faults.txt") }?.filter { it.isFile } ?: emptyList()
        val counts = LinkedHashMap<String, Int>()
        for (f in files) {
            val lines = try { f.readLines() } catch (_: Exception) { emptyList() }
            for (line in lines) {
                val parts = line.trim().split(' ')
                val tag = parts.firstOrNull() ?: continue
                if (tag.length != 15 || tag[2] != ':') continue
                val drv = parts.firstOrNull { it.startsWith("d=") }?.substring(2) ?: str(R.string.driver_not_recorded)
                val key = "$tag ($drv)"
                counts[key] = (counts[key] ?: 0) + 1
            }
        }
        if (counts.isEmpty()) return
        val stubs = counts.count { it.value >= 2 }
        val list = counts.entries.joinToString("\n") { (k, n) ->
            str(R.string.faults, k, n) +
                if (n >= 2) str(R.string.disabled_stub) else str(R.string.works_under_suspicion)
        }
        val note = ui.body(
            (if (stubs > 0) str(R.string.shaders_disabled_after_gpu_faults_the_2) else str(R.string.shaders_suspected_in_gpu_faults)) +
                str(R.string.a_reset_brings_them_back_if, list),
            if (stubs > 0) Ui.DANGER else Ui.MUTED, 11.5f,
        )
        panel.addView(note)
        var del: View? = null
        del = ui.ghost(str(R.string.reset_the_gpu_fault_list), Ui.DANGER) {
            val ok = files.all { !it.exists() || it.delete() }
            note.text = if (ok) str(R.string.gpu_fault_list_reset_all_shaders)
            else str(R.string.could_not_delete_the_gpu_fault)
            note.setTextColor(Ui.MUTED)
            if (ok) del?.visibility = View.GONE
        }
        panel.addView(del, ui.full(View(this), 8))
    }

    // ---- frame generation (LSFG) ----

    private fun lsfgDll(): File = Components.lsfgDll(this)

    private fun buildFrameGenPanel(): View {
        val fg = ui.panel(Ui.ACCENT)
        fg.addView(ui.header("03", str(R.string.frame_generation), "LSFG / FSR 3.1"))
        fg.addView(ui.body(
            str(R.string.frames_inserted_between_the_game_s),
            Ui.MUTED, 11.5f,
        ))
        // The engine choice only for a game that has run its MetalFX upscaler (FSR 3.1 needs its motion vectors); any other
        // game gets LSFG and no choice (user, 2026-12-09 and 2026-12-14). LSFG's own settings show only while it is on.
        startMfxProbe()
        val engineBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fg.addView(engineBox)
        engineBox.addView(ui.label(str(R.string.engine)))
        lateinit var paintFg: () -> Unit
        val (engine, setEngine) = ui.segmented(LiveSettings.FG_ENGINE_LABELS, live.fgEngine.coerceIn(0, 1)) { i ->
            live.fgEngine = i
            savePrefs()
            refreshStatus()
            paintFg()
        }
        engineBox.addView(engine)
        lsfgStatusText = TextView(this).apply {
            textSize = 13f
            typeface = Ui.MEDIUM
            setPadding(0, dp(10), 0, 0)
        }
        fg.addView(lsfgStatusText)
        fg.addView(ui.ghost(str(R.string.lossless_dll_is_installed_in_components)) {
            backToLibrary(LibraryActivity.TAB_COMPONENTS)
        }, ui.full(View(this), 10))
        fg.addView(ui.label(str(R.string.frame_multiplier)))
        val (mult, setMult) = ui.segmented(LiveSettings.FRAME_GEN_LABELS,
            LiveSettings.FRAME_GEN_VALUES.indexOf(live.frameGen).coerceAtLeast(0)) { i ->
            live.frameGen = LiveSettings.FRAME_GEN_VALUES[i]
            savePrefs()
            refreshStatus()
            paintFg()
        }
        fg.addView(mult)
        val lsfgBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fg.addView(lsfgBox)
        lsfgBox.addView(ui.label(str(R.string.motion_field_resolution_flow_scale)))
        val (flow, setFlow) = ui.segmented(LiveSettings.FG_FLOW_VALUES.map { "$it %" },
            LiveSettings.FG_FLOW_VALUES.indexOf(live.fgFlow).coerceAtLeast(0)) { i ->
            live.fgFlow = LiveSettings.FG_FLOW_VALUES[i]
            savePrefs()
        }
        lsfgBox.addView(flow)
        lsfgBox.addView(ui.label(str(R.string.mode)))
        val (perf, setPerf) = ui.segmented(listOf(str(R.string.performance), str(R.string.quality)), if (live.fgPerformance) 0 else 1) { i ->
            live.fgPerformance = i == 0
            savePrefs()
        }
        lsfgBox.addView(perf)
        paintFg = {
            engineBox.visibility = if (mfxRan) View.VISIBLE else View.GONE
            val lsfg = LiveSettings.effectiveFgEngine(live.fgEngine, mfxRan) == LiveSettings.FG_ENGINE_LSFG
            lsfgBox.visibility = if (lsfg && live.frameGen != 0) View.VISIBLE else View.GONE
        }
        mfxSync += { paintFg() }
        liveSync += {
            setEngine(live.fgEngine.coerceIn(0, 1))
            setMult(LiveSettings.FRAME_GEN_VALUES.indexOf(live.frameGen).coerceAtLeast(0))
            setFlow(LiveSettings.FG_FLOW_VALUES.indexOf(live.fgFlow).coerceAtLeast(0))
            setPerf(if (live.fgPerformance) 0 else 1)
            paintFg()
        }
        paintFg()
        fg.addView(ui.body(str(R.string.smoother_picture_but_the_response_comes),
            Ui.DIM, 11f))

        // Only for a game whose files name MTLFXFrameInterpolator (user, 2026-12-09).
        val gameFgBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fg.addView(gameFgBox)
        // The game's own frame generation (its "MetalFX" setting): which generator makes the frame (0.1.201).
        gameFgBox.addView(ui.label(str(R.string.game_frame_generation_metalfx_generator), top = 10))
        val (gfgSeg, setGfg) = ui.segmented(LiveSettings.GAME_FG_LABELS, LiveSettings.gameFgIndex(live.gameFgEngine),
            Ui.ACCENT2) { i ->
            live.gameFgEngine = LiveSettings.GAME_FG_CHOICES[i]
            live.save(this)
        }
        gameFgBox.addView(gfgSeg, ui.full(gfgSeg, 8))
        liveSync += { setGfg(LiveSettings.gameFgIndex(live.gameFgEngine)) }
        gameFgBox.addView(ui.body(str(R.string.works_when_graphics_frame_generation_metalfx), Ui.DIM, 11f))

        gameFgBox.visibility = if (mfxFrameGen) View.VISIBLE else View.GONE
        mfxSync += { gameFgBox.visibility = if (mfxFrameGen) View.VISIBLE else View.GONE }
        // Only Cyberpunk 2077 (its profile) has this menu.
        if (::game.isInitialized && GameProfiles.hasGameFrameGeneration(game.profileId)) {
            // The game's FSR 3 frame generation: always in the game's Frame Generation menu since 0.1.243 (0.1.238-0.1.242
            // behind a launcher test switch). It needs AMD FSR 3 in Resolution Scaling (the game's own upscaler, which
            // gives the generator its sizes; always listed and the first-run default since 0.1.241).
            fg.addView(ui.label(str(R.string.game_frame_generation_fsr_3), top = 10))
            fg.addView(ui.body(str(R.string.in_the_game_graphics_resolution_scaling), Ui.DIM, 11f))
        }
        return fg
    }

    private fun refreshLsfg() {
        if (!::lsfgStatusText.isInitialized) return
        val f = lsfgDll()
        if (f.exists()) {
            lsfgStatusText.text = str(R.string.lossless_dll_installed) + sizeText(f.length())
            lsfgStatusText.setTextColor(Ui.OK)
        } else {
            lsfgStatusText.text = str(R.string.lossless_dll_not_chosen_frame_generation)
            lsfgStatusText.setTextColor(Ui.WARN)
        }
    }

    // ---- drivers ----

    private fun refreshDrivers() {
        val drivers = DriverStore.list(this)
        if (driverId.isNotEmpty() && drivers.none { it.id == driverId }) {
            driverId = DriverStore.SYSTEM_ID
            savePrefs()
        }
        if (!::driversBox.isInitialized) return  // the graphics page is not made yet: its list is filled when it is
        driversBox.removeAllViews()
        driversBox.addView(driverRow(null))
        drivers.forEach { driversBox.addView(driverRow(it)) }
        refreshStatus()
    }

    private fun driverRow(d: DriverStore.Driver?): View {
        val id = d?.id ?: DriverStore.SYSTEM_ID
        val on = id == driverId
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = RoundDrawable(if (on) Ui.ACCENT_SOFT else Ui.SURFACE_HI, if (on) Ui.ACCENT else 0,
                if (on) dp(1).toFloat() else 0f, dp(16).toFloat())
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setOnClickListener { chooseDriver(d) }
        }
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(this).apply {
            text = d?.name ?: str(R.string.system_driver)
            setTextColor(Ui.TEXT)
            textSize = 15f
            typeface = Ui.MEDIUM
        })
        val meta = if (d == null) {
            str(R.string.built_into_the_phone)
        } else {
            listOf(d.vendor, d.driverVersion, sizeText(d.sizeBytes)).filter { it.isNotBlank() }.joinToString(" · ")
        }
        texts.addView(TextView(this).apply {
            text = meta
            setTextColor(Ui.MUTED)
            textSize = 12.5f
            setPadding(0, dp(2), 0, 0)
        })
        if (d != null && d.minApi > Build.VERSION.SDK_INT) {
            texts.addView(TextView(this).apply {
                text = str(R.string.needs_android_api, d.minApi)
                setTextColor(Ui.WARN)
                textSize = 12.5f
            })
        }
        row.addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        if (on) {
            row.addView(android.widget.ImageView(this).apply { setImageDrawable(IconDrawable(Icon.CHECK, Ui.ACCENT)) },
                LinearLayout.LayoutParams(dp(22), dp(22)))
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, dp(4))
            addView(row)
        }
    }

    private fun chooseDriver(d: DriverStore.Driver?) {
        driverId = d?.id ?: DriverStore.SYSTEM_ID
        savePrefs()
        refreshDrivers()
        if (d != null && d.minApi > Build.VERSION.SDK_INT) {
            Toast.makeText(this, str(R.string.the_driver_needs_api_this_device, d.minApi, Build.VERSION.SDK_INT), Toast.LENGTH_LONG).show()
        }
    }

    // ---------------------------------------------------------------- page: system

    private fun buildSystemPage(): View {
        val col = pageColumn()
        val p = prefs()

        val access = ui.panel(Ui.DANGER)
        access.addView(ui.header("01", str(R.string.file_access), "STORAGE"))
        permStatusText = ui.body("", Ui.TEXT, 12.5f)
        access.addView(permStatusText)
        permButton = ui.ghost(str(R.string.grant_all_files_access), Ui.DANGER) { requestAllFilesAccess() }
        access.addView(permButton, ui.full(View(this), 10))
        // Shown only while access is missing (the launcher's Settings page has the switch too).
        if (!Environment.isExternalStorageManager()) col.addView(access, ui.panelLp())

        // A game from a PC: where it comes from and the phone's cache of it (the same setting as in "Games from a PC").
        if (this.game.isNet) {
            val net = ui.panel(Ui.ACCENT)
            net.addView(ui.header("02", str(R.string.game_from_a_pc), "NETWORK"))
            val host = NetHosts.find(this, this.game.netHost)
            net.addView(ui.stat(str(R.string.pc), host?.let { "${it.name} (${it.addr})" } ?: this.game.netHost, Ui.TEXT))
            net.addView(ui.stat(str(R.string.cache_folder), GameLibrary.netCacheDir(this, this.game.id).absolutePath, Ui.TEXT))
            net.addView(NetHosts.cacheSizeBlock(this, ui))
            col.addView(net, ui.panelLp())
        }

        val ingame = ui.panel(Ui.ACCENT2)
        ingame.addView(ui.header("03", str(R.string.in_game), "HUD / PAD"))
        ingame.addView(ui.label(str(R.string.hud_over_the_game), top = 0))
        val (hud, setHud) = ui.segmented(LiveSettings.HUD_LABELS, live.hudMode) { i ->
            live.hudMode = i
            live.save(this)
        }
        ingame.addView(hud)
        ingame.addView(ui.body(str(R.string.compact_default_frames_per_second_and),
            Ui.DIM, 11f))
        ingame.addView(ui.divider())
        val (padRow, padSw) = ui.toggle(str(R.string.touch_controls),
            str(R.string.on_screen_controls_a_usb_bluetooth),
            live.padEnabled) { live.padEnabled = it; live.save(this) }
        ingame.addView(padRow)
        // Also in the game, on the panel's Profile page; here for a start that it would keep from getting that far.
        if (GameProfiles.hasOwnGamepadSwitch(this.game.profileId)) {
            val (ownRow, ownSw) = ui.toggle(LiveSettings.OWN_GAMEPAD_TITLE, LiveSettings.OWN_GAMEPAD_TEXT, live.ownGamepad) {
                live.ownGamepad = it
                live.save(this)
            }
            ingame.addView(ownRow)
            liveSync += { if (ownSw.isChecked != live.ownGamepad) ownSw.isChecked = live.ownGamepad }
        }
        // The list is read from disk each time: the game process (editor, in-game panel) changes it too.
        var controlProfiles = ControlStore.load(this)
        lateinit var padBlock: ControlProfilesBlock
        padBlock = ControlProfilesBlock(this, ui, { controlProfiles }, onChanged = {}, onEdit = null,
            // A layout as a JSON file, through the system's file picker (the clipboard works in the game as well).
            onExportFile = { name, text ->
                layoutExportText = text
                startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "application/json"
                    putExtra(Intent.EXTRA_TITLE, name)
                }, REQ_EXPORT_LAYOUT)
            },
            onImportFile = {
                onLayoutFile = { text ->
                    // The list as it is on disk now: the game may have changed it since this screen was built.
                    controlProfiles = ControlStore.load(this)
                    padBlock.importText(text)
                }
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                }, REQ_IMPORT_LAYOUT)
            })
        ingame.addView(padBlock.root)
        val (sens, sensBar) = ui.slider(str(R.string.look_sensitivity_swipe_mouse_stick),
            LiveSettings.LOOK_SENS_MIN, LiveSettings.LOOK_SENS_MAX, live.lookSens, { "$it %" },
            onChange = { live.lookSens = it },
            onDone = { live.save(this) },
            step = 10,
        )
        ingame.addView(sens)
        ingame.addView(ui.label(str(R.string.cursor_in_keyboard_and_mouse_layouts), top = 4))
        val (pointerSpeed, pointerSpeedBar) = ui.slider(str(R.string.pointer_speed),
            LiveSettings.LOOK_SENS_MIN, LiveSettings.LOOK_SENS_MAX, live.pointerSpeed, { "$it %" },
            onChange = { live.pointerSpeed = it },
            onDone = { live.save(this) },
            step = 10,
        )
        pointerSpeed.visibility = if (live.pointerMouse) View.VISIBLE else View.GONE
        val (pointer, setPointer) = ui.segmented(LiveSettings.POINTER_LABELS, if (live.pointerMouse) 1 else 0) { i ->
            live.pointerMouse = i == 1
            live.save(this)
            pointerSpeed.visibility = if (live.pointerMouse) View.VISIBLE else View.GONE
        }
        ingame.addView(pointer)
        ingame.addView(pointerSpeed)
        ingame.addView(ui.body(str(R.string.touch_the_cursor_is_under_the_2),
            Ui.DIM, 11f))
        ingame.addView(ui.label(str(R.string.auto_hide_when_not_touched), top = 4))
        val (hide, setHide) = ui.segmented(LiveSettings.AUTO_HIDE_LABELS,
            LiveSettings.AUTO_HIDE_SECONDS.indexOf(live.padAutoHideSec).coerceAtLeast(0)) { i ->
            live.padAutoHideSec = LiveSettings.AUTO_HIDE_SECONDS[i]
            live.save(this)
        }
        ingame.addView(hide)
        val (opacity, opacityBar) = ui.slider(str(R.string.opacity), 20, 100, live.padOpacity, { "$it %" },
            onChange = { live.padOpacity = it },
            onDone = { live.save(this) },
            step = 5,
        )
        ingame.addView(opacity)
        ingame.addView(ui.body(str(R.string.hidden_buttons_keep_working_the_first), Ui.DIM, 11f))
        liveSync += {
            setHud(live.hudMode)
            if (padSw.isChecked != live.padEnabled) padSw.isChecked = live.padEnabled
            controlProfiles = ControlStore.load(this)
            padBlock.refresh()
            syncBar(sensBar, ui.sliderProgress(live.lookSens, LiveSettings.LOOK_SENS_MIN, LiveSettings.LOOK_SENS_MAX, 10))
            setPointer(if (live.pointerMouse) 1 else 0)
            pointerSpeed.visibility = if (live.pointerMouse) View.VISIBLE else View.GONE
            syncBar(pointerSpeedBar, ui.sliderProgress(live.pointerSpeed, LiveSettings.LOOK_SENS_MIN, LiveSettings.LOOK_SENS_MAX, 10))
            setHide(LiveSettings.AUTO_HIDE_SECONDS.indexOf(live.padAutoHideSec).coerceAtLeast(0))
            syncBar(opacityBar, ui.sliderProgress(live.padOpacity, 20, 100, 5))
        }
        col.addView(ingame, ui.panelLp())

        val ram = ui.panel(Ui.DANGER)
        ram.addView(ui.header("04", str(R.string.memory_for_the_game), "RAM"))
        // Each game its own since 0.4.13 (LiveSettings.gameRamMb); up to 0.4.12 one value, shown for Cyberpunk 2077 only.
        val (ramSeg, setRamSeg) = ui.segmented(GAME_RAM_LABELS, GAME_RAM_OPTIONS_MB.indexOf(gameRamMb).coerceAtLeast(0)) { i ->
            gameRamMb = GAME_RAM_OPTIONS_MB[i]
            live.save(this)
            refreshStatus()
        }
        liveSync += { setRamSeg(GAME_RAM_OPTIONS_MB.indexOf(gameRamMb).coerceAtLeast(0)) }
        ram.addView(ramSeg)
        val unreal = game.engine.startsWith("UE")
        if (!GameProfiles.hasOwnMemoryText(this.game.profileId)) ram.addView(ui.body(
            str(R.string.what_the_game_is_told_the) +
                if (unreal) str(R.string.unreal_games_also_get_a_limit) else "",
            Ui.DIM, 11f,
        )) else ram.addView(ui.body(
            str(R.string.how_much_memory_the_game_may),
            Ui.DIM, 11f,
        ))
        // Cyberpunk 2077's profile turns the setting into budgets the game keeps (texture detail, ray tracing cache); an
        // Unreal game gets a texture pool limit (LiveSettings.ueCvars); any other game is told a smaller machine.
        col.addView(ram, ui.panelLp())

        val cpu = ui.panel(Ui.ACCENT)
        cpu.addView(ui.header("05", str(R.string.cpu_cores), "AFFINITY"))
        val cpuStatus = ui.body("", Ui.TEXT, 12f)
        fun cpuText() { cpuStatus.text = str(R.string.cores_available_to_the_game, live.cpuSummary()) }
        cpuText()
        cpu.addView(cpuStatus)
        val (grid, repaintCores) = ui.chips(LiveSettings.coreLabels(), 4, isOn = { live.coreEnabled(it) }) { i ->
            if (live.toggleCore(i)) { live.save(this); cpuText() }
            else Toast.makeText(this, str(R.string.at_least_one_core_must_stay), Toast.LENGTH_SHORT).show()
        }
        cpu.addView(grid, ui.full(View(this), 8))
        cpu.addView(ui.ghost(str(R.string.all_cores), Ui.ACCENT2) {
            live.cpuMask = 0L
            live.save(this)
            cpuText()
            repaintCores()
        }, ui.full(View(this), 8))
        cpu.addView(ui.body(str(R.string.all_by_default_the_game_does), Ui.DIM, 11f))
        liveSync += { cpuText(); repaintCores() }
        col.addView(cpu, ui.panelLp())

        // HDR10 output (off by default): with it on the game may switch the window to HDR10. On a Motorola edge 70 max
        // that window showed Cyberpunk 2077 dark grey without colours; off, the game's HDR frame is tone-mapped to SDR.
        val hdr = ui.panel(Ui.ACCENT)
        hdr.addView(ui.header("", "HDR", "HDR10"))
        val (hdrRow, hdrSw) = ui.toggle(str(R.string.hdr_output_test),
            str(R.string.the_game_may_turn_the_screen),
            live.hdrOutput) { live.hdrOutput = it; live.save(this) }
        hdr.addView(hdrRow)
        liveSync += { if (hdrSw.isChecked != live.hdrOutput) hdrSw.isChecked = live.hdrOutput }
        col.addView(hdr, ui.panelLp())

        // A game from the Mac App Store checks its receipt at start (Apple's scheme: the receipt is signed for the
        // network address of the Mac it was downloaded on) and quits at once when it does not match (exit 173).
        appStoreBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(appStoreBox, ui.panelLp())
        refreshAppStoreBox()

        // A game that bundles the Steam API: "Steam DRM-free" bypasses the ownership check by pretending SteamAPI_Init
        // succeeded. Shown for any game with steam_api.bundle / libsteam_api.dylib / steam_appid.txt, not only Steam installs.
        if (hasSteamApi()) {
            val steam = ui.panel(Ui.ACCENT)
            steam.addView(ui.header("", "Steam", "DRM-FREE"))
            val (row, _) = ui.toggle(str(R.string.steam_drm_free),
                str(R.string.on_the_game_believes_steam_is),
                steamDrmFree) { steamDrmFree = it; savePrefs() }
            steam.addView(row)
            col.addView(steam, ui.panelLp())
        }

        // Only for a game that ships the Discord SDK next to its executable (Palworld: libdiscord_partner_sdk.dylib).
        val discordLib = discordSdkLibrary()
        if (discordLib != null) {
            val discord = ui.panel(Ui.ACCENT)
            discord.addView(ui.header("", "Discord", "SDK"))
            val (row, _) = ui.toggle(str(R.string.disable_discord_sdk),
                str(R.string.the_game_s_is_replaced_by, discordLib),
                discordStub) { discordStub = it; savePrefs() }
            discord.addView(row)
            col.addView(discord, ui.panelLp())
        }

        val launch = ui.panel(Ui.ACCENT)
        launch.addView(ui.header("", str(R.string.launch_options), "ARGS"))
        fun optionsField(text: String, example: String) = ui.input(text).apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            isSingleLine = false
            maxLines = 6
            gravity = Gravity.TOP or Gravity.START
            hint = example
            setOnFocusChangeListener { _, focused -> if (!focused) savePrefs() }
        }
        launchOptionsField = optionsField(prefs().getString(LogStorage.KEY_LAUNCH_OPTIONS, "") ?: "", "-windowed")
        launch.addView(launchOptionsField)
        launch.addView(ui.body(str(R.string.given_to_this_game_when_it), Ui.DIM, 11f))
        if (isJavaGame()) {
            launch.addView(ui.label(str(R.string.java_options), top = 14))
            javaOptionsField = optionsField(prefs().getString(LogStorage.KEY_JAVA_OPTIONS, "") ?: "", "-Xmx2g")
            launch.addView(javaOptionsField)
            launch.addView(ui.body(str(R.string.for_the_java_inside_the_game), Ui.DIM, 11f))
            val preset = GameProfiles.javaOptionsByItself(game.bundleId, DEVICE_RAM_MB)
            if (preset.isNotEmpty()) {
                launch.addView(ui.body(str(R.string.this_game_already_starts_with_what, preset), Ui.DIM, 11f))
            }
        }
        col.addView(launch, ui.panelLp())

        val about = ui.panel(Ui.DIM)
        about.addView(ui.header("06", str(R.string.about_2), "BUILD"))
        about.addView(ui.stat(str(R.string.version), appVersion(), Ui.TEXT))
        about.addView(ui.stat(str(R.string.package_text), packageName, Ui.TEXT))
        about.addView(ui.stat(str(R.string.device), "${Build.MANUFACTURER} ${Build.MODEL}", Ui.TEXT))
        about.addView(ui.stat("Android", "${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})", Ui.TEXT))
        about.addView(ui.stat("SoC", SocNames.display(), Ui.TEXT))
        about.addView(ui.stat("CPU", LiveSettings.coreClassesText(), Ui.TEXT))
        if (DEVICE_RAM_MB > 0) {
            about.addView(ui.stat("RAM", String.format(Locale.US, str(R.string.size_gb), DEVICE_RAM_MB / 1024.0), Ui.TEXT))
        }
        col.addView(about, ui.panelLp())
        return col
    }

    private fun syncBar(bar: SeekBar, progress: Int) {
        if (bar.progress != progress) bar.progress = progress
    }

    // ---------------------------------------------------------------- page: debug

    private fun buildDebugPage(): View {
        val col = pageColumn()

        val master = ui.panel(Ui.DANGER)
        master.addView(ui.header("01", str(R.string.debug_mode), "DEBUG"))
        master.addView(ui.toggle(
            str(R.string.apply_debug_settings),
            str(R.string.off_the_game_starts_clean_with),
            debugMode,
        ) { on ->
            debugMode = on
            live.debugMode = on  // Debug-only choices apply only in debug mode
            debugBody.visibility = if (on) View.VISIBLE else View.GONE
            savePrefs()
            refreshStatus()
            liveSync.forEach { it() }
        }.first)
        col.addView(master, ui.panelLp())

        debugBody = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (debugMode) View.VISIBLE else View.GONE
        }
        col.addView(debugBody)

        val run = ui.panel(Ui.ACCENT)
        run.addView(ui.header("02", str(R.string.diagnostic_run), "SIGALRM"))
        val limits = listOf(0, 15, 30)
        val (seg, _) = ui.segmented(listOf(str(R.string.no_limit), str(R.string.t_15_s), str(R.string.t_30_s)), limits.indexOf(alarmSec).coerceAtLeast(0)) { i ->
            alarmSec = limits[i]
            savePrefs()
            refreshStatus()
        }
        run.addView(seg)
        run.addView(ui.body(str(R.string.t_15_30_sec_the_game_quits), Ui.DIM, 11f))
        debugBody.addView(run, ui.panelLp())

        val diag = ui.panel(Ui.ACCENT2)
        diag.addView(ui.header("03", str(R.string.logs_and_diagnostics), "DIAG"))
        diag.addView(ui.toggle(str(R.string.performance_diagnostics),
            str(R.string.frame_gpu_profile_gpu_top_driver), perfDiag) {
            perfDiag = it; savePrefs(); refreshStatus()
        }.first)
        diag.addView(ui.toggle(str(R.string.verbose_debug_logs), str(R.string.mlr_logd_many_more_lines_in), debugLog) {
            debugLog = it; savePrefs(); refreshStatus()
        }.first)
        diag.addView(ui.toggle(str(R.string.shader_debugging),
            str(R.string.air_dump_of_all_stubs_and), shaderDebug) {
            shaderDebug = it; savePrefs(); refreshStatus()
        }.first)
        diag.addView(ui.toggle(str(R.string.gpu_breadcrumbs),
            str(R.string.for_gpu_crashes_device_lost_marks),
            gpuBreadcrumbs) {
            gpuBreadcrumbs = it; savePrefs(); refreshStatus()
        }.first)
        val (waitRow, waitSw) = ui.toggle(str(R.string.wait_for_shader_compiles),
            str(R.string.normally_what_the_game_draws_for),
            live.waitForShaders) {
            live.waitForShaders = it; live.save(this); refreshStatus()
        }
        diag.addView(waitRow)
        liveSync += { if (waitSw.isChecked != live.waitForShaders) waitSw.isChecked = live.waitForShaders }
        diag.addView(ui.label(str(R.string.split_large_indexed_draws)))
        val splitModes = listOf(MachlatorJni.SPLIT_DRAWS_AUTO, MachlatorJni.SPLIT_DRAWS_OFF, MachlatorJni.SPLIT_DRAWS_ON)
        val (splitSeg, _) = ui.segmented(listOf(str(R.string.auto), str(R.string.off_2), str(R.string.on)),
            splitModes.indexOf(splitDraws).coerceAtLeast(0)) { i ->
            splitDraws = splitModes[i]; savePrefs(); refreshStatus()
        }
        diag.addView(splitSeg)
        diag.addView(ui.body(str(R.string.for_device_lost_on_adreno_830), Ui.DIM, 11f))
        diag.addView(ui.label(str(R.string.environment_variables), top = 14))
        val switchesValue = TextView(this).apply {
            setTextColor(Ui.ACCENT2)
            textSize = 13f
            typeface = Ui.MEDIUM
        }
        val switchesField = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48)
            background = RoundDrawable(Ui.BG_DEEP, Ui.LINE, dp(1).toFloat(), dp(12).toFloat())
            setPadding(dp(12), dp(10), dp(12), dp(10))
            addView(switchesValue, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(TextView(this@MainActivity).apply {
                text = "▾"
                setTextColor(Ui.MUTED)
                textSize = 15f
                setPadding(dp(10), 0, 0, 0)
            })
            ui.tappable(this, 12f)
            ui.once(this) { chooseRuntimeSwitchesDialog(switchesValue) }
        }
        diag.addView(switchesField, ui.full(View(this), 6))
        diag.addView(ui.body(str(R.string.tap_to_choose_the_runtime_s), Ui.DIM, 11f))
        envVarsField = ui.input(prefs().getString(LogStorage.KEY_ENV_VARS, "") ?: "").apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            isSingleLine = false
            minLines = 2
            maxLines = 8
            gravity = Gravity.TOP or Gravity.START
            hint = "MACHLATOR_SHADER_AUDIT=1"
            setOnFocusChangeListener { _, focused -> if (!focused) { savePrefs(); switchesValue.text = runtimeSwitchesLabel() } }
        }
        diag.addView(envVarsField)
        switchesValue.text = runtimeSwitchesLabel()
        diag.addView(ui.body(str(R.string.one_name_value_a_line_set), Ui.DIM, 11f))
        // An empty field is every switch at its default: what is on by itself has a line only when it was turned off.
        diag.addView(ui.ghost(str(R.string.reset), Ui.DANGER) {
            envVarsField.setText("")
            switchesValue.text = runtimeSwitchesLabel()
            savePrefs()
        }, ui.full(View(this), 8))
        diag.addView(ui.body(str(R.string.empties_the_field_and_puts_every), Ui.DIM, 11f))
        debugBody.addView(diag, ui.panelLp())

        val tu = ui.panel(Ui.ACCENT)
        tu.addView(ui.header("04", "Turnip / ir3", "MESA"))
        tu.addView(ui.body(str(R.string.environment_variables_of_the_mesa_turnip), Ui.MUTED, 11.5f))
        tuDebugValue = TextView(this).apply {
            setTextColor(Ui.ACCENT2)
            textSize = 13f
            typeface = Ui.MEDIUM
        }
        val tuField = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48)
            background = RoundDrawable(Ui.BG_DEEP, Ui.LINE, dp(1).toFloat(), dp(12).toFloat())
            setPadding(dp(12), dp(10), dp(12), dp(10))
            addView(tuDebugValue, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(TextView(this@MainActivity).apply {
                text = "▾"
                setTextColor(Ui.MUTED)
                textSize = 15f
                setPadding(dp(10), 0, 0, 0)
            })
            ui.tappable(this, 12f)
            ui.once(this) { chooseTuDebugDialog() }
        }
        tu.addView(tuField, ui.full(View(this), 10))
        tu.addView(ui.body(str(R.string.tap_the_field_to_choose_the), Ui.DIM, 11f))
        tu.addView(ui.label(str(R.string.extra_tu_debug_flags_comma_separated), top = 14))
        tuDebugExtra = ui.input(prefs().getString(LogStorage.KEY_TU_DEBUG_EXTRA, "") ?: "")
        tuDebugExtra.hint = str(R.string.e_g_flag1_flag2)
        tuDebugExtra.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { refreshTuDebug() }
        })
        tu.addView(tuDebugExtra)
        tu.addView(ui.ghost(str(R.string.reset), Ui.DANGER) {
            tuFlags.clear()
            tuDebugExtra.setText("")
            refreshTuDebug()
            savePrefs()
        }, ui.full(View(this), 8))
        tu.addView(ui.label(str(R.string.tu_autotune_algo_sysmem_gmem_per), Ui.ACCENT, 11f, top = 14))
        tuAutotuneBtn = ui.ghost(autotuneButtonLabel(), Ui.ACCENT) { chooseAutotuneDialog() }
        tu.addView(tuAutotuneBtn, ui.full(View(this), 0))
        tu.addView(ui.body(str(R.string.profiled_times_every_pass_on_the), Ui.DIM, 11f))
        tu.addView(ui.label(str(R.string.ir3_shader_debug_the_ir3_shader), Ui.ACCENT, 11f, top = 14))
        ir3DebugBtn = ui.ghost(ir3DebugButtonLabel(), Ui.ACCENT) { chooseIr3DebugDialog() }
        tu.addView(ir3DebugBtn, ui.full(View(this), 0))
        tu.addView(ui.body(str(R.string.with_a_value_set_a_separate), Ui.DIM, 11f))
        refreshTuDebug()
        debugBody.addView(tu, ui.panelLp())

        // GPU diagnostics and experiments (2026-12-08 clean-up: the old-code-path A/B switches, the thread policy
        // experiments, robustImageAccess off, the object life cycle test and the texture garbage hunt switches were
        // retired; marker files next to the game folder became the switches below).
        val gpu = ui.panel(Ui.ACCENT2)
        gpu.addView(ui.header("05", str(R.string.gpu_diagnostics), "GPU"))
        gpu.addView(ui.body(str(R.string.for_hunting_picture_errors_and_gpu), Ui.MUTED, 11.5f))
        fun flagToggle(panel: LinearLayout, bit: Int, title: String, text: String) {
            panel.addView(ui.toggle(title, text, abFlags and bit != 0) { on ->
                abFlags = if (on) abFlags or bit else abFlags and bit.inv()
                savePrefs(); refreshStatus()
            }.first)
        }
        flagToggle(gpu, MachlatorJni.EXP_SYNC_FULL_BLIT, str(R.string.full_barrier_after_every_copy),
            str(R.string.a_full_gpu_barrier_at_every))
        flagToggle(gpu, MachlatorJni.EXP_BARRIERS_ALL, str(R.string.full_barriers_everywhere),
            str(R.string.a_full_gpu_barrier_at_every_2))
        flagToggle(gpu, MachlatorJni.EXP_ZERO_NEW_TEXTURES, str(R.string.zero_new_textures),
            str(R.string.every_new_color_texture_is_cleared))
        flagToggle(gpu, MachlatorJni.EXP_PARALLEL_INLINE, str(R.string.parallel_passes_without_secondary_buffers),
            str(R.string.passes_a_game_records_on_several))
        flagToggle(gpu, MachlatorJni.EXP_DRAW_BOUNDS, str(R.string.draw_bounds_check),
            str(R.string.before_every_draw_the_cpu_checks))
        flagToggle(gpu, MachlatorJni.EXP_ROBUST_BUFFER, str(R.string.robustbufferaccess),
            str(R.string.out_of_range_vertex_and_buffer))
        flagToggle(gpu, MachlatorJni.EXP_NO_UBO_CBUFFERS, str(R.string.constant_buffers_without_ubos),
            str(R.string.system_adreno_driver_only_shaders_read))
        debugBody.addView(gpu, ui.panelLp())

        val ab = ui.panel(Ui.ACCENT)
        ab.addView(ui.header("06", str(R.string.experiments), "EXP"))
        flagToggle(ab, MachlatorJni.EXP_RELAXED_MATH, str(R.string.t_16_bit_maths_in_shaders),
            str(R.string.pixel_shaders_count_colours_in_16))
        flagToggle(ab, MachlatorJni.EXP_CPU_PROFILE, str(R.string.cpu_function_profiler),
            str(R.string.writes_to_the_log_every_10))
        flagToggle(ab, MachlatorJni.EXP_APPLE_DRAW_ORDER, str(R.string.old_draw_order_in_unity_games),
            str(R.string.leave_off_for_normal_play_near))
        flagToggle(ab, MachlatorJni.EXP_HEAP_TEXTURES, str(R.string.textures_in_the_game_s_heap),
            str(R.string.saves_memory_in_games_that_keep))
        flagToggle(ab, MachlatorJni.EXP_GAME_MOLTENVK, str(R.string.vulkan_games_through_their_moltenvk),
            str(R.string.leave_off_for_normal_play_a))
        flagToggle(ab, MachlatorJni.EXP_RT_GPU_FAMILY, str(R.string.report_a_ray_tracing_gpu_apple),
            str(R.string.mtldevice_answers_yes_for_gpu_families))
        flagToggle(ab, MachlatorJni.EXP_FREE_DISPLAY_LINK, str(R.string.old_frame_timer_as_before_0),
            str(R.string.leave_off_for_normal_play_frame))
        flagToggle(ab, MachlatorJni.EXP_OLD_THREAD_PLACEMENT, str(R.string.old_thread_placement_as_before_0),
            str(R.string.leave_off_for_normal_play_the))
        flagToggle(ab, MachlatorJni.EXP_OLD_WAKES, str(R.string.old_wake_up_of_worker_threads),
            str(R.string.leave_off_for_normal_play_worker))
        flagToggle(ab, MachlatorJni.EXP_UNCACHED_BUFFERS, str(R.string.game_buffers_in_uncached_memory_test),
            str(R.string.a_test_for_games_whose_frame))
        flagToggle(ab, MachlatorJni.EXP_RAM_8GB, str(R.string.simulate_an_8_gb_phone),
            str(R.string.at_start_the_game_process_takes))
        ab.addView(ui.label(str(R.string.cpu_count_told_to_the_game), top = 10))
        // "System" = the cores the game may use (all, or the "CPU cores" choice); then this phone's own count and the
        // two below it (the field holds up to 15).
        val cpuTop = LiveSettings.CPU_COUNT.coerceAtMost(15)
        val cpuValues = listOf(0) + (0..2).map { cpuTop - it }.filter { it >= 1 }
        val cpuNow = (abFlags and MachlatorJni.EXP_CPU_COUNT_MASK) ushr MachlatorJni.EXP_CPU_COUNT_SHIFT
        val (cpuSeg, _) = ui.segmented(listOf(str(R.string.system)) + cpuValues.drop(1).map { it.toString() },
            cpuValues.indexOf(cpuNow).coerceAtLeast(0), Ui.ACCENT2) { i ->
            abFlags = (abFlags and MachlatorJni.EXP_CPU_COUNT_MASK.inv()) or
                (cpuValues[i] shl MachlatorJni.EXP_CPU_COUNT_SHIFT)
            savePrefs(); refreshStatus()
        }
        ab.addView(cpuSeg, ui.full(cpuSeg, 6))
        debugBody.addView(ab, ui.panelLp())
        return col
    }

    private fun refreshTuDebug() {
        if (!::tuDebugExtra.isInitialized) return
        val v = tuDebugString()
        tuDebugValue.text = if (v.isEmpty()) str(R.string.tu_debug_not_set) else "TU_DEBUG=$v"
    }

    /** What the debug tab adds to the next launch ("" = nothing: the switch is off or nothing is set). */
    private fun debugSummary(driver: DriverStore.Driver?): String {
        if (!debugMode) return ""
        val parts = ArrayList<String>()
        if (alarmSec != 0) parts += str(R.string.limit_s, alarmSec)
        val tu = tuDebugString()
        if (tu.isNotEmpty()) parts += "TU_DEBUG=$tu"
        if (driver != null && driver.isMesa && tuAutotune.isNotEmpty()) parts += "autotune=$tuAutotune"
        if (driver != null && driver.isMesa && ir3Debug.isNotEmpty()) parts += "ir3=$ir3Debug"
        if (perfDiag) parts += str(R.string.diagnostics)
        if (debugLog) parts += str(R.string.debug_log)
        if (shaderDebug) parts += str(R.string.shader_debugging_2)
        if (gpuBreadcrumbs) parts += "GPU breadcrumbs"
        if (live.waitForShaders) parts += str(R.string.waits_for_shaders)
        if (splitDraws == MachlatorJni.SPLIT_DRAWS_ON) parts += str(R.string.draw_split_on)
        if (splitDraws == MachlatorJni.SPLIT_DRAWS_OFF) parts += str(R.string.draw_split_off)
        if (abFlags != 0) parts += "A/B 0x" + Integer.toHexString(abFlags)
        return parts.joinToString(" · ")
    }

    // ---------------------------------------------------------------- page: logs

    private fun buildLogsPage(): View {
        val col = pageColumn()
        val panel = ui.panel(Ui.ACCENT2)
        panel.addView(ui.header("01", str(R.string.run_log), "LOG"))
        logMetaText = TextView(this).apply {
            setTextColor(Ui.MUTED)
            textSize = 12f
            typeface = Ui.REGULAR
            setPadding(0, 0, 0, dp(6))
        }
        panel.addView(logMetaText)
        panel.addView(ui.row(
            ui.ghost(str(R.string.share), Ui.ACCENT) { shareCurrentLog() },
            ui.ghost(str(R.string.to_downloads)) { exportCurrentLog() },
        ))
        panel.addView(ui.row(
            ui.ghost(str(R.string.all_logs)) { chooseLogDialog() },
            ui.ghost(str(R.string.copy_3)) { copyTailToClipboard() },
            ui.ghost(str(R.string.refresh)) { loadLatestOrSelectedLog(forceLatest = true) },
            gap = 6,
        ))
        // This game's logs and shader dumps (LogCleanup); every game's: the launcher's settings.
        panel.addView(ui.ghost(str(R.string.delete_this_game_s_logs), Ui.MUTED) {
            val running = runCatching {
                (getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager).runningAppProcesses.orEmpty()
                    .any { it.processName.endsWith(":game") }
            }.getOrDefault(false)
            LogCleanup.confirmAndDelete(this, game, running) {
                selectedLogFile = null
                loadLatestOrSelectedLog(forceLatest = true)
            }
        }, ui.full(View(this), 6))
        logPreviewText = TextView(this).apply {
            setTextColor(Ui.MUTED)
            textSize = 9.5f
            typeface = Ui.MONO
            background = RoundDrawable(Ui.BG_DEEP, Ui.LINE, dp(1).toFloat(), dp(16).toFloat())
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setTextIsSelectable(true)
        }
        panel.addView(logPreviewText, ui.full(View(this), 10))
        col.addView(panel, ui.panelLp())
        return col
    }

    // ---------------------------------------------------------------- status

    private fun refreshStatus() {
        // Not while a page is being made (its controls report as they are set up), nor before the start page exists.
        if (buildingPage || !::playStatusBox.isInitialized || !::startButton.isInitialized || !::startBlockBox.isInitialized) return
        val hasAllFiles = Environment.isExternalStorageManager()
        // The settings page, once it exists.
        if (::permStatusText.isInitialized && ::permButton.isInitialized) {
            permStatusText.text = if (hasAllFiles) str(R.string.all_files_access_granted) else
                str(R.string.all_files_access_is_not_granted)
            permStatusText.setTextColor(if (hasAllFiles) Ui.OK else Ui.DANGER)
            permButton.visibility = if (hasAllFiles) View.GONE else View.VISIBLE
        }

        val rootPath = gameRootPath()
        // Above the start button: why the game cannot start; the button stays tappable and says the same.
        val blocker = startBlocker(rootPath)
        startBlockBox.removeAllViews()
        startBlockBox.visibility = if (blocker != null) View.VISIBLE else View.GONE
        startButton.alpha = if (blocker != null) 0.4f else 1f
        if (blocker != null) {
            startBlockBox.addView(ui.body(str(R.string.cannot_start) + blocker.title, Ui.DANGER, 14f).apply {
                typeface = Ui.BOLD
                setPadding(0, 0, 0, 0)
            })
            startBlockBox.addView(ui.body(blocker.detail, Ui.TEXT, 13f))
            if (blocker.hint.isNotEmpty()) startBlockBox.addView(ui.body(blocker.hint, Ui.MUTED, 12.5f))
            startBlockBox.setOnClickListener { blocker.action() }
        }

        // The start panel: what the next launch will use.
        val driver = DriverStore.find(this, driverId)
        playStatusBox.removeAllViews()
        playStatusBox.addView(
            if (game.profileId.isNotEmpty() || GameProfiles.hasMemoryProfile(game.bundleId)) ui.stat(str(R.string.game_profile), str(R.string.yes_2), Ui.OK)
            else if (GameLibrary.isConfirmed(game)) ui.stat(str(R.string.game_profile), str(R.string.not_needed_supported), Ui.OK)
            else ui.stat(str(R.string.game_profile), str(R.string.none_experimental), Ui.WARN))
        playStatusBox.addView(ui.stat(str(R.string.render), resolutionLabel(), Ui.TEXT))
        playStatusBox.addView(ui.stat(str(R.string.driver), driver?.name ?: str(R.string.system_2), if (driver != null) Ui.ACCENT2 else Ui.TEXT))
        if (live.frameGen != 0) {
            if (LiveSettings.effectiveFgEngine(live.fgEngine, mfxRan) == LiveSettings.FG_ENGINE_FSR) {
                // Built in; one generated frame per game frame whatever the multiplier.
                playStatusBox.addView(ui.stat(str(R.string.frame_generation), "FSR 3.1 x2", Ui.ACCENT2))
            } else {
                // LSFG needs the player's Lossless.dll.
                val ok = lsfgDll().exists()
                playStatusBox.addView(ui.stat(str(R.string.frame_generation),
                    if (ok) "LSFG x${live.frameGen}" else str(R.string.no_lossless_dll),
                    if (ok) Ui.ACCENT2 else Ui.WARN))
            }
        }
        if (live.fpsLimit != 0) playStatusBox.addView(ui.stat(str(R.string.fps_limit), "${live.fpsLimit}", Ui.ACCENT2))
        if (gameRamMb != 0) playStatusBox.addView(ui.stat(str(R.string.memory_for_the_game), str(R.string.gb_2, gameRamMb / 1024), Ui.WARN))
        if (live.cpuMask != 0L) playStatusBox.addView(ui.stat(str(R.string.cpu_cores), live.cpuSummary(), Ui.WARN))
        if (live.gpuTurbo != LiveSettings.TURBO_OFF) {
            playStatusBox.addView(ui.stat("GPU Turbo", LiveSettings.turboLabel(live.gpuTurbo), Ui.WARN))
        }
        val dbg = debugSummary(driver)
        if (dbg.isNotEmpty()) {
            playStatusBox.addView(ui.body(str(R.string.debug_2, dbg), Ui.WARN, 10.5f).apply { typeface = Ui.REGULAR })
        }
    }

    // ---------------------------------------------------------------- game file check

    /**
     * Why a start is impossible: [title] after "Cannot start:", [detail], [hint] = what a tap on the notice does
     * ("" when a tap can do nothing about it). [onStart]: the Start button does the same (it opens what fixes the
     * problem); otherwise Start only says why.
     */
    private class Blocker(val title: String, val detail: String, val hint: String, val onStart: Boolean = true,
                          val action: () -> Unit)

    private fun requestAllFilesAccess() {
        startActivityForResult(
            Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")),
            REQ_MANAGE_STORAGE,
        )
    }

    /** The first reason a normal start cannot work, or null. */
    private fun startBlocker(rootPath: String): Blocker? {
        val root = File(rootPath)
        val exe = gameExe()
        val appName = File(game.appDir).name
        // Up to 0.2.90 every notice sent the player to the System tab, which shows nothing about a missing game.
        val toLibrary = str(R.string.tap_back_to_the_library)
        return when {
            game.problem.isNotEmpty() -> Blocker(str(R.string.this_game_cannot_run),
                game.shownProblem(), "", onStart = false) {}
            !Environment.isExternalStorageManager() -> Blocker(str(R.string.no_file_access),
                str(R.string.all_files_access_is_needed_to),
                str(R.string.tap_grant_access)) { requestAllFilesAccess() }
            // A game on a USB drive or a memory card that is not plugged in: nothing to add again, the drive is to be
            // connected (up to 0.3.49 the notice said the folder did not exist and sent the player to the library).
            !root.isDirectory && !game.isNet && StoragePaths.missingVolume(rootPath) != null ->
                Blocker(str(R.string.the_drive_is_not_connected),
                    str(R.string.the_game_is_on_a_usb, rootPath),
                    str(R.string.tap_check_again), onStart = true) { refreshStatus() }
            !root.isDirectory -> Blocker(str(R.string.game_folder_not_found),
                str(R.string.does_not_exist_if_the_game, rootPath),
                toLibrary, onStart = false) { backToLibrary() }
            !exe.isFile -> Blocker(str(R.string.no_game_in_this_folder),
                str(R.string.is_missing_if_was_moved_add, exe.absolutePath, appName),
                toLibrary, onStart = false) { backToLibrary() }
            !exe.canRead() -> Blocker(str(R.string.the_game_cannot_be_read),
                str(R.string.no_read_permission, exe.absolutePath),
                "", onStart = false) {}
            else -> null
        }
    }

    // ---------------------------------------------------------------- launch

    private fun targetLabel(t: MacBundles.LaunchTarget): String =
        t.name + (if (t.main) str(R.string.main) else "") + (if (t.helper) str(R.string.tool) else "")

    /** What this start opens when the bundle has more than one thing to start; null = the bundle's main executable. */
    private var launchOverride: String? = null

    /** What the bundle has to start, found off the UI thread when the start page was built; null until then. */
    private var launchTargets: List<MacBundles.LaunchTarget>? = null

    /**
     * True when the start may go on. False when the player is being asked what to open: the bundle has several
     * things to start and no choice is kept for it; the start is made again from the answer.
     */
    private fun launchTargetChosen(again: () -> Unit): Boolean {
        if (launchOverride != null) return true
        // What the page found when it opened; a start that comes before that answer (the library's "Play") looks
        // itself, with the executable the library already knows (no second read of the whole bundle).
        val targets = launchTargets ?: runCatching { MacBundles.launchTargets(File(game.appDir), gameExe()) }.getOrDefault(emptyList())
        if (targets.size < 2) return true
        val saved = prefs().getString(KEY_LAUNCH_TARGET, null)
        if (saved != null && targets.any { it.file.absolutePath == saved }) { launchOverride = saved; return true }
        var picked = 0
        val remember = android.widget.CheckBox(this).apply {
            text = str(R.string.remember_the_choice_it_can_be)
            setTextColor(Ui.MUTED)
        }
        AlertDialog.Builder(this)
            .setTitle(str(R.string.what_to_open))
            .setSingleChoiceItems(targets.map { targetLabel(it) }.toTypedArray(), 0) { _, which -> picked = which }
            .setView(LinearLayout(this).apply { setPadding(dp(20), 0, dp(20), 0); addView(remember) })
            .setNegativeButton(str(R.string.cancel), null)
            .setPositiveButton(str(R.string.start_2)) { _, _ ->
                val path = targets[picked].file.absolutePath
                if (remember.isChecked) prefs().edit().putString(KEY_LAUNCH_TARGET, path).apply()
                launchOverride = path
                again()
            }
            .show()
        return false
    }

    /**
     * A start is on its way to the game screen. Until the player is back on this screen further presses of "Start"
     * do nothing: up to 0.2.92 each press opened a game screen of its own (the page stays under the finger for a
     * moment while the game's process comes up), and the game then started once per press, one after another.
     */
    private var startingGame = false

    private fun launchGame(psoWarmupOnly: Boolean = false) {
        if (startingGame) return
        // One game at a time. A game that is still closing (the player has just quit it) is waited for under a window
        // of its own, and the start then goes on by itself (GameClosing); one that runs gets a word to the player.
        if (GameClosing.holdsUp(this, ui) { if (!isFinishing && !isDestroyed) launchGame(psoWarmupOnly) }) return
        savePrefs()
        // A game from a PC: Wi-Fi and the PC answering first (NetHosts); the game process connects again by itself.
        if (game.isNet && !NetHosts.recentlyReady(game.id)) {
            NetHosts.prepareStart(this, game) {
                NetHosts.markReady(game.id)
                launchGame(psoWarmupOnly)
            }
            return
        }
        if (!launchTargetChosen { launchGame(psoWarmupOnly) }) return
        val gameRoot = gameRootPath()
        val exe = launchOverride?.let { File(it) } ?: gameExe()
        if (!psoWarmupOnly) {
            // What the library found out about the bundle and its folder (no list of game files: every version a store
            // gives is started; user, 2026-12-11).
            val blocker = startBlocker(gameRoot)
            if (blocker != null) {
                Toast.makeText(this, str(R.string.cannot_start) + blocker.title, Toast.LENGTH_LONG).show()
                if (blocker.onStart) blocker.action()
                return
            }
        }
        if (!Environment.isExternalStorageManager()) {
            Toast.makeText(this, str(R.string.grant_all_files_access_first), Toast.LENGTH_LONG).show()
            requestAllFilesAccess()
            return
        }
        if (!exe.exists() || !exe.canRead()) {
            Toast.makeText(this, str(R.string.game_file_unavailable, exe.absolutePath), Toast.LENGTH_LONG).show()
            return
        }
        val driver = DriverStore.find(this, driverId)
        val mesa = driver != null && driver.isMesa
        // The debug tab's switch: off = none of its values reach the game.
        val dbg = debugMode

        val dir = (relaunchLogDir?.let { File(it) } ?: logsDir()).apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val logFile = File(dir, "machlator_${stamp}.log")
        val dataDir = (relaunchDataDir?.let { File(it) } ?: dataDir()).apply { mkdirs() }

        prefs().edit().putString(LogStorage.KEY_LAST_LOG, logFile.absolutePath).apply()
        selectedLogFile = logFile

        // "Steam" mode: the game's own start screen signs the Steam host in first (user, 2026-12-10: there, before the
        // pipelines are compiled, not on this page), then the game starts with Valve's client or, if the player chooses,
        // offline. Only a Steam install shows the switch, so only one starts with Steam (a stored "on" of another game is kept).
        val steamApp = if (steamMode && !psoWarmupOnly && canUseSteamMode()) steamAppId() else 0
        // Steam Cloud saves downloaded before every start with Steam (owner, 2026-12-18: on by default on Android; the
        // debug switch MACHLATOR_CLOUD_SAVES=off turns it off): the runtime needs the game's save rules, which the
        // launcher's own Steam session reads meanwhile.
        val cloudSaves = steamApp > 0 && !(dbg && "MACHLATOR_CLOUD_SAVES=off" in LogStorage.parseEnvVars(envVarsText()))
        if (cloudSaves) SteamStore.writeCloudRules(this, steamApp, dataDir)
        startGameNow(psoWarmupOnly, gameRoot, exe, driver, mesa, dbg, logFile, dataDir, steamApp, cloudSaves)
    }

    /** The game came from the Mac App Store (has Contents/_MASReceipt or exited with 173): it checks a receipt at start. */
    private fun isAppStoreGame(): Boolean = ::game.isInitialized && (game.store == "App Store" || appStoreCheck)

    /** Twelve hex digits ("aa:bb:cc:dd:ee:ff", '-' or no separators): what the runtime takes as the Mac's address. */
    private fun isMacAddress(text: String): Boolean {
        val digits = text.filter { it !in ":-. " }
        return digits.length == 12 && digits.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }
    }

    private fun refreshAppStoreBox() {
        val box = appStoreBox ?: return
        box.removeAllViews()
        if (!isAppStoreGame()) {
            box.visibility = View.GONE
            return
        }
        box.visibility = View.VISIBLE
        box.addView(appStorePanel())
    }

    private fun macAddressHelpText(): String = str(R.string.on_the_mac_the_game_was)

    /**
     * Settings panel of a Mac App Store game: whether its receipt is there, and the network address (en0) of the Mac it
     * was downloaded on. The game matches the two at start. Without the address the check fails and the game calls
     * exit(173), which the runtime answers by returning (darwin_crt.cpp): some games go on from there, others stop for
     * good before their first picture (Resident Evil 2, 2026-12-19), so a start without it is allowed but said to be unsure.
     */
    private fun appStorePanel(): View {
        val panel = ui.panel(Ui.ACCENT)
        panel.addView(ui.header("", "App Store", str(R.string.receipt)))
        // A game run from a PC: its folder is not readable from here, so there is nothing to say about the receipt.
        if (!game.isNet) panel.addView(if (File(game.appDir, "Contents/_MASReceipt/receipt").isFile) {
            ui.body(str(R.string.app_store_receipt_found), Ui.OK, 12f)
        } else {
            ui.body(str(R.string.no_app_store_receipt_contents_masreceipt), Ui.WARN, 12f)
        })
        panel.addView(ui.label(str(R.string.mac_s_network_address), top = 14))
        val status = ui.body("", Ui.DIM, 11f)
        fun showStatus() {
            val t = macAddress.trim()
            status.text = when {
                t.isEmpty() -> str(R.string.not_set_the_receipt_check_will)
                isMacAddress(t) -> str(R.string.will_be_given_to_the_game)
                else -> str(R.string.not_an_address_six_pairs_of)
            }
            status.setTextColor(if (isMacAddress(t)) Ui.DIM else Ui.WARN)
        }
        val field = ui.input(macAddress).apply { hint = "a4:83:e7:12:34:56" }
        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                macAddress = s?.toString()?.trim() ?: ""
                showStatus()
                savePrefs()
            }
        })
        panel.addView(field)
        showStatus()
        panel.addView(status)
        panel.addView(ui.body(macAddressHelpText(), Ui.DIM, 11f))
        val copy = ui.ghost(str(R.string.copy_the_terminal_command)) {
            (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager)
                .setPrimaryClip(ClipData.newPlainText("macOS command", "networksetup -getmacaddress en0"))
            Toast.makeText(this, str(R.string.command_copied), Toast.LENGTH_SHORT).show()
        }
        panel.addView(copy, ui.full(copy, 6))
        return panel
    }

    /** The game's Steam app id when it came from the Steam store or ships steam_appid.txt; 0 otherwise. */
    private fun steamAppId(): Int {
        if (!::game.isInitialized) return 0
        if (game.installedBy == "steam") game.storeAppId.toIntOrNull()?.let { if (it > 0) return it }
        val app = File(game.appDir)
        val candidates = buildList {
            add(File(app, "Contents/MacOS/steam_appid.txt"))
            add(File(app, "Contents/Game/steam_appid.txt"))
            gameExe().parentFile?.let { add(File(it, "steam_appid.txt")) }
            app.parentFile?.let { add(File(it, "steam_appid.txt")) }
        }
        for (f in candidates) {
            val id = runCatching { if (f.isFile) f.readText().trim().toInt() else 0 }.getOrDefault(0)
            if (id > 0) return id
        }
        return 0
    }

    private fun startGameNow(psoWarmupOnly: Boolean, gameRoot: String, exe: File, driver: DriverStore.Driver?, mesa: Boolean,
                             dbg: Boolean, logFile: File, dataDir: File, steamApp: Int, cloudSaves: Boolean = false) {
        // EXPERIMENTAL (branch experimental/steam): downloads from the stores make way for the game.
        StoreJob.pauseForGame(this)
        val intent = Intent(this, GameActivity::class.java).apply {
            // > 0: the game screen signs the Steam host in for this app before the runtime starts.
            putExtra(GameActivity.EXTRA_STEAM_APP_ID, steamApp)
            putExtra(GameActivity.EXTRA_STEAM_CLOUD_SAVES, cloudSaves)
            putExtra(GameActivity.EXTRA_GAME_ROOT, gameRoot)
            putExtra(GameActivity.EXTRA_GAME_ID, game.id)
            putExtra(GameActivity.EXTRA_PROFILE_ID, game.profileId)
            putExtra(GameActivity.EXTRA_APP_BUNDLE, game.appDir)
            putExtra(GameActivity.EXTRA_EXE_PATH, exe.absolutePath)
            putExtra(GameActivity.EXTRA_DATA_DIR, dataDir.absolutePath)
            putExtra(GameActivity.EXTRA_LOG_PATH, logFile.absolutePath)
            putExtra(GameActivity.EXTRA_ALARM_SEC, if (dbg) alarmSec else 0)
            putExtra(GameActivity.EXTRA_DEBUG_MODE, dbg)
            putExtra(GameActivity.EXTRA_DEBUG_LOG, dbg && debugLog)
            putExtra(GameActivity.EXTRA_SHADER_DEBUG, dbg && shaderDebug)
            putExtra(GameActivity.EXTRA_PSO_WARMUP_ONLY, psoWarmupOnly)
            val (_, w, h) = GameActivity.resolutionForHeight(renderHeight)
            putExtra(GameActivity.EXTRA_RENDER_WIDTH, w)
            putExtra(GameActivity.EXTRA_RENDER_HEIGHT, h)
            putExtra(GameActivity.EXTRA_VK_DRIVER_DIR, driver?.dir?.absolutePath ?: "")
            putExtra(GameActivity.EXTRA_VK_DRIVER_LIB, driver?.libraryName ?: "")
            putExtra(GameActivity.EXTRA_TU_DEBUG, if (dbg) tuDebugString() else "")
            putExtra(GameActivity.EXTRA_TU_AUTOTUNE, if (dbg && mesa) tuAutotune else "")
            putExtra(GameActivity.EXTRA_IR3_DEBUG, if (dbg && mesa) ir3Debug else "")
            val options = LaunchScript.launchOptions(launchOptionsText())
            putExtra(GameActivity.EXTRA_PLAYER_ARGS, options.args.toTypedArray())
            // The later one of two variables of the same name wins: the debug tab's.
            val java = (GameProfiles.javaOptionsByItself(game.bundleId, DEVICE_RAM_MB) + " " +
                javaOptionsText().lines().joinToString(" ") { it.trim() }).trim()
            val saving = listOfNotNull(textureMaxSide().takeIf { it > 0 }?.let { "${RuntimeVars.TEXTURE_MAX}=$it" },
                if (sparseHeaps()) "${RuntimeVars.SPARSE_HEAPS}=1" else null)
            val driverVars = if (GameProfiles.hangsWithLrz(game.bundleId)) listOf("${RuntimeVars.TURNIP_NOLRZ}=1") else emptyList()
            val env = saving + driverVars + options.env + (if (java.isEmpty()) emptyList() else listOf("_JAVA_OPTIONS=$java")) +
                (if (dbg) LogStorage.parseEnvVars(envVarsText()) else emptyList())
            putExtra(GameActivity.EXTRA_ENV_VARS, env.toTypedArray())
            putExtra(GameActivity.EXTRA_GPU_TURBO, live.gpuTurbo)
            putExtra(GameActivity.EXTRA_PERF_DIAG, dbg && perfDiag)
            putExtra(GameActivity.EXTRA_GPU_BREADCRUMBS, dbg && gpuBreadcrumbs)
            putExtra(GameActivity.EXTRA_SPLIT_DRAWS, if (dbg) splitDraws else MachlatorJni.SPLIT_DRAWS_AUTO)
            putExtra(GameActivity.EXTRA_AB_FLAGS, if (dbg) abFlags else 0)
            putExtra(GameActivity.EXTRA_LSFG_DLL, lsfgDll().takeIf { it.exists() }?.absolutePath ?: "")
            putExtra(GameActivity.EXTRA_GAME_RAM_MB, gameRamMb)
            putExtra(GameActivity.EXTRA_DISCORD_STUB, discordStub)
            putExtra(GameActivity.EXTRA_STEAM_DRM_FREE, steamDrmFree && steamApp == 0)
            putExtra(GameActivity.EXTRA_MAC_ADDRESS, if (isAppStoreGame()) macAddress else "")
            if (!psoWarmupOnly) relaunchArgs?.let { putExtra(GameActivity.EXTRA_GAME_ARGS, it) }
        }
        relaunchArgs = null  // the arguments, the shared HOME and the logs folder were for this one start
        relaunchDataDir = null
        relaunchLogDir = null
        launchOverride = null  // the next start asks again unless a choice is kept
        startingGame = true
        launchSplash.visibility = View.VISIBLE
        startActivity(intent)
        // No animation between this screen and the game's: the game screen opens on the same picture this one shows
        // now (its own LoadingView). With the system's animation, which only a start from the library's "Play" switched
        // off, a start from this page showed the loading picture coming up a second time, over itself (user,
        // 2026-12-10).
        @Suppress("DEPRECATION")  // acts on the start just made, on every Android version
        overridePendingTransition(0, 0)
        if (autostart) {
            // Started from the library's "Play": this page was never shown and is not kept behind the game. It goes
            // once the game screen covers it (onStop): until then it is what is on screen, with the start's picture.
            finishWhenCovered = true
        }
    }

    private var finishWhenCovered = false

    override fun onStop() {
        super.onStop()
        if (finishWhenCovered && !isFinishing) finish()
        // The game screen covers this page: the start's picture has done its work. Left on, it would be the first
        // thing seen on the way back from the game, before onResume takes it away.
        else if (startingGame && ::launchSplash.isInitialized) launchSplash.visibility = View.GONE
    }

    /** Opened by the library's "Play" to start the game at once (EXTRA_AUTOSTART). */
    private var autostart = false

    // ---------------------------------------------------------------- shader cache

    /** Runtime shader cache: v<N>/ (SPIR-V + VkPipelineCache), pso_library/, hot_pipelines.txt. */
    private fun shaderCacheDir(): File = File(dataDir(), "shader_cache")

    private fun dirSize(f: File): Long = f.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    private fun clearCacheDialog() {
        val root = shaderCacheDir()
        Thread {
            // Thousands of SPIR-V files: sizes are summed off the UI thread.
            val pso = File(root, "pso_library")
            val total = if (root.exists()) dirSize(root) else 0L
            val psoSize = if (pso.exists()) dirSize(pso) else 0L
            val items = arrayOf(
                str(R.string.compiled_cache_the_pso_library_stays, sizeText(total - psoSize)),
                str(R.string.everything_including_the_pso_library_shaders, sizeText(total)),
            )
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                AlertDialog.Builder(this)
                    .setTitle(str(R.string.clear_the_shader_cache_the_game))
                    .setItems(items) { _, which -> clearShaderCache(keepPsoLibrary = which == 0) }
                    .setNegativeButton(str(R.string.cancel), null)
                    .show()
            }
        }.start()
    }

    private fun clearShaderCache(keepPsoLibrary: Boolean) {
        val root = shaderCacheDir()
        Thread {
            // The light option keeps the PSO library (recorded states) and hot_pipelines.txt (the next run's
            // ir3 dump list): both are inputs, not compiled output.
            val ok = if (!root.exists()) true
            else if (keepPsoLibrary) {
                root.listFiles()?.filter { it.name != "pso_library" && it.name != "hot_pipelines.txt" }
                    ?.all { it.deleteRecursively() } ?: true
            } else root.deleteRecursively()
            runOnUiThread {
                Toast.makeText(this, if (ok) str(R.string.shader_cache_cleared) else str(R.string.some_cache_files_could_not_be),
                    Toast.LENGTH_SHORT).show()
                refreshStatus()
            }
        }.start()
    }

    // ---------------------------------------------------------------- activity results

    /** A control layout on its way to a file the player is picking, and what takes the text of a file they picked. */
    private var layoutExportText: String? = null
    private var onLayoutFile: ((String) -> Unit)? = null

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) return
        if (::saves.isInitialized && saves.onResult(requestCode, uri)) return
        when (requestCode) {
            REQ_EXPORT_LAYOUT -> {
                val text = layoutExportText ?: return
                layoutExportText = null
                val ok = runCatching { contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) } != null }.getOrDefault(false)
                Toast.makeText(this, if (ok) str(R.string.layout_saved) else str(R.string.could_not_write_the_file),
                    Toast.LENGTH_SHORT).show()
            }
            REQ_IMPORT_LAYOUT -> {
                // A layout is a few kilobytes; a file far larger than that is not one.
                val text = runCatching {
                    contentResolver.openInputStream(uri)?.use { s ->
                        val out = java.io.ByteArrayOutputStream()
                        val buf = ByteArray(65536)
                        while (out.size() <= (2 shl 20)) {
                            val n = s.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                        }
                        String(out.toByteArray())
                    }
                }.getOrNull()
                if (text == null) Toast.makeText(this, str(R.string.could_not_read_the_file), Toast.LENGTH_SHORT).show()
                else onLayoutFile?.invoke(text)
            }
            REQ_EXPORT_LOG -> {
                val src = selectedLogFile
                if (src != null && src.exists()) {
                    // Off the UI thread (a debug log runs to hundreds of megabytes), and a copy that failed says so:
                    // up to 0.2.90 it ran here, an error closed the launcher and a refused file still read "saved".
                    val resolver = applicationContext.contentResolver
                    Thread {
                        val ok = runCatching {
                            resolver.openOutputStream(uri)?.use { out -> src.inputStream().use { it.copyTo(out) } } != null
                        }.getOrDefault(false)
                        runOnUiThread {
                            Toast.makeText(applicationContext, if (ok) str(R.string.log_saved, src.name)
                                else str(R.string.could_not_write_the_file), Toast.LENGTH_SHORT).show()
                        }
                    }.start()
                }
            }
        }
    }

    // ---------------------------------------------------------------- logs

    private fun logsDir(): File = LogStorage.getLogsDir(this)

    private fun allLogFiles(): List<File> =
        logsDir().listFiles { f -> f.isFile && f.name.endsWith(".log") }?.toList().orEmpty()
            .sortedByDescending { it.lastModified() }

    private fun loadLatestOrSelectedLog(forceLatest: Boolean) {
        if (!::logMetaText.isInitialized) return
        val logs = allLogFiles()
        if (forceLatest || selectedLogFile == null || !selectedLogFile!!.exists()) {
            val saved = prefs().getString(LogStorage.KEY_LAST_LOG, null)?.let { File(it) }?.takeIf { it.exists() }
            selectedLogFile = logs.firstOrNull() ?: saved
        }
        val f = selectedLogFile
        if (f == null || !f.exists()) {
            logMetaText.text = str(R.string.no_logs_yet, logsDir().absolutePath)
            logPreviewText.text = str(R.string.the_tail_of_the_log_appears)
            return
        }
        // The file is read off the UI thread (a log is megabytes on shared storage: reading it here froze the screen
        // for seconds every time a game's screen opened); only its tail is kept.
        logMetaText.text = "${f.name} · ${sizeText(f.length())}\n${f.parent}"
        val gen = ++logLoadGen
        Thread {
            val tailCount = 150
            val tail = java.util.ArrayDeque<String>()
            var count = 0
            val err = runCatching {
                f.bufferedReader().useLines { seq ->
                    for (line in seq) {
                        count++
                        tail.addLast(line)
                        if (tail.size > tailCount) tail.removeFirst()
                    }
                }
            }.exceptionOrNull()
            runOnUiThread {
                if (gen != logLoadGen || isFinishing || isDestroyed) return@runOnUiThread
                logMetaText.text = "${f.name} · ${sizeText(f.length())} · " +
                    plural(R.plurals.count_lines, count) + "\n${f.parent}"
                logPreviewText.text = when {
                    err != null -> str(R.string.read_error, err.message)
                    count > tailCount -> str(R.string.last_of_lines, tailCount, count) +
                        tail.joinToString("\n")
                    else -> tail.joinToString("\n")
                }
            }
        }.start()
    }

    private var logLoadGen = 0

    private fun shareCurrentLog() {
        val f = selectedLogFile
        if (f == null || !f.exists()) {
            Toast.makeText(this, str(R.string.no_active_log), Toast.LENGTH_SHORT).show()
            return
        }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, LogFileProvider.uriForLogFile(this@MainActivity, f))
            putExtra(Intent.EXTRA_SUBJECT, "Machlator log ${f.name}")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(send, str(R.string.send_log, f.name)))
    }

    private fun exportCurrentLog() {
        val f = selectedLogFile
        if (f == null || !f.exists()) {
            Toast.makeText(this, str(R.string.no_active_log), Toast.LENGTH_SHORT).show()
            return
        }
        startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "text/plain"
            putExtra(Intent.EXTRA_TITLE, f.name)
        }, REQ_EXPORT_LOG)
    }

    private fun chooseLogDialog() {
        val logs = allLogFiles()
        if (logs.isEmpty()) {
            Toast.makeText(this, str(R.string.no_logs), Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle(str(R.string.choose_a_log_file))
            .setItems(logs.map { "${it.name} (${sizeText(it.length())})" }.toTypedArray()) { _, which ->
                selectedLogFile = logs[which]
                loadLatestOrSelectedLog(forceLatest = false)
            }
            .show()
    }

    private fun copyTailToClipboard() {
        val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("Machlator Log", logPreviewText.text))
        Toast.makeText(this, str(R.string.log_tail_copied), Toast.LENGTH_SHORT).show()
    }

    private fun appVersion(): String =
        runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: "?"
}

/**
 * A game that quits and starts another app of its own: The Long Dark's Episode 5 build starts its WINTERMUTE build
 * (tld_dlc/wintermute/tld.app) with the chosen episode in its arguments (2026-12-12). The runtime writes the request to
 * <log folder>/[FILE_NAME] (the program's path, then one argument per line; spawn_prepare in game_runner.cpp); as the
 * game process ends, [handOver] gives it to the game page of the launcher's process ([MainActivity]), which waits for
 * that process to be gone and starts the app named, with the same HOME (on a Mac both run as the same user).
 */
object Relaunch {
    const val FILE_NAME = "machlator_relaunch"
    const val EXTRA_EXE = "relaunch_exe"
    const val EXTRA_ARGS = "relaunch_args"
    const val EXTRA_FROM = "relaunch_from"
    const val EXTRA_DATA_DIR = "relaunch_data_dir"
    const val EXTRA_LOG_DIR = "relaunch_log_dir"

    /** The data folder (HOME's parent) of the game running in this process: the app it starts gets the same one. */
    @Volatile var runningDataDir: String = ""

    /** Any thread of the game process. False when there is no request (or it cannot be read). */
    fun handOver(ctx: Context, file: File): Boolean {
        val lines = runCatching { file.readLines() }.getOrNull() ?: return false
        file.delete()
        val exe = lines.firstOrNull()?.takeIf { it.isNotEmpty() } ?: return false
        val intent = Intent(ctx, MainActivity::class.java)
            .putExtra(EXTRA_EXE, exe)
            .putExtra(EXTRA_ARGS, lines.drop(1).toTypedArray())
            .putExtra(EXTRA_FROM, GameLibrary.current?.id ?: "")
            .putExtra(EXTRA_DATA_DIR, runningDataDir)
            .putExtra(EXTRA_LOG_DIR, file.absoluteFile.parent ?: "")  // the request lies in the asking game's logs folder
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val start = {
            try {
                ctx.startActivity(intent)
                android.util.Log.i("MLR_RUN", "relaunch: the launcher starts $exe (${lines.size - 1} arguments)")
                true
            } catch (e: RuntimeException) {
                android.util.Log.w("MLR_RUN", "relaunch: $exe was not started: $e")
                false
            }
        }
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) return start()
        // Started from the main thread, and waited for: the process ends right after this returns.
        val ok = java.util.concurrent.atomic.AtomicBoolean(false)
        val done = java.util.concurrent.CountDownLatch(1)
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            try { ok.set(start()) } finally { done.countDown() }
        }
        done.await(3, java.util.concurrent.TimeUnit.SECONDS)
        return ok.get()
    }
}