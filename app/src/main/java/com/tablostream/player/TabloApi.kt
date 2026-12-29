package com.tablostream.player

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import java.util.UUID

private const val CLOUD_HOST = "https://lighthousetv.ewscloud.com"
private const val CLOUD_AGENT = "Tablo-FAST/2.0.0 (Mobile; iPhone; iOS 16.6)"
private const val LOCAL_AGENT = "Tablo-FAST/1.7.0 (Mobile; iPhone; iOS 18.4)"

// These fixed signing values are the same public-app values used by TabloView/tablo-api.
private const val TABLO_HASH_KEY = "6l8jU5N43cEilqItmT3U2M2PFM3qPziilXqau9ys"
private const val TABLO_DEVICE_KEY = "ljpg6ZkwShVv8aI12E2LP55Ep8vq1uYDPvX0DdTB"

private val HTTP_DATE: DateTimeFormatter = DateTimeFormatter.RFC_1123_DATE_TIME.withZone(ZoneOffset.UTC)

data class TabloSession(
    val email: String,
    val accountToken: String,
    val tokenType: String,
    val lighthouseToken: String,
    val localUrl: String,
    val serverId: String,
    val deviceName: String,
    val profileId: String,
    val clientId: String
)

data class OtaChannel(
    val identifier: String,
    val major: Int,
    val minor: Int,
    val callSign: String,
    val network: String
) {
    val displayName: String
        get() = if (major > 0) "$major.$minor  $callSign" else callSign
}

data class TunerSlot(
    val index: Int,
    val inUse: Boolean,
    val recording: Boolean,
    val channelIdentifier: String,
    val channelPath: String
)

data class TunerSnapshot(
    val total: Int,
    val busy: Int,
    val recording: Int,
    val slots: List<TunerSlot>
) {
    val free: Int get() = (total - busy).coerceAtLeast(0)
}

data class TabloWatchStream(val playlistUrl: String, val token: String)

class TabloApi(private val context: Context) {
    var session: TabloSession? = CredentialStore.load(context)
        private set

    fun login(
        email: String,
        password: String,
        onProgress: (String) -> Unit = {}
    ): TabloSession {
        DiagnosticLogger.log(
            "AUTH",
            "LOGIN_START",
            "emailProvided=${email.isNotBlank()} passwordProvided=${password.isNotEmpty()}"
        )
        onProgress("Checking your Tablo email and password…")

        val login = try {
            cloudRequest(
                method = "POST",
                path = "/api/v2/login/",
                body = JSONObject().put("email", email).put("password", password).toString()
            )
        } catch (e: ApiException) {
            if (e.statusCode == 401 || e.statusCode == 403) {
                throw InvalidCredentialsException()
            }
            throw e
        }

        val accessToken = login.getString("access_token")
        val tokenType = login.optString("token_type", "Bearer")
        val authHeader = "$tokenType $accessToken"

        DiagnosticLogger.log("AUTH", "CREDENTIALS_ACCEPTED")
        onProgress("Loading your Tablo account…")
        val account = cloudRequest(
            "GET",
            "/api/v2/account/",
            null,
            mapOf("Authorization" to authHeader)
        )

        val profiles = account.optJSONArray("profiles") ?: JSONArray()
        val devices = account.optJSONArray("devices") ?: JSONArray()

        if (profiles.length() == 0) {
            throw ApiException(0, "No profiles were found on this Tablo account.")
        }
        if (devices.length() == 0) {
            throw ApiException(0, "No Tablo devices were found on this account.")
        }

        DiagnosticLogger.log(
            "AUTH",
            "ACCOUNT_LOADED",
            "profiles=${profiles.length()} devices=${devices.length()}"
        )
        val profile = profiles.getJSONObject(0)
        val device = devices.getJSONObject(0)
        val profileId = profile.getString("identifier")
        val serverId = device.getString("serverId")

        onProgress("Selecting your Tablo device…")
        val select = cloudRequest(
            "POST",
            "/api/v2/account/select/",
            JSONObject().put("pid", profileId).put("sid", serverId).toString(),
            mapOf("Authorization" to authHeader)
        )

        val created = TabloSession(
            email = email,
            accountToken = accessToken,
            tokenType = tokenType,
            lighthouseToken = select.getString("token"),
            localUrl = device.getString("url").trimEnd('/'),
            serverId = serverId,
            deviceName = device.optString("name", "Tablo"),
            profileId = profileId,
            clientId = UUID.randomUUID().toString()
        )

        session = created
        CredentialStore.save(context, created)
        DiagnosticLogger.log(
            "AUTH",
            "LOGIN_COMPLETE",
            "deviceName=${created.deviceName} sessionStored=true"
        )
        return created
    }

