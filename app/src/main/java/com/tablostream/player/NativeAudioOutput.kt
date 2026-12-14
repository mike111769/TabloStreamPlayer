package com.tablostream.player

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.AudioTimestamp
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max

object NativeAudioOutput {
    @Volatile
    private var track: AudioTrack? = null
    private val writtenBytes = AtomicLong(0)
    private val writeCalls = AtomicLong(0)
    private val writeTimeNs = AtomicLong(0)
    private val writeMaxNs = AtomicLong(0)
    private val lastLoggedUnderruns = AtomicLong(0)

    @JvmStatic
    fun create(sampleRate: Int): Boolean {
        release()

        val minimum = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_STEREO,
            AudioFormat.ENCODING_PCM_16BIT
        )

        if (minimum <= 0) return false

        val bufferSize = max(minimum * 4, sampleRate * 4 / 10)

        return try {
            val audioFormat = AudioFormat.Builder()
                .setSampleRate(sampleRate)
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .build()

            val attributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                .build()

            val output = AudioTrack.Builder()
                .setAudioAttributes(attributes)
                .setAudioFormat(audioFormat)
                .setBufferSizeInBytes(bufferSize)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()

            if (output.state != AudioTrack.STATE_INITIALIZED) {
                output.release()
                false
            } else {
                track = output
                writtenBytes.set(0)
                writeCalls.set(0)
                writeTimeNs.set(0)
                writeMaxNs.set(0)
                lastLoggedUnderruns.set(0)
                try {
                    NativeFfmpeg.traceEvent(
                        "AUDIO_TRACK_CREATED", -1L, sampleRate.toLong(),
                        output.bufferSizeInFrames.toLong(), output.audioSessionId.toLong(),
                        "AudioTrack initialized"
                    )
                } catch (_: Throwable) {
                }
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    @JvmStatic
    fun play() {
        track?.let { output ->
            output.play()
            try {
                NativeFfmpeg.traceEvent("AUDIO_TRACK_PLAY", -1L,
                    output.playState.toLong(), output.playbackHeadPosition.toLong(),
                    output.underrunCount.toLong(), "AudioTrack play invoked")
            } catch (_: Throwable) {
            }
        }
    }

    @JvmStatic
    fun write(data: ByteArray, offset: Int, length: Int): Int {
        val output = track ?: return AudioTrack.ERROR_INVALID_OPERATION
        val started = System.nanoTime()
        val result = output.write(data, offset, length, AudioTrack.WRITE_BLOCKING)
        val elapsed = System.nanoTime() - started
        if (result > 0) writtenBytes.addAndGet(result.toLong())
        writeCalls.incrementAndGet()
        writeTimeNs.addAndGet(elapsed)
        while (true) {
            val previous = writeMaxNs.get()
            if (elapsed <= previous || writeMaxNs.compareAndSet(previous, elapsed)) break
        }
        val head = output.playbackHeadPosition.toLong() and 0xffffffffL
        val queuedFrames = (writtenBytes.get() / 4L - head).coerceAtLeast(0L)
        try {
            NativeFfmpeg.traceEvent(
                "AUDIO_WRITE", -1L, result.toLong(), elapsed, queuedFrames,
                "head_frames=$head underruns=${output.underrunCount}"
            )
        } catch (_: Throwable) {
            // Diagnostics must never interrupt the audio write path.
        }
        return result
    }

    @JvmStatic
    fun playbackHeadPosition(): Int {
        return track?.playbackHeadPosition ?: 0
    }

    @JvmStatic
    fun diagnostics(): String {
        val output = track ?: return "track=missing"
        val head = output.playbackHeadPosition.toLong() and 0xffffffffL
        val written = writtenBytes.get() / 4L
        val queued = (written - head).coerceAtLeast(0L)
        val timestamp = AudioTimestamp()
        val hasTimestamp = output.getTimestamp(timestamp)
        val underruns = output.underrunCount.toLong()
        val previousUnderruns = lastLoggedUnderruns.getAndSet(underruns)
        if (underruns > previousUnderruns) {
            try {
                NativeFfmpeg.traceEvent(
                    "AUDIO_TRACK_UNDERRUN", -1L, underruns,
                    underruns - previousUnderruns, queued,
                    "AudioTrack underrun counter increased"
                )
            } catch (_: Throwable) {
            }
        }
        val calls = writeCalls.get()
        val averageWriteMs = if (calls > 0) writeTimeNs.get() / 1e6 / calls else 0.0
        val maxWriteMs = writeMaxNs.get() / 1e6
        return "head_frames=$head written_frames=$written queued_frames=$queued " +
            "buffer_frames=${output.bufferSizeInFrames} underruns=${output.underrunCount} " +
            "play_state=${output.playState} timestamp_valid=${if (hasTimestamp) 1 else 0} " +
            "timestamp_frame=${if (hasTimestamp) timestamp.framePosition else -1L} " +
            "timestamp_ns=${if (hasTimestamp) timestamp.nanoTime else 0L} " +
            "write_calls=$calls write_avg_ms=${String.format(java.util.Locale.US, "%.3f", averageWriteMs)} " +
            "write_max_ms=${String.format(java.util.Locale.US, "%.3f", maxWriteMs)}".also {
                try {
                    NativeFfmpeg.traceEvent(
                        "AUDIO_STATE", -1L, head, queued, underruns,
                        "written_frames=$written timestamp_valid=$hasTimestamp " +
                            "timestamp_frame=${if (hasTimestamp) timestamp.framePosition else -1L} " +
                            "timestamp_ns=${if (hasTimestamp) timestamp.nanoTime else 0L} " +
                            "play_state=${output.playState} buffer_frames=${output.bufferSizeInFrames}"
                    )
                } catch (_: Throwable) {
                    // Diagnostics must never interfere with playback.
                }
            }
    }
    @JvmStatic
    fun stop() {
        val output = track ?: return
        try {
            output.pause()
            output.flush()
        } catch (_: IllegalStateException) {
        }
    }

    @JvmStatic
    fun release() {
        val output = track
        track = null
        writtenBytes.set(0)

        if (output != null) {
            try {
                output.stop()
            } catch (_: IllegalStateException) {
            }
            output.release()
        }
    }
}
