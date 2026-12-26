package com.tablostream.player

import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

interface GuideCacheStorage {
    fun read(): String?
    fun write(payload: String): Boolean
    fun clear(): Boolean
}

data class GuideCacheIdentity(val email: String, val profileId: String, val serverId: String) {
    fun fingerprint(): String {
        require(email.isNotBlank() && profileId.isNotBlank() && serverId.isNotBlank()) {
            "Guide cache identity is incomplete."
        }
        val normalized = listOf(
            email.trim().lowercase(Locale.ROOT),
            profileId.trim(),
            serverId.trim()
        ).joinToString("") { it.length.toString() + ":" + it }
        val digest = MessageDigest.getInstance("SHA-256").digest(normalized.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 0xff) }
    }
}

data class GuideCacheChannel(
    val identifier: String,
    val major: Int,
    val minor: Int,
    val callSign: String,
    val network: String
)

enum class GuideCacheState { INVALID, FRESH, STALE }

data class GuideCacheRead(
    val channels: List<GuideCacheChannel>,
    val state: GuideCacheState,
    val savedAtMs: Long
)

class GuideCacheStore(private val storage: GuideCacheStorage) {
    fun save(identity: GuideCacheIdentity, channels: List<GuideCacheChannel>, savedAtMs: Long) {
        require(savedAtMs > 0L) { "Guide cache timestamp must be positive." }
        require(channels.isNotEmpty()) { "Cannot cache an empty OTA guide." }
        require(channels.size <= MAX_CHANNELS) { "OTA guide has too many channels." }
        require(channels.all { it.identifier.isNotBlank() && it.callSign.isNotBlank() }) {
            "Cannot cache a channel without an identifier or call sign."
        }
        require(channels.map { it.identifier }.distinct().size == channels.size) {
            "Cannot cache duplicate channel identifiers."
        }
        val fields = ArrayList<String>(5 + channels.size * 5)
        fields += MAGIC
        fields += SCHEMA_VERSION.toString()
        fields += savedAtMs.toString()
        fields += identity.fingerprint()
        fields += channels.size.toString()
        channels.forEach {
            fields += it.identifier
            fields += it.major.toString()
            fields += it.minor.toString()
            fields += it.callSign
            fields += it.network
        }
        val payload = buildString {
            fields.forEach { field -> append(field.length).append(':').append(field) }
        }
        check(storage.write(payload)) { "Could not persist the OTA guide cache." }
    }

    fun read(identity: GuideCacheIdentity, nowMs: Long): GuideCacheRead {
        val payload = storage.read()
            ?: return GuideCacheRead(emptyList(), GuideCacheState.INVALID, 0L)
        val decoded = try {
            decode(payload)
        } catch (_: RuntimeException) {
            storage.clear()
            return GuideCacheRead(emptyList(), GuideCacheState.INVALID, 0L)
        }
        val currentFingerprint = try {
            identity.fingerprint()
        } catch (_: IllegalArgumentException) {
            storage.clear()
            return GuideCacheRead(emptyList(), GuideCacheState.INVALID, decoded.savedAtMs)
        }
        val state = when {
            decoded.schemaVersion != SCHEMA_VERSION -> GuideCacheState.INVALID
            decoded.savedAtMs <= 0L || decoded.savedAtMs > nowMs -> GuideCacheState.INVALID
            nowMs - decoded.savedAtMs > RETENTION_MS -> GuideCacheState.INVALID
            decoded.accountFingerprint != currentFingerprint -> GuideCacheState.INVALID
            decoded.channels.isEmpty() -> GuideCacheState.INVALID
            nowMs - decoded.savedAtMs >= REFRESH_AFTER_MS -> GuideCacheState.STALE
            else -> GuideCacheState.FRESH
        }
        if (state == GuideCacheState.INVALID) {
            storage.clear()
            return GuideCacheRead(emptyList(), state, decoded.savedAtMs)
        }
        return GuideCacheRead(decoded.channels, state, decoded.savedAtMs)
    }

    fun shouldRefresh(cache: GuideCacheRead): Boolean = cache.state != GuideCacheState.FRESH

    private fun decode(payload: String): Decoded {
        val cursor = FieldCursor(payload)
        require(cursor.read() == MAGIC) { "Invalid guide cache signature." }
        val schemaVersion = cursor.read().toIntOrNull()
            ?: throw IllegalArgumentException("Invalid guide cache schema.")
        val savedAtMs = cursor.read().toLongOrNull()
            ?: throw IllegalArgumentException("Invalid guide cache timestamp.")
        val accountFingerprint = cursor.read()
        val count = cursor.read().toIntOrNull()
            ?: throw IllegalArgumentException("Invalid guide cache channel count.")
        require(count in 1..MAX_CHANNELS) { "Invalid guide cache channel count." }
        val channels = ArrayList<GuideCacheChannel>(count)
        repeat(count) {
            val identifier = cursor.read()
            val major = cursor.read().toIntOrNull()
                ?: throw IllegalArgumentException("Invalid channel major number.")
            val minor = cursor.read().toIntOrNull()
                ?: throw IllegalArgumentException("Invalid channel minor number.")
            val callSign = cursor.read()
            val network = cursor.read()
            require(identifier.isNotBlank() && callSign.isNotBlank()) {
                "Invalid guide cache channel identity."
            }
            channels += GuideCacheChannel(identifier, major, minor, callSign, network)
        }
        require(cursor.isAtEnd()) { "Guide cache contains trailing data." }
        require(channels.map { it.identifier }.distinct().size == channels.size) {
            "Guide cache contains duplicate channel identifiers."
        }
        return Decoded(schemaVersion, savedAtMs, accountFingerprint, channels)
    }

    private data class Decoded(
        val schemaVersion: Int,
        val savedAtMs: Long,
        val accountFingerprint: String,
        val channels: List<GuideCacheChannel>
    )

    private class FieldCursor(private val input: String) {
        private var offset = 0
        fun read(): String {
            val separator = input.indexOf(':', offset)
            require(separator > offset) { "Guide cache field length is missing." }
            val length = input.substring(offset, separator).toIntOrNull()
                ?: throw IllegalArgumentException("Guide cache field length is invalid.")
            require(length >= 0) { "Guide cache field length is negative." }
            val start = separator + 1
            require(length <= input.length - start) { "Guide cache field is truncated." }
            offset = start + length
            return input.substring(start, offset)
        }
        fun isAtEnd(): Boolean = offset == input.length
    }

    companion object {
        const val SCHEMA_VERSION = 1
        const val REFRESH_AFTER_MS = 24L * 60L * 60L * 1000L
        const val RETENTION_MS = 7L * REFRESH_AFTER_MS
        private const val MAGIC = "TABLO_OTA_GUIDE"
        private const val MAX_CHANNELS = 10000
    }
}

class GuideRefreshGuard {
    private val active = AtomicBoolean(false)
    fun tryStart(): Boolean = active.compareAndSet(false, true)
    fun finish() {
        active.set(false)
    }
    fun isActive(): Boolean = active.get()
}
