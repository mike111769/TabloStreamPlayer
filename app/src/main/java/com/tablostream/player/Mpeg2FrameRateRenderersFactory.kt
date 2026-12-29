package com.tablostream.player

import android.content.Context
import android.media.MediaCrypto
import android.media.MediaFormat
import android.os.Handler
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener

/** Renderer experiment that supplies MPEG-2 480-line streams with their nominal frame rate. */
internal class Mpeg2FrameRateRenderersFactory(context: Context) : DefaultRenderersFactory(context) {
    override fun buildVideoRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        eventHandler: Handler,
        eventListener: VideoRendererEventListener,
        allowedVideoJoiningTimeMs: Long,
        out: ArrayList<Renderer>
    ) {
        out.add(
            Mpeg2FrameRateVideoRenderer(
                context = context,
                codecAdapterFactory = getCodecAdapterFactory(),
                mediaCodecSelector = mediaCodecSelector,
                allowedJoiningTimeMs = allowedVideoJoiningTimeMs,
                enableDecoderFallback = enableDecoderFallback,
                eventHandler = eventHandler,
                eventListener = eventListener,
                maxDroppedFramesToNotify = MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY
            )
        )
    }
}

private class Mpeg2FrameRateVideoRenderer(
    context: Context,
    codecAdapterFactory: MediaCodecAdapter.Factory,
    mediaCodecSelector: MediaCodecSelector,
    allowedJoiningTimeMs: Long,
    enableDecoderFallback: Boolean,
    eventHandler: Handler,
    eventListener: VideoRendererEventListener,
    maxDroppedFramesToNotify: Int
) : MediaCodecVideoRenderer(
    context,
    codecAdapterFactory,
    mediaCodecSelector,
    allowedJoiningTimeMs,
    enableDecoderFallback,
    eventHandler,
    eventListener,
    maxDroppedFramesToNotify
) {
    override fun getMediaCodecConfiguration(
        codecInfo: MediaCodecInfo,
        format: Format,
        crypto: MediaCrypto?,
        codecOperatingRate: Float
    ): MediaCodecAdapter.Configuration {
        val configuration = super.getMediaCodecConfiguration(
            codecInfo,
            format,
            crypto,
            codecOperatingRate
        )
        val mediaFormat = configuration.mediaFormat
        val applyHint = format.sampleMimeType == MimeTypes.VIDEO_MPEG2 && format.height == 480
        if (applyHint) {
            mediaFormat.setFloat(MediaFormat.KEY_FRAME_RATE, 29.97f)
        }

        val configuredFrameRate = try {
            if (mediaFormat.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                mediaFormat.getFloat(MediaFormat.KEY_FRAME_RATE).toString()
            } else {
                "unset"
            }
        } catch (_: RuntimeException) {
            "unreadable"
        }
        DiagnosticLogger.log(
            "MEDIA3",
            "VIDEO_CODEC_CONFIGURATION",
            "decoder=${codecInfo.name} mime=${format.sampleMimeType} " +
                "streamWidth=${format.width} streamHeight=${format.height} formatFrameRate=${format.frameRate} " +
                "codecWidth=${mediaFormat.safeInt(MediaFormat.KEY_WIDTH)} " +
                "codecHeight=${mediaFormat.safeInt(MediaFormat.KEY_HEIGHT)} " +
                "frameRateHintApplied=$applyHint keyFrameRate=$configuredFrameRate"
        )
        return configuration
    }

    private fun MediaFormat.safeInt(key: String): String = try {
        if (containsKey(key)) getInteger(key).toString() else "unset"
    } catch (_: RuntimeException) {
        "unreadable"
    }
}
