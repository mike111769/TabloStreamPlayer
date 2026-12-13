package com.tablostream.player

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.math.max

object NativeAudioOutput {
    @Volatile
    private var track: AudioTrack? = null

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
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    @JvmStatic
    fun play() {
        track?.play()
    }

    @JvmStatic
    fun write(data: ByteArray, offset: Int, length: Int): Int {
        val output = track ?: return AudioTrack.ERROR_INVALID_OPERATION
        return output.write(data, offset, length, AudioTrack.WRITE_BLOCKING)
    }

    @JvmStatic
    fun playbackHeadPosition(): Int {
        return track?.playbackHeadPosition ?: 0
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

        if (output != null) {
            try {
                output.stop()
            } catch (_: IllegalStateException) {
            }
            output.release()
        }
    }
}
