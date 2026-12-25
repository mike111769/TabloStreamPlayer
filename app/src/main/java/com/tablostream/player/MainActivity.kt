package com.tablostream.player

import android.app.Activity
import android.os.Bundle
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
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import java.io.File
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var api: TabloApi
    private lateinit var status: TextView
    private lateinit var email: EditText
    private lateinit var password: EditText
    private lateinit var login: Button
    private lateinit var guide: Button
    private lateinit var channels: LinearLayout

    private var player: ExoPlayer? = null
    private var playerView: PlayerView? = null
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        api = TabloApi(this)
        buildUi()
        if (api.session != null) {
            email.visibility = View.GONE
            password.visibility = View.GONE
            login.visibility = View.GONE

            val cached = loadCachedChannels()
            if (cached.isNotEmpty()) {
                displayChannelList(cached)
                status.text = "Saved guide loaded (${cached.size} channels). Checking for updates..."
            } else {
                status.text = "Saved Tablo session found. Load the channel guide."
                guide.requestFocus()
            }

            worker.execute {
                try {
                    api.validateConnection()
                    val age = System.currentTimeMillis() - cachedGuideTime()
                    if (age > GUIDE_REFRESH_MS || cached.isEmpty()) {
                        try {
                            val refreshed = refreshGuideOnWorker()
                            runOnUiThread {
                                displayChannelList(refreshed)
                                status.text = "Guide refreshed: ${refreshed.size} OTA channels."
                            }
                        } catch (guideError: Exception) {
                            runOnUiThread {
                                if (cached.isNotEmpty()) {
                                    status.text = "Tablo reachable, but refresh failed; using saved guide: ${guideError.message ?: guideError.javaClass.simpleName}"
                                } else {
                                    status.text = "Guide load failed: ${guideError.message ?: guideError.javaClass.simpleName}"
                                }
                            }
                        }
                    } else {
                        runOnUiThread {
                            if (cached.isNotEmpty()) {
                                status.text = "Connected session found. Saved guide is current (${cached.size} channels)."
                            }
                        }
                    }
                } catch (e: Exception) {
                    runOnUiThread {
                        if (cached.isNotEmpty()) {
                            status.text = "Offline / Tablo unreachable; using saved guide (${cached.size} channels)."
                        } else {
                            status.text = "Could not reach Tablo: ${e.message ?: e.javaClass.simpleName}"
                        }
                    }
                }
            }
        } else {
            status.text = "Sign in to your Tablo account."
            email.requestFocus()
        }
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 24, 32, 24)
            setBackgroundColor(0xFF101820.toInt())
        }
        val title = TextView(this).apply {
            text = "TabloStream Player"
            textSize = 30f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
        }
        status = TextView(this).apply {
            textSize = 18f
            setTextColor(0xFFB8D7E8.toInt())
            setPadding(0, 12, 0, 16)
        }
        email = EditText(this).apply {
            hint = "Tablo email"
            setSingleLine(true)
            textSize = 18f
            inputType = 33
        }
        password = EditText(this).apply {
            hint = "Tablo password"
            setSingleLine(true)
            textSize = 18f
            inputType = 129
        }
        login = Button(this).apply {
            text = "Sign in to Tablo"
            setOnClickListener { signIn() }
        }
        guide = Button(this).apply {
            text = "Load channel guide"
            setOnClickListener { loadGuide() }
        }
        channels = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply { addView(channels) }

        root.addView(title)
        root.addView(status)
        root.addView(email)
        root.addView(password)
        root.addView(login)
        root.addView(guide)
        val playbackSettings = Button(this).apply {
            text = "Playback settings"
            setOnClickListener { showPlaybackSettings() }
        }
        root.addView(playbackSettings)
        val nativeTest = Button(this).apply {
            text = "Test Native FFmpeg"
            setOnClickListener {
                try {
                    status.text = NativeFfmpeg.versionReport()
                } catch (e: Throwable) {
                    status.text = "Native FFmpeg test failed: ${e.message ?: e.javaClass.simpleName}"
                }
            }
        }
        root.addView(nativeTest)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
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
        busy(true, "Signing in to Tablo…")
        worker.execute {
            try {
                api.login(user, pass) { message ->
                    runOnUiThread { status.text = message }
                }
                runOnUiThread {
                    email.visibility = View.GONE
                    password.visibility = View.GONE
                    login.visibility = View.GONE
                    status.text = "Signed in. Downloading channel guide..."
                }

                try {
                    val result = refreshGuideOnWorker()
                    runOnUiThread {
                        displayChannelList(result)
                        busy(false, "Signed in. Loaded ${result.size} OTA channels. Select one to watch.")
                    }
                } catch (guideError: Exception) {
                    runOnUiThread {
                        val cached = loadCachedChannels()
                        if (cached.isNotEmpty()) {
                            displayChannelList(cached)
                            busy(false, "Signed in, but guide download failed; using saved guide: ${guideError.message ?: guideError.javaClass.simpleName}")
                        } else {
                            busy(false, "Signed in, but guide download failed: ${guideError.message ?: guideError.javaClass.simpleName}")
                            guide.requestFocus()
                        }
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    busy(false, "Sign-in failed: ${e.message ?: e.javaClass.simpleName}")
                }
            }
        }
    }

    private fun loadGuide() {
        val cached = loadCachedChannels()
        if (cached.isNotEmpty()) {
            displayChannelList(cached)
            status.text = "Displaying saved guide while fetching fresh data…"
        } else {
            busy(true, "Loading OTA channel guide…")
        }

        worker.execute {
            try {
                val result = refreshGuideOnWorker()
                runOnUiThread {
                    displayChannelList(result)
                    busy(false, "Loaded ${result.size} OTA channels. Select one to watch.")
                }
            } catch (e: Exception) {
                runOnUiThread {
                    val currentCached = loadCachedChannels()
                    if (currentCached.isNotEmpty()) {
                        displayChannelList(currentCached)
                        busy(false, "Guide refresh failed; keeping saved guide (${currentCached.size} channels): ${e.message ?: e.javaClass.simpleName}")
                    } else {
                        busy(false, "Guide load failed: ${e.message ?: e.javaClass.simpleName}")
                    }
                }
            }
        }
    }

    private fun displayChannelList(result: List<OtaChannel>) {
        channels.removeAllViews()
        channelRows.clear()
        result.forEach { channel ->
            val savedResolution = resolutionPrefs.getString(channel.identifier, "—")
            val row = TextView(this).apply {
                text = "${channel.displayName}    ${channel.network}    ${savedResolution}"
                textSize = 19f
                setTextColor(Color.WHITE)
                setPadding(18, 17, 18, 17)
                isFocusable = true
                isFocusableInTouchMode = true
                background = channelRowBackground()
                setOnFocusChangeListener { v, focused ->
                    v.isSelected = focused
                }
                setOnClickListener { tuneChannel(channel) }
            }
            channelRows[channel.identifier] = row
            channels.addView(row)
        }
        if (channels.childCount > 0 && channels.focusedChild == null) {
            channels.getChildAt(0).requestFocus()
        }
    }

    private fun refreshGuideOnWorker(): List<OtaChannel> {
        val loaded = api.fetchOtaChannels()
        if (loaded.isEmpty()) {
            throw ApiException(0, "Tablo returned an empty OTA channel list.")
        }
        saveCachedChannels(loaded)
        return loaded
    }

    private fun tuneChannel(channel: OtaChannel) {
        busy(true, "Checking tuner availability for ${channel.displayName}…")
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

                runOnUiThread { status.text = tunerMessage }
                val stream = api.startWatch(channel)

                activeWatchToken = stream.token
                playingChannel = channel

                val report = NativeFfmpeg.decodeTest(stream.playlistUrl, 12)
                val match = Regex("Resolution: (\\d+) x (\\d+)").find(report)
                val resolution = match?.let {
                    val height = it.groupValues[2].toInt()
                    when (height) {
                        1080 -> "1080i"
                        720 -> "720p"
                        480 -> "480i"
                        else -> "${height}p"
                    }
                } ?: "Unknown"

                resolutionPrefs.edit()
                    .putString(channel.identifier, resolution)
                    .apply()

                runOnUiThread {
                    channelRows[channel.identifier]?.text =
                        "${channel.displayName}    ${channel.network}    $resolution"
                    showNativePlayer(channel, stream.playlistUrl)
                }
            } catch (e: Exception) {
                runOnUiThread {
                    busy(false, "Could not tune ${channel.displayName}: ${e.message ?: e.javaClass.simpleName}")
                }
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
        player?.release()
        player = null

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
        }
        val header = TextView(this).apply {
            text = "${channel.displayName}   •   LIVE"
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
        root.addView(view, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)

        val exo = ExoPlayer.Builder(this).build()
        player = exo
        view.player = exo

        exo.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_BUFFERING -> header.text = "${channel.displayName}   •   BUFFERING"
                    Player.STATE_READY -> header.text = "${channel.displayName}   •   LIVE"
                    Player.STATE_ENDED -> header.text = "${channel.displayName}   •   STREAM ENDED"
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                header.text = "Playback error: ${error.errorCodeName}"
                Toast.makeText(
                    this@MainActivity,
                    "Stream playback failed: ${error.message}",
                    Toast.LENGTH_LONG
                ).show()
            }
        })

        val item = MediaItem.Builder()
            .setUri(playlistUrl)
            .setMimeType(MimeTypes.APPLICATION_M3U8)
            .build()

        exo.setMediaItem(item)
        exo.prepare()
        exo.playWhenReady = true
    }

    private fun stopPlayback(reloadGuide: Boolean) {
        val oldPlayer = player
        player = null
        playerView?.player = null
        playerView = null
        oldPlayer?.release()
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

    private fun busy(value: Boolean, message: String) {
        status.text = message
        login.isEnabled = !value
        guide.isEnabled = !value
    }

    @Deprecated("Use system back navigation")
    override fun onBackPressed() {
        if (nativeSurfaceView != null) {
            stopNativePlayback(true)
        } else if (player != null) {
            stopPlayback(true)
        } else {
            super.onBackPressed()
        }
    }

    override fun onDestroy() {
        NativeFfmpeg.stopPlayback()
        val oldPlayer = player
        player = null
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

    private fun saveCachedChannels(list: List<OtaChannel>) {
        val array = org.json.JSONArray()
        list.forEach { channel ->
            array.put(org.json.JSONObject().apply {
                put("identifier", channel.identifier)
                put("major", channel.major)
                put("minor", channel.minor)
                put("callSign", channel.callSign)
                put("network", channel.network)
            })
        }
        val currentSession = api.session
        getSharedPreferences(GUIDE_PREFS, MODE_PRIVATE).edit()
            .putString(KEY_CHANNELS, array.toString())
            .putLong(KEY_GUIDE_TIME, System.currentTimeMillis())
            .putString(KEY_PROFILE_ID, currentSession?.profileId.orEmpty())
            .putString(KEY_SERVER_ID, currentSession?.serverId.orEmpty())
            .apply()
    }

    private fun loadCachedChannels(): List<OtaChannel> {
        val prefs = getSharedPreferences(GUIDE_PREFS, MODE_PRIVATE)
        val savedAt = prefs.getLong(KEY_GUIDE_TIME, 0L)
        val savedProfileId = prefs.getString(KEY_PROFILE_ID, "")
        val savedServerId = prefs.getString(KEY_SERVER_ID, "")
        val currentSession = api.session

        if (currentSession != null) {
            if (!savedProfileId.isNullOrBlank() && savedProfileId != currentSession.profileId) {
                clearGuideCache()
                return emptyList()
            }
            if (!savedServerId.isNullOrBlank() && savedServerId != currentSession.serverId) {
                clearGuideCache()
                return emptyList()
            }
        }

        if (savedAt <= 0L || System.currentTimeMillis() - savedAt > GUIDE_RETENTION_MS) {
            clearGuideCache()
            return emptyList()
        }
        return try {
            val array = org.json.JSONArray(prefs.getString(KEY_CHANNELS, "[]"))
            buildList {
                for (i in 0 until array.length()) {
                    val item = array.getJSONObject(i)
                    add(OtaChannel(
                        identifier = item.getString("identifier"),
                        major = item.optInt("major"),
                        minor = item.optInt("minor"),
                        callSign = item.getString("callSign"),
                        network = item.optString("network")
                    ))
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun cachedGuideTime(): Long = getSharedPreferences(GUIDE_PREFS, MODE_PRIVATE).getLong(KEY_GUIDE_TIME, 0L)

    private fun clearGuideCache() {
        getSharedPreferences(GUIDE_PREFS, MODE_PRIVATE).edit()
            .remove(KEY_CHANNELS)
            .remove(KEY_GUIDE_TIME)
            .remove(KEY_PROFILE_ID)
            .remove(KEY_SERVER_ID)
            .apply()
    }

    companion object {
        private const val GUIDE_PREFS = "tablostream_player_guide_prefs"
        private const val KEY_CHANNELS = "ota_channels"
        private const val KEY_GUIDE_TIME = "ota_channels_saved_at"
        private const val KEY_PROFILE_ID = "profile_id"
        private const val KEY_SERVER_ID = "server_id"
        private const val GUIDE_REFRESH_MS = 24L * 60L * 60L * 1000L
        private const val GUIDE_RETENTION_MS = 7L * GUIDE_REFRESH_MS
    }
}