    fun signOut() {
        DiagnosticLogger.log("AUTH", "SIGN_OUT")
        session = null
        CredentialStore.clear(context)
    }

    fun fetchOtaChannels(): List<OtaChannel> {
        DiagnosticLogger.log("GUIDE", "API_FETCH_START")
        val paths = localRequest("GET", "/guide/channels") as? JSONArray
            ?: throw ApiException(0, "The Tablo did not return its local guide channels.")
        val channels = ArrayList<OtaChannel>()
        val pathList = jsonPaths(paths)
        for (batch in pathList.chunked(BATCH_SIZE)) {
            val response = localRequest("POST", "/batch", JSONArray(batch).toString()) as? JSONObject
                ?: throw ApiException(0, "The Tablo returned an invalid channel batch.")
            batch.forEach { path ->
                val item = response.optJSONObject(path) ?: return@forEach
                val info = item.optJSONObject("channel") ?: item
                val kind = info.optString("source", "ota").lowercase()
                if (kind != "ota") return@forEach
                val call = info.optString("call_sign").ifBlank {
                    info.optString("callSign").ifBlank { info.optString("name") }
                }
                val identifier = path.substringAfterLast('/')
                if (identifier.isBlank() || call.isBlank()) return@forEach
                channels += OtaChannel(
                    identifier = identifier,
                    major = info.optInt("major", 0),
                    minor = info.optInt("minor", 0),
                    callSign = call,
                    network = info.optString("network")
                )
            }
        }
        val sorted = channels.sortedWith(
            compareBy<OtaChannel> { it.major }.thenBy { it.minor }.thenBy { it.callSign }
        )
        DiagnosticLogger.log("GUIDE", "API_FETCH_COMPLETE", "otaChannels=${sorted.size}")
        return sorted
    }

    fun fetchGuideAirings(onProgress: (Int, Int) -> Unit = { _, _ -> }): List<ProgramAiring> {
        DiagnosticLogger.log("GUIDE", "LOCAL_AIRINGS_FETCH_START")
        val paths = localRequest("GET", "/guide/airings") as? JSONArray
            ?: throw ApiException(0, "The Tablo did not return its local program schedule.")
        val pathList = jsonPaths(paths)
        val batches = pathList.chunked(BATCH_SIZE)
        val result = ArrayList<ProgramAiring>()
        var failedBatchCount = 0
        batches.forEachIndexed { index, batch ->
            try {
                val response = localRequest("POST", "/batch", JSONArray(batch).toString()) as? JSONObject
                    ?: throw ApiException(0, "The Tablo returned an invalid program batch.")
                if (index == 0) {
                    val firstRecord = response.optJSONObject(batch.firstOrNull().orEmpty())
                    val nestedShape = firstRecord?.keys()?.asSequence()?.sorted()?.joinToString(",").orEmpty()
                    val childShape = firstRecord?.keys()?.asSequence()?.mapNotNull { key ->
                        firstRecord.optJSONObject(key)?.let { "$key:${it.keys().asSequence().sorted().joinToString(",")}" }
                    }?.sorted()?.joinToString(";").orEmpty()
                    val dateValue = firstRecord?.optJSONObject("airing_details")?.opt("datetime")
                    val dateShape = when (dateValue) {
                        is Number -> "numeric"
                        is String -> when {
                            dateValue.matches(Regex("\\d{10,13}")) -> "epoch_digits_${dateValue.length}"
                            dateValue.contains('T') && (dateValue.endsWith("Z") || dateValue.contains('+') || dateValue.lastIndexOf('-') > 9) -> "iso_with_zone"
                            dateValue.contains('T') -> "iso_without_zone"
                            else -> "string_length_${dateValue.length}"
                        }
                        else -> dateValue?.javaClass?.simpleName ?: "missing"
                    }
                    DiagnosticLogger.log(
                        "GUIDE",
                        "AIRING_RESPONSE_SHAPE",
                        "responseKeys=${response.length()} firstRecordKeys=$nestedShape childKeys=$childShape datetimeShape=$dateShape"
                    )
                }
                batch.forEach { path ->
                    val record = response.optJSONObject(path) ?: return@forEach
                    TabloGuideDataParser.airing(path, record)?.let(result::add)
                }
            } catch (e: Exception) {
                failedBatchCount++
                DiagnosticLogger.error("GUIDE", "LOCAL_AIRINGS_BATCH_FAILED index=${index + 1} total=${batches.size}", e)
            }
            onProgress(index + 1, batches.size)
        }
        if (result.isEmpty() && pathList.isNotEmpty()) {
            throw ApiException(0, "The Tablo schedule returned no readable program airings.")
        }
        val sorted = result.distinctBy { it.path }.sortedBy(ProgramAiring::startMs)
        DiagnosticLogger.log(
            "GUIDE",
            "LOCAL_AIRINGS_FETCH_COMPLETE",
            "paths=${pathList.size} resolved=${sorted.size} failedBatches=$failedBatchCount"
        )
        return sorted
    }

