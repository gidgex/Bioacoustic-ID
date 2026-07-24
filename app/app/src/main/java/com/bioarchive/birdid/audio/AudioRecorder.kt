package com.bioarchive.birdid.audio

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlin.concurrent.thread

/**
 * Streams 3 s (144_000-sample) windows of 48 kHz mono float PCM from the mic.
 * Uses an overlapping ring buffer: a new window is emitted every 1.5 s, so the
 * caller sees results faster than the 3 s window length.
 */
class AudioRecorder(private val context: Context) {

    fun hasPermission(): Boolean = ContextCompat.checkSelfPermission(
        context, Manifest.permission.RECORD_AUDIO
    ) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    fun windows(): Flow<FloatArray> = callbackFlow {
        val sampleRate = 48_000
        val channelMask = AudioFormat.CHANNEL_IN_MONO
        val format = AudioFormat.ENCODING_PCM_16BIT

        val minBuf = AudioRecord.getMinBufferSize(sampleRate, channelMask, format)
        if (minBuf <= 0) {
            close(IllegalStateException("AudioRecord.getMinBufferSize returned $minBuf"))
            return@callbackFlow
        }
        val bufferBytes = maxOf(minBuf, sampleRate * 2) // ~1 s of audio
        val record = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            sampleRate, channelMask, format, bufferBytes
        )
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            close(IllegalStateException("AudioRecord failed to initialise (state=${record.state})"))
            return@callbackFlow
        }

        val windowSamples = 144_000
        val hopSamples = 72_000
        val ring = FloatArray(windowSamples)
        var written = 0
        var sinceLast = 0

        val pcm16 = ShortArray(4_096)

        try {
            record.startRecording()
        } catch (t: Throwable) {
            record.release()
            close(t)
            return@callbackFlow
        }

        val worker = thread(start = true, name = "AudioRecorder") {
            try {
                while (!Thread.currentThread().isInterrupted) {
                    val n = record.read(pcm16, 0, pcm16.size)
                    if (n < 0) {
                        // Surface real read errors (e.g. ERROR_INVALID_OPERATION = -3).
                        close(IllegalStateException("AudioRecord.read returned $n"))
                        break
                    }
                    if (n == 0) continue
                    for (i in 0 until n) {
                        val f = pcm16[i] / 32_768f
                        // Shift ring buffer by one and append: O(N) per sample is
                        // simple and fine at 48 kHz on any phone made this decade.
                        if (written >= windowSamples) {
                            System.arraycopy(ring, 1, ring, 0, windowSamples - 1)
                            ring[windowSamples - 1] = f
                        } else {
                            ring[written] = f
                            written++
                        }
                        sinceLast++
                        if (written >= windowSamples && sinceLast >= hopSamples) {
                            sinceLast = 0
                            // Snapshot the window.
                            trySend(ring.copyOf())
                        }
                    }
                }
            } catch (_: InterruptedException) {
                // graceful stop
            } catch (t: Throwable) {
                // Route any other failure into the flow so the ViewModel can show it.
                close(t)
            } finally {
                try { record.stop() } catch (_: Throwable) {}
                record.release()
            }
        }

        awaitClose {
            worker.interrupt()
        }
    }
}
