package com.tablostream.player

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.graphics.Typeface
import android.view.View
import android.view.WindowManager
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.widget.*
import android.graphics.Color
import android.view.Gravity
import android.widget.FrameLayout
import android.media.MediaCodecList
import android.media.MediaCodecInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.ui.PlayerView
import java.io.File
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private val guideRefreshGuard = GuideRefreshGuard()
    private val scheduleCache by lazy { GuideScheduleCache(this) }
    private val guideCache by lazy {
        val prefs = getSharedPreferences(GUIDE_PREFS, MODE_PRIVATE)
        GuideCacheStore(object : GuideCacheStorage {
            override fun read(): String? {
                val envelope = prefs.getString(KEY_GUIDE_ENVELOPE, null)
                if (envelope == null &&
                    (prefs.contains(KEY_CHANNELS) || prefs.contains(KEY_GUIDE_TIME) ||
                        prefs.contains(KEY_PROFILE_ID) || prefs.contains(KEY_SERVER_ID))) {
                    clear()
                }
                return envelope
            }

            override fun write(payload: String): Boolean =
                prefs.edit().putString(KEY_GUIDE_ENVELOPE, payload).commit()

            override fun clear(): Boolean =
                prefs.edit().remove(KEY_GUIDE_ENVELOPE)
                    .remove(KEY_CHANNELS).remove(KEY_GUIDE_TIME)
                    .remove(KEY_PROFILE_ID).remove(KEY_SERVER_ID).commit()
        })
    }
    private lateinit var api: TabloApi
    private lateinit var status: TextView
    private lateinit var email: EditText
    private lateinit var password: EditText
    private lateinit var login: Button
    private lateinit var guide: Button
    private lateinit var channels: LinearLayout

    private var player: ExoPlayer? = null
    private var playerView: PlayerView? = null
    private val media3Handler = Handler(Looper.getMainLooper())
    private var media3Monitor: Runnable? = null
    private var activeWatchToken: String = ""
    private var playingChannel: OtaChannel? = null
    private var nativeSurfaceView: SurfaceView? = null
    private var nativePlaybackThread: Thread? = null
    private val channelRows = mutableMapOf<String, TextView>()
    private val playbackPrefs by lazy {
        getSharedPreferences("playback_settings", MODE_PRIVATE)
    }
    private val resolutionPrefs by lazy {
        getSharedPreferences("channel_resolutions", MODE_PRIVATE)
    }
    private var guideView: EpgGuideView? = null
    private var guideChannels: List<OtaChannel> = emptyList()
    private var guideAirings: List<ProgramAiring> = emptyList()
    private var guideStatusText: TextView? = null
    private var currentScreen = Screen.GUIDE
    private var playerReturnScreen = Screen.GUIDE
    private var sidebarPanel: View? = null
    private var playbackClock: TextView? = null
    private var playbackClockTicker: Runnable? = null
    private var activeSessionId = ""
    private var activePlaybackSession = ""
    private var recordingItems: List<TabloRecording> = emptyList()
    private var settingsLastRefreshText: TextView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        DiagnosticLogger.initialize(applicationContext)
        activeSessionId = DiagnosticLogger.beginSession()
        DiagnosticLogger.installCrashHandler()
        api = TabloApi(this)
        guideChannels = loadCachedChannels()
        currentGuideIdentity()?.let { identity ->
            scheduleCache.read(identity)?.let { (savedAt, savedAirings) ->
                guideAirings = savedAirings
                DiagnosticLogger.log("GUIDE", "SCHEDULE_CACHE_LOADED", "programs=${savedAirings.size} ageMs=${System.currentTimeMillis() - savedAt}")
            }
        }
        buildUi()
        if (api.session != null) {
            val cachedAt = currentGuideIdentity()?.let { scheduleCache.read(it)?.first } ?: 0L
            if (cachedAt == 0L || System.currentTimeMillis() - cachedAt > GUIDE_REFRESH_INTERVAL_MS) {
                refreshGuideInBackground("startup")
            } else {
                DiagnosticLogger.log("GUIDE", "SCHEDULE_CACHE_CURRENT", "programs=${guideAirings.size}")
            }
        }
    }

    private fun buildUi() {
        currentScreen = Screen.GUIDE
        val view = guideView ?: EpgGuideView(this).also { created ->
            guideView = created
            created.onSelectedChannel = ::tuneChannel
        }
        view.submit(guideChannels, guideAirings)
        (view.parent as? android.view.ViewGroup)?.removeView(view)
        val root = FrameLayout(this)
        root.addView(view, FrameLayout.LayoutParams(-1, -1))
        val help = TextView(this).apply {
            text = "◀ MENU     CHANNEL ▲/▼ PAGE     ▶ NEXT HOURS     SELECT WATCH"
            textSize = 13f
            setTextColor(0xffd6e1e7.toInt())
            setPadding(18, 8, 18, 8)
            setBackgroundColor(0xcc101820.toInt())
            gravity = Gravity.END
        }
        root.addView(help, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        setContentView(root)
        guideStatusText = help
        view.requestFocus()
    }

    private enum class Screen { GUIDE, SIDEBAR, SETTINGS, RECORDINGS, PLAYER }

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.action == android.view.KeyEvent.ACTION_DOWN && currentScreen == Screen.GUIDE) {
            when (event.keyCode) {
                android.view.KeyEvent.KEYCODE_CHANNEL_UP -> {
                    guideView?.moveChannelPage(-1)
                    DiagnosticLogger.log("GUIDE", "CHANNEL_PAGE_MOVE", "direction=up")
                    return true
                }
                android.view.KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                    guideView?.moveChannelPage(1)
                    DiagnosticLogger.log("GUIDE", "CHANNEL_PAGE_MOVE", "direction=down")
                    return true
                }
                android.view.KeyEvent.KEYCODE_DPAD_LEFT -> {
                    openSidebar()
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun openSidebar() {
        if (currentScreen != Screen.GUIDE) return
        val root = guideView?.parent as? FrameLayout ?: return
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(22), dp(18), dp(16))
            setBackgroundColor(0xf018252f.toInt())
            elevation = dp(16).toFloat()
        }
        panel.addView(TextView(this).apply {
            text = "TabloStream Player"
            textSize = 25f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            setPadding(dp(8), dp(4), dp(8), dp(20))
        })
        val settingsOption = sidebarButton("Settings") { showSettingsScreen() }
        val recordingsOption = sidebarButton("Watch Recorded Video") { showRecordingsScreen() }
        panel.addView(settingsOption)
        panel.addView(recordingsOption)
        val params = FrameLayout.LayoutParams(dp(390), -1, Gravity.START)
        root.addView(panel, params)
        sidebarPanel = panel
        currentScreen = Screen.SIDEBAR
        settingsOption.requestFocus()
        DiagnosticLogger.log("UI", "SIDEBAR_OPENED")
    }

    private fun sidebarButton(label: String, action: () -> Unit): Button = Button(this).apply {
        text = label
        textSize = 21f
        isFocusable = true
        setOnClickListener { action() }
    }

    private fun closeSidebar() {
        if (currentScreen != Screen.SIDEBAR) return
        val panel = sidebarPanel
        (panel?.parent as? android.view.ViewGroup)?.removeView(panel)
        sidebarPanel = null
        currentScreen = Screen.GUIDE
        guideView?.requestFocus()
        DiagnosticLogger.log("UI", "SIDEBAR_CLOSED")
    }

    private fun showSettingsScreen() {
        currentScreen = Screen.SETTINGS
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(30), dp(20), dp(30), dp(18))
            setBackgroundColor(0xff101820.toInt())
        }
        root.addView(TextView(this).apply {
            text = "Settings"
            textSize = 30f
            setTextColor(Color.WHITE)
            setTypeface(null, Typeface.BOLD)
        })
        status = TextView(this).apply {
            textSize = 18f
            setTextColor(0xffc2d0d9.toInt())
            setPadding(0, dp(10), 0, dp(12))
            text = if (api.session == null) "Not signed in to Tablo." else "Tablo session saved."
        }
        root.addView(status)
        val session = api.session
        root.addView(TextView(this).apply {
            text = if (session == null) "Tablo connection: Sign-in required" else
                "Device: ${session.deviceName}\nServer: ${session.serverId}\nProfile: ${session.profileId}"
            textSize = 17f
            setTextColor(0xffe4ebef.toInt())
            setPadding(0, 0, 0, dp(12))
        })
        email = EditText(this).apply {
            hint = "Tablo email"
            setSingleLine(true)
            textSize = 18f
            inputType = 33
            visibility = if (session == null) View.VISIBLE else View.GONE
        }
        password = EditText(this).apply {
            hint = "Tablo password"
            setSingleLine(true)
            textSize = 18f
            inputType = 129
            visibility = if (session == null) View.VISIBLE else View.GONE
        }
        login = Button(this).apply {
            text = if (session == null) "Sign in to Tablo" else "Reconnect Tablo"
            setOnClickListener { if (api.session == null) signIn() else loadGuide() }
        }
        guide = Button(this).apply {
            text = if (guideChannels.isEmpty()) "Load channel guide" else "Refresh channel guide"
            setOnClickListener { loadGuide() }
        }
        root.addView(email)
        root.addView(password)
        root.addView(login)
        root.addView(guide)
        val now = System.currentTimeMillis()
        val savedAt = currentGuideIdentity()?.let { scheduleCache.read(it)?.first }
        settingsLastRefreshText = TextView(this).apply {
            text = if (savedAt == null) "Guide cache: no program schedule cached" else
                "Guide cache: ${guideChannels.size} channels, ${guideAirings.size} programs\nLast refreshed: ${java.text.DateFormat.getDateTimeInstance().format(Date(savedAt))}\nAge: ${(now - savedAt).coerceAtLeast(0L) / 60_000L} minutes"
            textSize = 16f
            setTextColor(0xffc2d0d9.toInt())
            setPadding(0, dp(12), 0, dp(8))
        }
        root.addView(settingsLastRefreshText)
        root.addView(sidebarButton("Check Tablo connection and device information") {
            checkTabloConnection()
        })
        root.addView(sidebarButton("Export Diagnostics") { exportDiagnostics() })
        root.addView(TextView(this).apply {
            text = "Persistent log: /data/user/0/com.tablostream.player.alpha.mediadev/files/diagnostics/diagnostics.log\nRotation: 2 MiB per file; current plus 3 backups\nADB: adb -s 192.168.0.137:5555 exec-out run-as com.tablostream.player.alpha.mediadev cat files/diagnostics/diagnostics.log"
            textSize = 13f
            setTextColor(0xffa9bac5.toInt())
            setPadding(0, dp(8), 0, dp(8))
        })
        root.addView(sidebarButton("Inspect Android video codecs") { showAndroidCodecInventory() })
        root.addView(sidebarButton("Playback settings") { showPlaybackSettings() })
        val back = sidebarButton("Back to Guide") { returnToGuide() }
        root.addView(back)
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(root)
        }
        setContentView(scroll)
        back.requestFocus()
        DiagnosticLogger.log("UI", "SETTINGS_OPENED")
    }

    private fun checkTabloConnection() {
        if (api.session == null) {
            status.text = "Sign in to Tablo to check the connection."
            return
        }
        status.text = "Checking Tablo on the local network…"
        worker.execute {
            try {
                api.validateConnection()
                val info = api.serverInfo()
                val guideStatus = api.guideStatus()
                runOnUiThread {
                    status.text = "Connected: ${info.optString("name", api.session?.deviceName)} · ${info.optString("version", "firmware version unavailable")}\nLocal guide seeded: ${guideStatus.optBoolean("guide_seeded", false)} · last update: ${guideStatus.optString("last_update", "unknown")}"
                }
            } catch (e: Exception) {
                runOnUiThread { status.text = "Tablo connection failed: ${e.message ?: e.javaClass.simpleName}" }
            }
        }
    }

    private fun showRecordingsScreen() {
        currentScreen = Screen.RECORDINGS
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(18), dp(24), dp(16))
            setBackgroundColor(0xff101820.toInt())
        }
        root.addView(TextView(this).apply {
            text = "Watch Recorded Video"
            textSize = 29f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
        })
        val message = TextView(this).apply {
            text = if (recordingItems.isEmpty()) "Loading recordings from the Tablo…" else "${recordingItems.size} recordings available"
            textSize = 17f
            setTextColor(0xffc2d0d9.toInt())
            setPadding(0, dp(8), 0, dp(10))
        }
        root.addView(message)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(-1, 0, 1f))
        val back = sidebarButton("Back to Guide") { returnToGuide() }
        root.addView(back)
        setContentView(root)
        back.requestFocus()
        fun renderRecordings(recordings: List<TabloRecording>, resultMessage: String) {
            message.text = resultMessage
            list.removeAllViews()
            recordings.forEach { recording ->
                val item = sidebarButton(recordingLabel(recording)) { playRecording(recording) }
                item.gravity = Gravity.START or Gravity.CENTER_VERTICAL
                item.textSize = 18f
                item.minHeight = dp(82)
                list.addView(item)
            }
            if (recordings.isNotEmpty()) list.getChildAt(0).requestFocus()
        }
        if (recordingItems.isNotEmpty()) renderRecordings(recordingItems, "${recordingItems.size} recordings available")
        if (recordingItems.isNotEmpty()) {
            DiagnosticLogger.log("RECORDINGS", "CACHED_LIST_RESTORED", "recordings=${recordingItems.size}")
            return
        }
        worker.execute {
            try {
                val recordings = api.fetchRecordings()
                runOnUiThread {
                    recordingItems = recordings
                    renderRecordings(recordings, if (recordings.isEmpty()) "The Tablo returned no completed recordings." else "${recordings.size} recordings available")
                }
            } catch (e: Exception) {
                runOnUiThread {
                    message.text = if (recordingItems.isNotEmpty()) "Refresh failed; showing previously loaded recordings." else "Could not load Tablo recordings: ${e.message ?: e.javaClass.simpleName}"
                }
            }
        }
        DiagnosticLogger.log("RECORDINGS", "LIBRARY_SCREEN_OPENED")
    }

    private fun recordingLabel(recording: TabloRecording): String {
        val date = if (recording.recordedAtMs > 0L) java.text.DateFormat.getDateTimeInstance().format(Date(recording.recordedAtMs)) else "Date unavailable"
        val duration = if (recording.durationMs > 0L) "${recording.durationMs / 60_000L} min" else "Duration unavailable"
        return buildString {
            append(recording.title)
            if (recording.subtitle.isNotBlank()) append("\n${recording.subtitle}")
            append("\n$date · $duration")
            if (recording.channelName.isNotBlank()) append(" · ${recording.channelName}")
            if (recording.description.isNotBlank()) append("\n${recording.description.take(180)}")
            if (!recording.ready) append(" · not ready")
        }
    }

    private fun playRecording(recording: TabloRecording) {
        if (!recording.ready) {
            Toast.makeText(this, "This recording is not ready to play.", Toast.LENGTH_LONG).show()
            return
        }
        playerReturnScreen = Screen.RECORDINGS
        worker.execute {
            try {
                val stream = api.startRecordingWatch(recording.path)
                activeWatchToken = stream.token
                runOnUiThread {
                    DiagnosticLogger.log("PLAYBACK", "RECORDING_SELECTED", "title=${recording.title}")
                    showPlayer(recordingAsChannel(recording), stream.playlistUrl)
                }
            } catch (e: Exception) {
                runOnUiThread { Toast.makeText(this, "Could not start recording: ${e.message ?: e.javaClass.simpleName}", Toast.LENGTH_LONG).show() }
                DiagnosticLogger.error("PLAYBACK", "RECORDING_START_FAILED", e)
            }
        }
    }

    private fun recordingAsChannel(recording: TabloRecording) = OtaChannel(
        identifier = recording.path.substringAfterLast('/'),
        major = 0,
        minor = 0,
        callSign = recording.title,
        network = "Recorded"
    )

    private fun returnToGuide() {
        sidebarPanel = null
        buildUi()
        DiagnosticLogger.log("UI", "RETURNED_TO_GUIDE")
    }

    private fun exportDiagnostics() {
        val intent = android.content.Intent(android.content.Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(android.content.Intent.CATEGORY_OPENABLE)
            type = "application/zip"
            putExtra(android.content.Intent.EXTRA_TITLE, "tablo-media3-diagnostics.zip")
        }
        startActivityForResult(intent, REQUEST_EXPORT_DIAGNOSTICS)
    }

    @Deprecated("Activity result API retained for API 24 compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_EXPORT_DIAGNOSTICS || resultCode != RESULT_OK || data?.data == null) return
        try {
            val logs = DiagnosticLogger.logFiles()
            contentResolver.openOutputStream(data.data!!)?.use { output ->
                java.util.zip.ZipOutputStream(output).use { zip ->
                    logs.forEach { file ->
                        if (!file.isFile) return@forEach
                        zip.putNextEntry(java.util.zip.ZipEntry(file.name))
                        file.inputStream().use { it.copyTo(zip) }
                        zip.closeEntry()
                    }
                }
            }
            status.text = "Diagnostic logs exported."
        } catch (e: Exception) {
            status.text = "Could not export diagnostics: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    private fun showAndroidCodecInventory() {
        val codecs = MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos
        val videoDecoders = codecs.filter { info ->
            !info.isEncoder && info.supportedTypes.any { it.startsWith("video/") }
        }
        val mpeg2Decoders = videoDecoders.filter { info ->
            info.supportedTypes.any { it.equals("video/mpeg2", ignoreCase = true) }
        }

        val report = StringBuilder()
        report.append("ANDROID MEDIA CODEC INVENTORY\n")
        report.append("Device: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}\n")
        report.append("Android API: ${android.os.Build.VERSION.SDK_INT}\n\n")
        report.append("MPEG-2 DECODERS: ${mpeg2Decoders.size}\n")

        if (mpeg2Decoders.isEmpty()) {
            report.append("No Android MediaCodec decoder advertises video/mpeg2.\n")
        } else {
            mpeg2Decoders.forEach { info ->
                report.append("\n${info.name}\n")
                if (android.os.Build.VERSION.SDK_INT >= 29) {
                    report.append("Hardware accelerated: ${info.isHardwareAccelerated}\n")
                    report.append("Software only: ${info.isSoftwareOnly}\n")
                    report.append("Vendor: ${info.isVendor}\n")
                }
                val mime = info.supportedTypes.first {
                    it.equals("video/mpeg2", ignoreCase = true)
                }
                val caps = info.getCapabilitiesForType(mime)
                report.append("Color formats: ${caps.colorFormats.joinToString { "0x%08X".format(it) }}\n")
                caps.videoCapabilities?.let { video ->
                    report.append("Width range: ${video.supportedWidths}\n")
                    report.append("Height range: ${video.supportedHeights}\n")
                    report.append("1080x1920 size supported: ${video.isSizeSupported(1920, 1080)}\n")
                }
                report.append("Profiles: ${caps.profileLevels.joinToString { "profile=${it.profile},level=${it.level}" }}\n")
            }
        }

        report.append("\nOTHER VIDEO DECODERS (${videoDecoders.size}):\n")
        videoDecoders.forEach { info ->
            val types = info.supportedTypes.filter { it.startsWith("video/") }
            val hardware = if (android.os.Build.VERSION.SDK_INT >= 29) {
                if (info.isHardwareAccelerated) "hardware"
                else if (info.isSoftwareOnly) "software"
                else "unspecified"
            } else {
                "classification unavailable"
            }
            report.append("${info.name} [$hardware]: ${types.joinToString()}\n")
        }

        // Automatically save the latest inventory so it can be retrieved over ADB.
        // App-specific external Documents storage requires no storage permission.
        val reportFile = File(
            getExternalFilesDir(android.os.Environment.DIRECTORY_DOCUMENTS) ?: filesDir,
            "android-codec-inventory.txt"
        )
        val saveMessage = try {
            reportFile.parentFile?.mkdirs()
            reportFile.writeText(report.toString())
            "Codec report saved: ${reportFile.absolutePath}"
        } catch (e: Exception) {
            "Could not save codec report: ${e.message ?: e.javaClass.simpleName}"
        }

        android.app.AlertDialog.Builder(this)
            .setTitle("Android codec inventory")
            .setMessage(report.toString())
            .setPositiveButton("Close", null)
            .setNeutralButton("Copy report") { _, _ ->
                val clipboard = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                clipboard.setPrimaryClip(
                    android.content.ClipData.newPlainText("Android codec inventory", report.toString())
                )
                Toast.makeText(this, "Codec report copied.", Toast.LENGTH_SHORT).show()
            }
            .show()
        Toast.makeText(this, saveMessage, Toast.LENGTH_LONG).show()
    }

    private fun showPlaybackSettings() {
        val choices = arrayOf("Automatic", "Off", "YADIF (FFmpeg)", "Decoder", "BWDIF (60 fps)")
        val selected = playbackPrefs.getInt("deinterlace_mode_v2", 0).coerceIn(0, 4)
        val decoderModes = arrayOf(
            "FFmpeg software",
            "Hardware preferred (software fallback)",
            "HARDWARE ONLY (stop on failure)"
        )
        val currentDecoder = playbackPrefs.getInt("video_decoder_mode", 2).coerceIn(0, 2)
        android.app.AlertDialog.Builder(this)
            .setTitle("Playback Settings")
            .setSingleChoiceItems(choices, selected) { dialog, which ->
                playbackPrefs.edit().putInt("deinterlace_mode_v2", which).apply()
                dialog.dismiss()
                Toast.makeText(
                    this,
                    "Deinterlacing: ${choices[which]} (applies to the next channel tune)",
                    Toast.LENGTH_LONG
                ).show()
                showPlaybackSettings()
            }
            .setPositiveButton("Decoder: ${decoderModes[currentDecoder]}") { dialog, _ ->
                val next = (currentDecoder + 1) % decoderModes.size
                playbackPrefs.edit().putInt("video_decoder_mode", next).apply()
                dialog.dismiss()
                Toast.makeText(this, "Video decoder: ${decoderModes[next]}", Toast.LENGTH_LONG).show()
                showPlaybackSettings()
            }
            .setNeutralButton("Inspect Android video codecs") { dialog, _ ->
                dialog.dismiss()
                showAndroidCodecInventory()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun signIn() {
        val user = email.text.toString().trim()
        val pass = password.text.toString()
        if (user.isBlank() || pass.isEmpty()) {
            Toast.makeText(this, "Enter your Tablo email and password.", Toast.LENGTH_SHORT).show()
            return
        }
        if (!guideRefreshGuard.tryStart()) {
            status.text = "A guide refresh is already in progress."
            return
        }
        busy(true, "Signing in to Tablo…")
        worker.execute {
            try {
                api.login(user, pass) { message ->
                    runOnUiThread { status.text = message }
                }
                try {
                    val snapshot = refreshGuideOnWorker()
                    runOnUiThread {
                        updateGuide(snapshot.channels, snapshot.airings)
                        status.text = "Signed in. Loaded ${snapshot.channels.size} channels and ${snapshot.airings.size} programs."
                        settingsLastRefreshText?.text = guideCacheSummary()
                        email.visibility = View.GONE
                        password.visibility = View.GONE
                    }
                } catch (guideError: Exception) {
                    runOnUiThread {
                        updateGuide(loadCachedChannels(), readScheduleCache())
                        status.text = "Signed in, but the local schedule refresh failed; showing saved Tablo guide data: ${guideError.message ?: guideError.javaClass.simpleName}"
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    busy(false, "Sign-in failed: ${e.message ?: e.javaClass.simpleName}")
                }
            } finally {
                guideRefreshGuard.finish()
                runOnUiThread { if (::guide.isInitialized) guide.isEnabled = true }
            }
        }
    }

    private fun loadGuide() {
        refreshGuideInBackground("settings", force = true)
    }

    private data class GuideSnapshot(val channels: List<OtaChannel>, val airings: List<ProgramAiring>)

    private fun refreshGuideInBackground(reason: String, force: Boolean = false) {
        val identity = currentGuideIdentity()
        if (identity == null) {
            DiagnosticLogger.log("GUIDE", "REFRESH_SKIPPED", "reason=no_session")
            return
        }
        val cache = scheduleCache.read(identity)
        if (!force && cache != null && System.currentTimeMillis() - cache.first <= GUIDE_REFRESH_INTERVAL_MS) return
        if (!guideRefreshGuard.tryStart()) {
            DiagnosticLogger.log("GUIDE", "REFRESH_SKIPPED", "reason=already_running")
            return
        }
        DiagnosticLogger.log("GUIDE", "REFRESH_REQUESTED", "reason=$reason cachedPrograms=${guideAirings.size}")
        worker.execute {
            try {
                api.validateConnection()
                val snapshot = refreshGuideOnWorker()
                runOnUiThread {
                    updateGuide(snapshot.channels, snapshot.airings)
                    guideStatusText?.text = "Tablo guide updated · ${snapshot.channels.size} channels · ${snapshot.airings.size} programs"
                    if (::status.isInitialized) status.text = "Connected. Refreshed ${snapshot.airings.size} local Tablo program airings."
                    settingsLastRefreshText?.text = guideCacheSummary()
                }
            } catch (e: Exception) {
                DiagnosticLogger.error("GUIDE", "REFRESH_FAILED reason=$reason", e)
                runOnUiThread {
                    guideStatusText?.text = if (guideAirings.isNotEmpty()) {
                        "Tablo unavailable · showing saved program schedule (${guideAirings.size} programs)"
                    } else {
                        "Tablo schedule unavailable · open Settings to retry"
                    }
                    if (::status.isInitialized) status.text = "Refresh failed; cached guide data retained: ${e.message ?: e.javaClass.simpleName}"
                }
            } finally {
                guideRefreshGuard.finish()
                runOnUiThread { if (::guide.isInitialized) guide.isEnabled = true }
            }
        }
    }

    private fun refreshGuideOnWorker(): GuideSnapshot {
        val loadedChannels = api.fetchOtaChannels()
        if (loadedChannels.isEmpty()) throw ApiException(0, "Tablo returned an empty local channel list.")
        val loadedAirings = api.fetchGuideAirings { completed, total ->
            if (completed % 20 == 0 || completed == total) {
                DiagnosticLogger.log("GUIDE", "AIRINGS_PROGRESS", "batches=$completed totalBatches=$total")
            }
        }
        if (loadedAirings.isEmpty()) throw ApiException(0, "Tablo returned no local program schedule.")
        saveCachedChannels(loadedChannels)
        val identity = currentGuideIdentity() ?: throw ApiException(401, "Tablo session expired.")
        scheduleCache.write(identity, loadedAirings, System.currentTimeMillis())
        return GuideSnapshot(loadedChannels, loadedAirings)
    }

    private fun updateGuide(channels: List<OtaChannel>, airings: List<ProgramAiring>) {
        guideChannels = channels
        guideAirings = airings
        guideView?.submit(channels, airings)
        if (channels.isEmpty() || airings.isEmpty()) {
            guideStatusText?.text = if (api.session == null) "Open the sidebar and sign in to load the Tablo guide." else
                "The Tablo has not returned program schedule data yet. Open Settings to retry."
        }
    }

    private fun readScheduleCache(): List<ProgramAiring> =
        currentGuideIdentity()?.let { scheduleCache.read(it)?.second }.orEmpty()

    private fun guideCacheSummary(): String {
        val cache = currentGuideIdentity()?.let { scheduleCache.read(it) }
        if (cache == null) return "Guide cache: no program schedule cached"
        val last = java.text.DateFormat.getDateTimeInstance().format(Date(cache.first))
        return "Guide cache: ${guideChannels.size} channels, ${cache.second.size} programs\nLast refreshed: $last\nAge: ${(System.currentTimeMillis() - cache.first).coerceAtLeast(0L) / 60_000L} minutes"
    }

    private fun refreshGuideInBackgroundIfNeeded() = refreshGuideInBackground("manual")

    private fun tuneChannel(channel: OtaChannel) {
        playerReturnScreen = Screen.GUIDE
        DiagnosticLogger.log("PLAYBACK", "CHANNEL_SELECTED", "channel=${channel.displayName} channelId=${channel.identifier}")
        worker.execute {
            try {
                val oldToken = activeWatchToken
                activeWatchToken = ""
                if (oldToken.isNotBlank()) api.endWatch(oldToken)

                val tunerMessage = try {
                    val snapshot = api.getTunerSnapshot()
                    if (snapshot.free <= 0) {
                        "Tuners busy — trying ${channel.displayName} anyway…"
                    } else {
                        "Tuner available — tuning ${channel.displayName}…"
                    }
                } catch (e: Exception) {
                    "Tuner status unavailable — trying ${channel.displayName} anyway…"
                }

                runOnUiThread { guideStatusText?.text = tunerMessage }
                DiagnosticLogger.log("WATCH", "SESSION_CREATE_REQUEST", "channel=${channel.displayName}")
                val stream = api.startWatch(channel)
                activeWatchToken = stream.token
                playingChannel = channel
                DiagnosticLogger.log(
                    "WATCH",
                    "SESSION_CREATED",
                    "channel=${channel.displayName} tokenPresent=${stream.token.isNotBlank()} " +
                        "playlistUrlPresent=${stream.playlistUrl.isNotBlank()}"
                )
                runOnUiThread {
                    DiagnosticLogger.log("PLAYBACK", "CHANNEL_STREAM_READY", "channel=${channel.displayName}")
                    showPlayer(channel, stream.playlistUrl)
                }
            } catch (e: Exception) {
                runOnUiThread {
                    guideStatusText?.text = "Could not tune ${channel.displayName}: ${e.message ?: e.javaClass.simpleName}"
                    Toast.makeText(this, "Could not tune ${channel.displayName}: ${e.message ?: e.javaClass.simpleName}", Toast.LENGTH_LONG).show()
                }
                DiagnosticLogger.error("PLAYBACK", "CHANNEL_START_FAILED channel=${channel.displayName}", e)
            }
        }
    }

    private fun channelRowBackground(): StateListDrawable {
        fun shape(fill: Int, stroke: Int): GradientDrawable =
            GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 8f
                setColor(fill)
                setStroke(2, stroke)
            }

        return StateListDrawable().apply {
            addState(
                intArrayOf(android.R.attr.state_focused),
                shape(0x663A9DFF, 0xFF69B9FF.toInt())
            )
            addState(
                intArrayOf(android.R.attr.state_selected),
                shape(0x443A9DFF, 0xFF398DDF.toInt())
            )
            addState(
                intArrayOf(),
                shape(Color.TRANSPARENT, 0x00101820)
            )
        }
    }

    private fun showNativePlayer(channel: OtaChannel, playlistUrl: String) {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
        }

        val header = TextView(this).apply {
            text = "${channel.displayName}  •  NATIVE LIVE"
            textSize = 21f
            setTextColor(Color.WHITE)
            setPadding(20, 14, 20, 14)
            setBackgroundColor(0xFF18232D.toInt())
        }

        val video = SurfaceView(this)
        nativeSurfaceView = video
        root.addView(header)
        root.addView(video, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)

        video.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                nativePlaybackThread = Thread {
                    try {
                        val result = NativeFfmpeg.play(playlistUrl, channel.displayName, holder.surface, playbackPrefs.getInt("deinterlace_mode_v2", 0), playbackPrefs.getInt("video_decoder_mode", 2))
                        runOnUiThread {
                            if (nativeSurfaceView === video) {
                                header.text = result
                            }
                        }
                    } catch (e: Throwable) {
                        runOnUiThread {
                            header.text =
                                "Native playback error: ${e.message ?: e.javaClass.simpleName}"
                        }
                    }
                }.apply {
                    name = "NativeFFmpegPlayback"
                    start()
                }
            }

            override fun surfaceChanged(
                holder: SurfaceHolder, format: Int, width: Int, height: Int
            ) = Unit

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                NativeFfmpeg.stopPlayback()
            }
        })
    }

    private fun stopNativePlayback(reloadGuide: Boolean) {
        NativeFfmpeg.stopPlayback()
        nativeSurfaceView = null
        nativePlaybackThread = null

        val token = activeWatchToken
        activeWatchToken = ""
        playingChannel = null

        if (token.isNotBlank()) {
            worker.execute { api.endWatch(token) }
        }

        if (reloadGuide && !isFinishing) {
            buildUi()
            loadGuide()
        }
    }

    private fun showPlayer(channel: OtaChannel, playlistUrl: String) {
        currentScreen = Screen.PLAYER
        val playbackSession = java.util.UUID.randomUUID().toString()
        activePlaybackSession = playbackSession
        media3Monitor?.let(media3Handler::removeCallbacks)
        media3Monitor = null
        playerView?.player = null
        player?.release()
        player = null

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
        }
        val header = TextView(this).apply {
            text = "${channel.displayName}   •   MEDIA3 STARTING"
            textSize = 22f
            setTextColor(Color.WHITE)
            setPadding(20, 12, 20, 12)
            setBackgroundColor(0xFF18232D.toInt())
        }
        val view = PlayerView(this).apply {
            useController = true
            controllerAutoShow = true
            setShowBuffering(PlayerView.SHOW_BUFFERING_ALWAYS)
        }
        playerView = view
        root.addView(header)
        val videoFrame = FrameLayout(this)
        videoFrame.addView(view, FrameLayout.LayoutParams(-1, -1))
        val clock = TextView(this).apply {
            textSize = 27f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            setPadding(dp(18), dp(10), dp(18), dp(10))
            setBackgroundColor(0xb9000000.toInt())
            visibility = View.GONE
        }
        playbackClock = clock
        videoFrame.addView(clock, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply {
            setMargins(0, dp(22), dp(24), 0)
        })
        root.addView(videoFrame, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)

        view.setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { visibility ->
            clock.visibility = visibility
            if (visibility == View.VISIBLE) startPlaybackClock(playbackSession) else stopPlaybackClock()
        })
        (view.videoSurfaceView as? SurfaceView)?.holder?.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                DiagnosticLogger.log("MEDIA3", "SURFACE_CREATED", "playbackSession=$playbackSession attached=${view.isAttachedToWindow}")
            }
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                DiagnosticLogger.log("MEDIA3", "SURFACE_CHANGED", "playbackSession=$playbackSession width=$width height=$height format=$format")
            }
            override fun surfaceDestroyed(holder: SurfaceHolder) {
                DiagnosticLogger.log("MEDIA3", "SURFACE_DESTROYED", "playbackSession=$playbackSession")
            }
        })
        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = DiagnosticLogger.log("MEDIA3", "PLAYER_VIEW_ATTACHED", "playbackSession=$playbackSession")
            override fun onViewDetachedFromWindow(v: View) = DiagnosticLogger.log("MEDIA3", "PLAYER_VIEW_DETACHED", "playbackSession=$playbackSession")
        })

        DiagnosticLogger.log(
            "MEDIA3",
            "PLAYER_INITIALIZE_REQUEST",
            "playbackSession=$playbackSession channel=${channel.displayName} channelId=${channel.identifier} " +
                "mime=${MimeTypes.APPLICATION_M3U8} playlistUrlPresent=${playlistUrl.isNotBlank()}"
        )
        val exo = ExoPlayer.Builder(this, Mpeg2FrameRateRenderersFactory(this)).build()
        player = exo
        view.player = exo
        DiagnosticLogger.log("MEDIA3", "PLAYER_INITIALIZED", "playbackSession=$playbackSession channel=${channel.displayName}")

        var firstFrameLogged = false
        var droppedVideoFrames = 0L
        val loadAttempts = mutableMapOf<Long, Int>()

        exo.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                val stateName = when (playbackState) {
                    Player.STATE_IDLE -> "IDLE"
                    Player.STATE_BUFFERING -> "BUFFERING"
                    Player.STATE_READY -> "READY"
                    Player.STATE_ENDED -> "ENDED"
                    else -> "UNKNOWN"
                }
                DiagnosticLogger.log("MEDIA3", "PLAYBACK_STATE", "playbackSession=$playbackSession channel=${channel.displayName} state=$stateName buffering=${playbackState == Player.STATE_BUFFERING}")
                header.text = when (playbackState) {
                    Player.STATE_BUFFERING -> "${channel.displayName}   •   BUFFERING"
                    Player.STATE_READY -> "${channel.displayName}   •   MEDIA3 LIVE"
                    Player.STATE_ENDED -> "${channel.displayName}   •   STREAM ENDED"
                    else -> "${channel.displayName}   •   MEDIA3 ${stateName}"
                }
            }

            override fun onIsLoadingChanged(isLoading: Boolean) {
                DiagnosticLogger.log("MEDIA3", "LOADING_STATE", "channel=${channel.displayName} isLoading=${isLoading}")
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                DiagnosticLogger.log("MEDIA3", "IS_PLAYING_CHANGED", "playbackSession=$playbackSession channel=${channel.displayName} isPlaying=$isPlaying positionMs=${exo.currentPosition}")
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                DiagnosticLogger.log(
                    "MEDIA3",
                    if (playWhenReady) "PLAY_REQUESTED" else "PAUSE_REQUESTED",
                    "playbackSession=$playbackSession channel=${channel.displayName} reason=$reason state=${exo.playbackState} positionMs=${exo.currentPosition}"
                )
            }

            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                tracks.groups.forEach { group ->
                    for (index in 0 until group.length) {
                        val format = group.mediaTrackGroup.getFormat(index)
                        if (format.sampleMimeType?.startsWith("video/") == true) {
                            DiagnosticLogger.log(
                                "MEDIA3",
                                "VIDEO_FORMAT",
                                "playbackSession=$playbackSession mime=${format.sampleMimeType} " +
                                    "width=${format.width} height=${format.height} frameRate=${format.frameRate} " +
                                    "mpeg2SequenceHeaderRate=${if (format.frameRate > 0f) format.frameRate else "unavailable_in_Format"} " +
                                    "interlace=not_exposed_by_Media3_Format parserFrameDurationUs=not_exposed_by_public_listener selected=${group.isSelected}"
                            )
                        }
                    }
                }
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                DiagnosticLogger.log(
                    "MEDIA3",
                    "VIDEO_SIZE",
                    "playbackSession=$playbackSession channel=${channel.displayName} width=${videoSize.width} height=${videoSize.height} " +
                        "pixelAspectRatio=${videoSize.pixelWidthHeightRatio} " +
                        "unappliedRotationDegrees=${videoSize.unappliedRotationDegrees}"
                )
            }

            override fun onPlayerError(error: PlaybackException) {
                header.text = "Playback error: ${error.errorCodeName}"
                DiagnosticLogger.log(
                    "MEDIA3",
                    "PLAYBACK_RECOVERY_REQUIRED",
                    "playbackSession=$playbackSession channel=${channel.displayName} state=${exo.playbackState} isPlaying=${exo.isPlaying} positionMs=${exo.currentPosition}"
                )
                DiagnosticLogger.error(
                    "MEDIA3",
                    "PLAYBACK_ERROR playbackSession=$playbackSession channel=${channel.displayName} code=${error.errorCode} name=${error.errorCodeName}",
                    error
                )
                Toast.makeText(
                    this@MainActivity,
                    "Stream playback failed: ${error.errorCodeName}",
                    Toast.LENGTH_LONG
                ).show()
            }
        })

        exo.addAnalyticsListener(object : AnalyticsListener {
            override fun onVideoInputFormatChanged(
                eventTime: AnalyticsListener.EventTime,
                format: androidx.media3.common.Format,
                decoderReuseEvaluation: androidx.media3.exoplayer.DecoderReuseEvaluation?
            ) {
                val reuse = decoderReuseEvaluation
                DiagnosticLogger.log(
                    "MEDIA3",
                    "VIDEO_INPUT_FORMAT_CHANGED",
                    "playbackSession=$playbackSession decoder=${reuse?.decoderName ?: "unknown"} " +
                        "width=${format.width} height=${format.height} frameRate=${format.frameRate} " +
                        "reuseResult=${reuse?.result ?: "unknown"} discardReasons=${reuse?.discardReasons ?: "unknown"}"
                )
            }

            override fun onVideoDecoderReleased(eventTime: AnalyticsListener.EventTime, decoderName: String) {
                DiagnosticLogger.log("MEDIA3", "VIDEO_DECODER_RELEASED", "playbackSession=$playbackSession decoder=$decoderName")
            }

            override fun onLoadStarted(
                eventTime: AnalyticsListener.EventTime,
                loadEventInfo: androidx.media3.exoplayer.source.LoadEventInfo,
                mediaLoadData: androidx.media3.exoplayer.source.MediaLoadData
            ) {
                DiagnosticLogger.log(
                    "MEDIA3_IO",
                    "LOAD_STARTED",
                    "playbackSession=$playbackSession task=${loadEventInfo.loadTaskId} " +
                        "attempt=${loadAttempts[loadEventInfo.loadTaskId] ?: 0} type=${mediaLoadData.dataType} " +
                        "trackType=${mediaLoadData.trackType} mediaStartMs=${mediaLoadData.mediaStartTimeMs} mediaEndMs=${mediaLoadData.mediaEndTimeMs}"
                )
            }

            override fun onLoadCompleted(
                eventTime: AnalyticsListener.EventTime,
                loadEventInfo: androidx.media3.exoplayer.source.LoadEventInfo,
                mediaLoadData: androidx.media3.exoplayer.source.MediaLoadData
            ) {
                DiagnosticLogger.log(
                    "MEDIA3_IO",
                    "LOAD_COMPLETED",
                    "playbackSession=$playbackSession task=${loadEventInfo.loadTaskId} type=${mediaLoadData.dataType} " +
                        "bytesLoaded=${loadEventInfo.bytesLoaded} elapsedMs=${loadEventInfo.elapsedRealtimeMs - loadEventInfo.loadDurationMs}"
                )
            }

            override fun onLoadError(
                eventTime: AnalyticsListener.EventTime,
                loadEventInfo: androidx.media3.exoplayer.source.LoadEventInfo,
                mediaLoadData: androidx.media3.exoplayer.source.MediaLoadData,
                error: java.io.IOException,
                wasCanceled: Boolean
            ) {
                val attempts = (loadAttempts[loadEventInfo.loadTaskId] ?: 0) + 1
                loadAttempts[loadEventInfo.loadTaskId] = attempts
                DiagnosticLogger.error(
                    "MEDIA3_IO",
                    "LOAD_FAILED playbackSession=$playbackSession task=${loadEventInfo.loadTaskId} attempt=$attempts " +
                        "type=${mediaLoadData.dataType} trackType=${mediaLoadData.trackType} bytesLoaded=${loadEventInfo.bytesLoaded} canceled=$wasCanceled",
                    error
                )
                DiagnosticLogger.log("MEDIA3_IO", "LOAD_RETRY_OBSERVED", "playbackSession=$playbackSession task=${loadEventInfo.loadTaskId} attempt=$attempts")
            }

            override fun onVideoDecoderInitialized(
                eventTime: AnalyticsListener.EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long
            ) {
                DiagnosticLogger.log(
                    "MEDIA3",
                    "VIDEO_DECODER_INITIALIZED",
                    "playbackSession=$playbackSession channel=${channel.displayName} decoder=${decoderName} " +
                        "initializationDurationMs=${initializationDurationMs}"
                )
            }

            override fun onRenderedFirstFrame(
                eventTime: AnalyticsListener.EventTime,
                output: Any,
                renderTimeMs: Long
            ) {
                if (firstFrameLogged) return
                firstFrameLogged = true
                DiagnosticLogger.log(
                    "MEDIA3",
                    "FIRST_VIDEO_FRAME_RENDERED",
                    "playbackSession=$playbackSession channel=${channel.displayName} renderTimeMs=${renderTimeMs}"
                )
            }

            override fun onDroppedVideoFrames(
                eventTime: AnalyticsListener.EventTime,
                droppedFrames: Int,
                elapsedMs: Long
            ) {
                droppedVideoFrames += droppedFrames.toLong()
                DiagnosticLogger.warn(
                    "MEDIA3",
                    "VIDEO_FRAMES_DROPPED",
                    "playbackSession=$playbackSession channel=${channel.displayName} droppedFrames=${droppedFrames} elapsedMs=${elapsedMs} " +
                        "totalDroppedFrames=${droppedVideoFrames}"
                )
            }
        })

        val monitor = object : Runnable {
            override fun run() {
                if (player !== exo) return
                val stateName = when (exo.playbackState) {
                    Player.STATE_IDLE -> "IDLE"
                    Player.STATE_BUFFERING -> "BUFFERING"
                    Player.STATE_READY -> "READY"
                    Player.STATE_ENDED -> "ENDED"
                    else -> "UNKNOWN"
                }
                DiagnosticLogger.log(
                    "MEDIA3",
                    "SUSTAINED_PLAYBACK",
                    "playbackSession=$playbackSession channel=${channel.displayName} state=${stateName} isPlaying=${exo.isPlaying} " +
                        "positionMs=${exo.currentPosition} bufferedPositionMs=${exo.bufferedPosition} " +
                        "droppedVideoFrames=${droppedVideoFrames}"
                )
                media3Handler.postDelayed(this, 15_000L)
            }
        }
        media3Monitor = monitor
        media3Handler.postDelayed(monitor, 15_000L)

        val item = MediaItem.Builder()
            .setUri(playlistUrl)
            .setMimeType(MimeTypes.APPLICATION_M3U8)
            .build()
        exo.setMediaItem(item)
        exo.prepare()
        exo.playWhenReady = true
    }

    private fun startPlaybackClock(playbackSession: String) {
        playbackClockTicker?.let(media3Handler::removeCallbacks)
        val ticker = object : Runnable {
            override fun run() {
                if (activePlaybackSession != playbackSession || playbackClock?.visibility != View.VISIBLE) return
                playbackClock?.text = java.text.SimpleDateFormat("h:mm:ss a", Locale.getDefault()).format(Date())
                media3Handler.postDelayed(this, 1000L)
            }
        }
        playbackClockTicker = ticker
        ticker.run()
    }

    private fun stopPlaybackClock() {
        playbackClockTicker?.let(media3Handler::removeCallbacks)
        playbackClockTicker = null
    }

    private fun stopPlayback(reloadGuide: Boolean) {
        media3Monitor?.let(media3Handler::removeCallbacks)
        media3Monitor = null
        stopPlaybackClock()
        val oldPlayer = player
        player = null
        playerView?.player = null
        playerView = null
        if (oldPlayer != null) {
            DiagnosticLogger.log("MEDIA3", "PLAYER_RELEASE_REQUESTED", "reason=stop_or_back playbackSession=$activePlaybackSession")
            oldPlayer.release()
            DiagnosticLogger.log("MEDIA3", "PLAYER_RELEASED", "reason=stop_or_back playbackSession=$activePlaybackSession")
        }
        DiagnosticLogger.log("PLAYBACK", "STREAM_SESSION_TERMINATED", "playbackSession=$activePlaybackSession tokenPresent=${activeWatchToken.isNotBlank()}")
        activePlaybackSession = ""
        playbackClock = null
        val token = activeWatchToken
        activeWatchToken = ""
        playingChannel = null

        if (token.isNotBlank()) {
            DiagnosticLogger.log("WATCH", "SESSION_RELEASE_QUEUED", "tokenPresent=true")
            worker.execute { api.endWatch(token) }
        }
        if (reloadGuide && !isFinishing) {
            if (playerReturnScreen == Screen.RECORDINGS) showRecordingsScreen() else buildUi()
        }
    }

    private fun busy(value: Boolean, message: String) {
        status.text = message
        login.isEnabled = !value
        guide.isEnabled = !value
    }

    @Deprecated("Use system back navigation")
    override fun onBackPressed() {
        when {
            currentScreen == Screen.SIDEBAR -> closeSidebar()
            currentScreen == Screen.SETTINGS || currentScreen == Screen.RECORDINGS -> returnToGuide()
            nativeSurfaceView != null -> stopNativePlayback(true)
            player != null -> stopPlayback(true)
            currentScreen == Screen.GUIDE -> {
                DiagnosticLogger.log("APP", "BACK_FROM_GUIDE")
                super.onBackPressed()
            }
            else -> super.onBackPressed()
        }
    }

    override fun onDestroy() {
        NativeFfmpeg.stopPlayback()
        media3Monitor?.let(media3Handler::removeCallbacks)
        media3Monitor = null
        val oldPlayer = player
        player = null
        stopPlaybackClock()
        oldPlayer?.release()
        val token = activeWatchToken
        activeWatchToken = ""
        if (token.isNotBlank()) {
            try {
                api.endWatch(token)
            } catch (_: Exception) {
            }
        }
        worker.shutdown()
        super.onDestroy()
    }

    private fun currentGuideIdentity(): GuideCacheIdentity? {
        val session = api.session ?: return null
        return GuideCacheIdentity(session.email, session.profileId, session.serverId)
    }

    private fun readGuideCache(): GuideCacheRead {
        val identity = currentGuideIdentity()
            ?: return GuideCacheRead(emptyList(), GuideCacheState.INVALID, 0L)
        return guideCache.read(identity, System.currentTimeMillis())
    }

    private fun saveCachedChannels(list: List<OtaChannel>) {
        val identity = currentGuideIdentity()
            ?: throw IllegalStateException("Cannot save a guide without an active Tablo session.")
        val channels = list.map {
            GuideCacheChannel(it.identifier, it.major, it.minor, it.callSign, it.network)
        }
        guideCache.save(identity, channels, System.currentTimeMillis())
    }

    private fun loadCachedChannels(): List<OtaChannel> =
        readGuideCache().channels.map {
            OtaChannel(it.identifier, it.major, it.minor, it.callSign, it.network)
        }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val GUIDE_PREFS = "tablostream_player_guide_prefs"
        private const val KEY_GUIDE_ENVELOPE = "ota_guide_envelope"
        private const val KEY_CHANNELS = "ota_channels"
        private const val KEY_GUIDE_TIME = "ota_channels_saved_at"
        private const val KEY_PROFILE_ID = "profile_id"
        private const val KEY_SERVER_ID = "server_id"
        private const val REQUEST_EXPORT_DIAGNOSTICS = 7001
        private const val GUIDE_REFRESH_INTERVAL_MS = 6L * 60L * 60L * 1000L
    }
}