    fun fetchRecordings(): List<TabloRecording> {
        DiagnosticLogger.log("RECORDINGS", "LOCAL_LIBRARY_FETCH_START")
        val paths = localRequest("GET", "/recordings/airings") as? JSONArray
            ?: throw ApiException(0, "The Tablo did not return its recording library.")
        val pathList = jsonPaths(paths)
        val recordings = ArrayList<TabloRecording>()
        pathList.chunked(BATCH_SIZE).forEachIndexed { index, batch ->
            try {
                val response = localRequest("POST", "/batch", JSONArray(batch).toString()) as? JSONObject
                    ?: throw ApiException(0, "The Tablo returned an invalid recording batch.")
                batch.forEach { path ->
                    val record = response.optJSONObject(path) ?: return@forEach
                    TabloGuideDataParser.recording(path, record)?.let(recordings::add)
                }
            } catch (e: Exception) {
                DiagnosticLogger.error("RECORDINGS", "LIBRARY_BATCH_FAILED index=${index + 1} total=${pathList.size / BATCH_SIZE + 1}", e)
            }
        }
        DiagnosticLogger.log(
            "RECORDINGS",
            "LOCAL_LIBRARY_FETCH_COMPLETE",
            "paths=${pathList.size} resolved=${recordings.size}"
        )
        return recordings.sortedByDescending(TabloRecording::recordedAtMs)
    }

    fun serverInfo(): JSONObject = localRequest("GET", "/server/info") as? JSONObject
        ?: throw ApiException(0, "The Tablo did not return device information.")

    fun guideStatus(): JSONObject = localRequest("GET", "/server/guide/status") as? JSONObject
        ?: throw ApiException(0, "The Tablo did not return guide status.")

    fun startRecordingWatch(path: String): TabloWatchStream {
        require(path.startsWith("/recordings/")) { "Invalid Tablo recording path." }
        DiagnosticLogger.log("RECORDINGS", "PLAY_REQUEST", "recordingPathPresent=true")
        val response = localRequest("POST", "$path/watch") as? JSONObject
            ?: throw ApiException(0, "The Tablo did not return a recording stream.")
        val playlist = response.optString("playlist_url")
        val token = response.optString("token")
        if (playlist.isBlank()) throw ApiException(0, "The Tablo did not return a recording playlist.")
        DiagnosticLogger.log(
            "RECORDINGS",
            "PLAY_SESSION_CREATED",
            "tokenPresent=${token.isNotBlank()} playlistPresent=true"
        )
        return TabloWatchStream(playlist, token)
    }

    private fun jsonPaths(array: JSONArray): List<String> = buildList {
        for (i in 0 until array.length()) {
            array.optString(i).takeIf(String::isNotBlank)?.let(::add)
        }
    }

