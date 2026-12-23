package com.privateplanner

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

class ReminderSoundTest {
    @Test fun compressedChimesDecodeToTheOriginalAudioOnAndroid() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        // SHA-256 of the original mono, 11,025 Hz, signed 16-bit little-endian samples.
        for ((resource, expected) in listOf(
            R.raw.reminder_start to "b33bc8f285eb1e45275d9a0229c3f24d65d87baa60dba55e6cdd43b01b6cd5ca",
            R.raw.reminder_upcoming to "7f60a8609e3014a1e0462480e21d917c2c620acf998636fad469a1a68b264d5b"
        )) {
            val extractor = MediaExtractor()
            try {
                context.resources.openRawResourceFd(resource).use {
                    extractor.setDataSource(it.fileDescriptor, it.startOffset, it.length)
                }
                extractor.selectTrack(0)
                val format = extractor.getTrackFormat(0)
                val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
                try {
                    codec.configure(format, null, null, 0)
                    codec.start()
                    val digest = MessageDigest.getInstance("SHA-256")
                    val info = MediaCodec.BufferInfo()
                    val deadline = SystemClock.uptimeMillis() + 5_000
                    var inputEnded = false
                    while (true) {
                        assertTrue("FLAC decoding did not finish", SystemClock.uptimeMillis() < deadline)
                        if (!inputEnded) {
                            val input = codec.dequeueInputBuffer(10_000)
                            if (input >= 0) {
                                val size = extractor.readSampleData(codec.getInputBuffer(input)!!, 0)
                                inputEnded = size < 0
                                codec.queueInputBuffer(input, 0, size.coerceAtLeast(0),
                                    if (inputEnded) 0 else extractor.sampleTime,
                                    if (inputEnded) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                                if (!inputEnded) extractor.advance()
                            }
                        }
                        val output = codec.dequeueOutputBuffer(info, 10_000)
                        if (output >= 0) {
                            if (info.size > 0) {
                                val samples = codec.getOutputBuffer(output)!!
                                samples.position(info.offset)
                                samples.limit(info.offset + info.size)
                                digest.update(samples)
                            }
                            codec.releaseOutputBuffer(output, false)
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                        }
                    }
                    assertEquals(11_025, codec.outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE))
                    assertEquals(1, codec.outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
                    assertEquals(expected, digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) })
                } finally {
                    codec.release()
                }
            } finally {
                extractor.release()
            }
        }
    }
}
