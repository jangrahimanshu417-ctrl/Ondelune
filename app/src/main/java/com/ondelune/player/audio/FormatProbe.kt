package com.ondelune.player.audio

import android.content.Context
import android.media.AudioFormat
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri

/** Reads the real sample rate, bit depth and codec of a file. */
object FormatProbe {

    fun probe(context: Context, uri: Uri): TrackFormat {
        var mime: String? = null
        var rate: Int? = null
        var channels: Int? = null
        var bits: Int? = null
        var bitrate: Int? = null

        runCatching {
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(context, uri, null)
                var found = false
                for (i in 0 until extractor.trackCount) {
                    if (found) break
                    val f = extractor.getTrackFormat(i)
                    val m = f.getString(MediaFormat.KEY_MIME)
                    if (m != null && m.startsWith("audio/")) {
                        found = true
                        mime = m
                        if (f.containsKey(MediaFormat.KEY_SAMPLE_RATE)) rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        if (f.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        if (f.containsKey("bits-per-sample")) bits = f.getInteger("bits-per-sample").takeIf { it > 0 } // 2.15.0: 0 means unknown
                        // 2.15.0: the real bits-per-sample wins; the PCM encoding only fills a gap, and FLOAT (a decoder-side
                        // output format, not the file's depth) never turns into a false "32-bit".
                        if (bits == null && f.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            bits = when (f.getInteger(MediaFormat.KEY_PCM_ENCODING)) {
                                AudioFormat.ENCODING_PCM_8BIT -> 8
                                AudioFormat.ENCODING_PCM_16BIT -> 16
                                AudioFormat.ENCODING_PCM_24BIT_PACKED -> 24
                                AudioFormat.ENCODING_PCM_32BIT -> 32
                                else -> null
                            }
                        }
                    }
                }
            } finally {
                extractor.release()
            }
        }

        runCatching {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, uri)
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITS_PER_SAMPLE)
                    ?.toIntOrNull()?.let { if (it > 0) bits = it }
                if (rate == null) {
                    rate = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_SAMPLERATE)?.toIntOrNull()
                }
                bitrate = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toIntOrNull()
                if (mime == null) mime = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)
            } finally {
                retriever.release()
            }
        }

        return TrackFormat(mime, rate, bits, channels, bitrate)
    }
}
