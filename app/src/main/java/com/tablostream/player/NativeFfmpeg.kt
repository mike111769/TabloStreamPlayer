package com.tablostream.player

import android.view.Surface

object NativeFfmpeg {
    init {
        System.loadLibrary("tabloffmpeg")
    }

    external fun versionReport(): String
    external fun decodeTest(playlistUrl: String, maxFrames: Int): String
    external fun play(playlistUrl: String, channelName: String, surface: Surface, deinterlaceMode: Int, decoderMode: Int): String
    external fun stopPlayback()
    external fun traceEvent(event: String, ptsUs: Long, a: Long, b: Long, c: Long, detail: String)
}