    fun getTunerSnapshot(): TunerSnapshot {
        DiagnosticLogger.log("TUNER", "SNAPSHOT_REQUEST")
        val info = localRequest("GET", "/server/info") as? JSONObject
            ?: throw ApiException(0, "The Tablo did not return its device information.")
        val tunerCount = info.optJSONObject("model")?.optInt("tuners", 0)?.takeIf { it > 0 } ?: 0
        val raw = localRequest("GET", "/server/tuners")
        val all = when (raw) {
            is JSONArray -> raw
            is JSONObject -> raw.optJSONArray("tuners") ?: raw.optJSONArray("slots") ?: JSONArray()
            else -> JSONArray()
        }
        if (tunerCount <= 0 || all.length() < tunerCount) {
            throw ApiException(0, "I couldn't verify the Tablo's physical OTA tuner list. No test was started.")
        }
        val physicalCount = tunerCount
        val slots = ArrayList<TunerSlot>()
        for (i in 0 until physicalCount) {
            val item = all.optJSONObject(i) ?: continue
            slots += TunerSlot(
                index = i + 1,
                inUse = item.optBoolean("in_use", false),
                recording = item.optBoolean("recording", false),
                channelIdentifier = item.optString("channel_identifier"),
                channelPath = item.optString("channel")
            )
        }
        if (slots.size != tunerCount) {
            throw ApiException(0, "The Tablo returned an incomplete physical tuner list. No test was started.")
        }
        val snapshot = TunerSnapshot(
            total = tunerCount,
            busy = slots.count { it.inUse || it.recording },
            recording = slots.count { it.recording },
            slots = slots
        )
        DiagnosticLogger.log(
            "TUNER",
            "SNAPSHOT_COMPLETE",
            "total=${snapshot.total} busy=${snapshot.busy} free=${snapshot.free} recording=${snapshot.recording}"
        )
        return snapshot
    }

    fun startWatch(channel: OtaChannel): TabloWatchStream {
        DiagnosticLogger.log(
            "WATCH",
            "API_START_REQUEST",
            "channel=${channel.displayName} identifier=${channel.identifier}"
        )
        val path = "/guide/channels/${channel.identifier}/watch"
        val body = JSONObject().apply {
            put("bandwidth", JSONObject.NULL)
            put("platform", "ios")
            put("device_id", requireSession().clientId)
            put("extra", JSONObject().apply {
                put("limitedAdTracking", 1)
                put("deviceOSVersion", "16.6")
                put("lang", "en_US")
                put("height", 1080)
                put("width", 1920)
                put("deviceId", "00000000-0000-0000-0000-000000000000")
                put("deviceModel", "iPhone10,1")
                put("deviceMake", "Apple")
                put("deviceOS", "iOS")
            })
        }.toString()

        val response = try {
            localRequest("POST", "$path?lh", body) as JSONObject
        } catch (e: ApiException) {
            if (e.statusCode != 400 && e.statusCode != 404) throw e
            DiagnosticLogger.warn(
                "WATCH",
                "PRIMARY_ENDPOINT_FALLBACK",
                "status=${e.statusCode} channel=${channel.displayName}"
            )
            localRequest(
                "POST",
                "/watch",
                JSONObject().put("path", "/guide/channels/${channel.identifier}").toString()
            ) as JSONObject
        }
        val playlist = response.optString("playlist_url")
        val token = response.optString("token")
        if (playlist.isBlank()) {
            DiagnosticLogger.warn(
                "WATCH",
                "EMPTY_PLAYLIST",
                "channel=${channel.displayName} tokenPresent=${token.isNotBlank()}"
            )
            endWatch(token)
            throw ApiException(0, "The Tablo did not return a live stream playlist.")
        }
        DiagnosticLogger.log(
            "WATCH",
            "API_START_COMPLETE",
            "channel=${channel.displayName} playlist=${DiagnosticLogger.safeEndpoint(playlist)} " +
                "tokenPresent=${token.isNotBlank()}"
        )
        return TabloWatchStream(playlist, token)
    }

    fun endWatch(token: String) {
        if (token.isBlank()) {
            DiagnosticLogger.warn("WATCH", "RELEASE_SKIPPED", "Empty session token")
            return
        }
        DiagnosticLogger.log("WATCH", "RELEASE_REQUESTED", "sessionTokenPresent=true")
        try {
            localRequest("DELETE", "/player/sessions/$token")
            DiagnosticLogger.log("WATCH", "RELEASE_COMPLETE")
        } catch (e: Exception) {
            DiagnosticLogger.error("WATCH", "RELEASE_FAILED", e)
            // Stopping remains best-effort if the Tablo is temporarily unreachable.
        }
    }

    fun validateConnection() {
        DiagnosticLogger.log("API", "VALIDATE_CONNECTION_START")
        // /ping is the only unsigned local endpoint. It confirms that the cloud-provided address
        // still points to a Tablo; the signed info call confirms that the stored access is accepted.
        requestText("GET", "${requireSession().localUrl}/ping", null, emptyMap())
        localRequest("GET", "/server/info")
        DiagnosticLogger.log("API", "VALIDATE_CONNECTION_COMPLETE")
    }

    private fun requireSession(): TabloSession = session ?: throw ApiException(401, "Sign in to your Tablo account first.")

    private fun localRequest(method: String, pathWithQuery: String, body: String? = null): Any? {
        val s = requireSession()
        val barePath = pathWithQuery.substringBefore('?')
        val date = HTTP_DATE.format(Instant.now())
        val bodyMd5 = if (body.isNullOrEmpty()) "" else md5Hex(body.toByteArray(Charsets.UTF_8))
        val payload = "$method\n$barePath\n$bodyMd5\n$date"
        val signature = hmacMd5Hex(TABLO_HASH_KEY, payload)
        val auth = "tablo:$TABLO_DEVICE_KEY:$signature"
        val headers = mutableMapOf(
            "Authorization" to auth,
            "Date" to date,
            "User-Agent" to LOCAL_AGENT,
            "Accept" to "*/*",
            "Lighthouse" to s.lighthouseToken
        )
        if (!body.isNullOrEmpty()) headers["Content-Type"] = "application/json"
        val url = s.localUrl.trimEnd('/') + pathWithQuery
        val text = requestText(method, url, body, headers)
        if (text.isBlank()) return null
        return try {
            when (text.trim().first()) {
                '{' -> JSONObject(text)
                '[' -> JSONArray(text)
                else -> text
            }
        } catch (_: Exception) {
            text
        }
    }

    private fun cloudRequest(
        method: String,
        path: String,
        body: String?,
        headers: Map<String, String> = emptyMap(),
        host: String = CLOUD_HOST
    ): JSONObject {
        val text = requestText(method, "$host$path", body, headers)
        return JSONObject(text)
    }

    private fun requestText(
        method: String,
        address: String,
        body: String?,
        headers: Map<String, String>
    ): String {
        val startedAt = System.nanoTime()
        val endpoint = DiagnosticLogger.safeEndpoint(address)
        val bodyBytes = body?.toByteArray(Charsets.UTF_8)?.size ?: 0

        DiagnosticLogger.log(
            "HTTP",
            "REQUEST",
            "method=$method $endpoint bodyBytes=$bodyBytes headerNames=${headers.keys.sorted().joinToString(",")}"
        )

        val connection = try {
            (URL(address).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = 12000
                readTimeout = 20000
                instanceFollowRedirects = true
                headers.forEach { (name, value) -> setRequestProperty(name, value) }
                if (body != null) {
                    doOutput = true
                    if (getRequestProperty("Content-Type") == null) {
                        setRequestProperty("Content-Type", "application/json")
                    }
                }
            }
        } catch (e: Exception) {
            DiagnosticLogger.error("HTTP", "CONNECTION_CREATE_FAILED", e)
            throw e
        }

        try {
            if (body != null) {
                connection.outputStream.use {
                    it.write(body.toByteArray(Charsets.UTF_8))
                }
            }

            val status = connection.responseCode
            val stream = if (status in 200..299) {
                connection.inputStream
            } else {
                connection.errorStream
            }

            val result = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000

            DiagnosticLogger.log(
                "HTTP",
                "RESPONSE",
                "method=$method $endpoint status=$status responseChars=${result.length} durationMs=$elapsedMs"
            )

            if (status !in 200..299) {
                DiagnosticLogger.warn(
                    "HTTP",
                    "HTTP_ERROR",
                    "method=$method $endpoint status=$status responseChars=${result.length}"
                )
                throw ApiException(status, result.take(500).ifBlank { "HTTP $status" })
            }

            return result
        } catch (e: Exception) {
            DiagnosticLogger.error(
                "HTTP",
                "REQUEST_FAILED",
                e
            )
            throw e
        } finally {
            connection.disconnect()
        }
    }

    private fun md5Hex(data: ByteArray): String = MessageDigest.getInstance("MD5").digest(data).toHex()

    private fun hmacMd5Hex(key: String, data: String): String {
        val mac = Mac.getInstance("HmacMD5")
        mac.init(SecretKeySpec(key.toByteArray(Charsets.UTF_8), "HmacMD5"))
        return mac.doFinal(data.toByteArray(Charsets.UTF_8)).toHex()
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    companion object {
        private const val BATCH_SIZE = 50
    }
}

class InvalidCredentialsException :
    Exception("Tablo rejected the email or password.")

class ApiException(val statusCode: Int, message: String) : Exception(message)
