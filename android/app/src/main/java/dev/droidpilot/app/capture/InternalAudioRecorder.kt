package dev.droidpilot.app.capture

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import androidx.core.content.ContextCompat
import dev.droidpilot.app.security.PausedByUserException
import dev.droidpilot.app.security.SafetyGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

data class AudioCaptureResult(
    val wavBytes: ByteArray,
    val durationSec: Int,
    val source: String,
    val sampleRate: Int,
    val channels: Int,
    val drmOrOptOutWarning: Boolean,
)

class AudioBlockedException(message: String) : IllegalStateException(message)

object InternalAudioRecorder {
    private const val SAMPLE_RATE = 44100
    private const val CHANNELS = 1
    private const val BITS_PER_SAMPLE = 16

    fun buildWavHeader(
        pcmDataLength: Int,
        sampleRate: Int = SAMPLE_RATE,
        channels: Int = CHANNELS,
        bitsPerSample: Int = BITS_PER_SAMPLE,
    ): ByteArray {
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val blockAlign = channels * bitsPerSample / 8
        val totalDataLen = pcmDataLength + 36

        val buf = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("RIFF".toByteArray(Charsets.US_ASCII))
        buf.putInt(totalDataLen)
        buf.put("WAVE".toByteArray(Charsets.US_ASCII))
        buf.put("fmt ".toByteArray(Charsets.US_ASCII))
        buf.putInt(16) // PCM chunk size
        buf.putShort(1.toShort()) // PCM format = 1
        buf.putShort(channels.toShort())
        buf.putInt(sampleRate)
        buf.putInt(byteRate)
        buf.putShort(blockAlign.toShort())
        buf.putShort(bitsPerSample.toShort())
        buf.put("data".toByteArray(Charsets.US_ASCII))
        buf.putInt(pcmDataLength)
        return buf.array()
    }

    fun isAudioBufferSilent(pcmBytes: ByteArray): Boolean {
        if (pcmBytes.size < 2) return true
        val buf = ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
        var maxAmp = 0
        while (buf.remaining() >= 2) {
            val sample = abs(buf.short.toInt())
            if (sample > maxAmp) maxAmp = sample
            if (maxAmp > 16) return false
        }
        return true
    }

    @SuppressLint("MissingPermission")
    suspend fun recordWav(
        context: Context,
        durationSec: Int,
        source: String,
        isPaused: () -> Boolean = { SafetyGate.isPaused.value },
    ): AudioCaptureResult = withContext(Dispatchers.IO) {
        if (isPaused()) throw PausedByUserException()
        val clampedDuration = durationSec.coerceIn(1, 60)
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            throw AudioBlockedException("RECORD_AUDIO permission is required for audio recording.")
        }

        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(4096)

        val record: AudioRecord = if (source == "internal") {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                throw MediaProjectionRequiredException("Internal audio capture requires Android 10 (API 29+).")
            }
            val proj = ScreenCaptureManager.getActiveProjection()
                ?: throw MediaProjectionRequiredException("Internal audio capture requires an active MediaProjection grant.")

            val config = AudioPlaybackCaptureConfiguration.Builder(proj)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()

            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .build()

            try {
                AudioRecord.Builder()
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(minBuf * 2)
                    .setAudioPlaybackCaptureConfig(config)
                    .build()
            } catch (se: SecurityException) {
                ScreenCaptureManager.releaseProjection()
                throw MediaProjectionRequiredException("MediaProjection expired or audio capture denied; please re-grant Screen Capture.")
            } catch (t: Throwable) {
                throw AudioBlockedException("Unable to start AudioPlaybackCapture: ${t.message}")
            }
        } else {
            try {
                AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf * 2,
                )
            } catch (t: Throwable) {
                throw AudioBlockedException("Unable to initialize microphone AudioRecord: ${t.message}")
            }
        }

        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            throw AudioBlockedException("Unable to initialize AudioRecord for source=$source.")
        }

        val targetPcmBytes = SAMPLE_RATE * CHANNELS * (BITS_PER_SAMPLE / 8) * clampedDuration
        val pcmStream = ByteArrayOutputStream(targetPcmBytes)
        val chunk = ByteArray(minBuf)

        try {
            record.startRecording()
            val deadlineNs = System.nanoTime() + clampedDuration * 1_000_000_000L + 500_000_000L
            while (
                currentCoroutineContext().isActive &&
                pcmStream.size() < targetPcmBytes &&
                System.nanoTime() < deadlineNs
            ) {
                if (isPaused()) throw PausedByUserException()
                val toRead = minOf(chunk.size, targetPcmBytes - pcmStream.size())
                val read = record.read(chunk, 0, toRead)
                if (read > 0) {
                    pcmStream.write(chunk, 0, read)
                } else if (read == 0) {
                    delay(5)
                } else {
                    break
                }
            }
        } finally {
            runCatching { record.stop() }
            record.release()
        }

        val pcmBytes = pcmStream.toByteArray()
        val header = buildWavHeader(pcmBytes.size)
        val wavOut = ByteArray(header.size + pcmBytes.size)
        System.arraycopy(header, 0, wavOut, 0, header.size)
        System.arraycopy(pcmBytes, 0, wavOut, header.size, pcmBytes.size)

        AudioCaptureResult(
            wavBytes = wavOut,
            durationSec = clampedDuration,
            source = source,
            sampleRate = SAMPLE_RATE,
            channels = CHANNELS,
            drmOrOptOutWarning = source == "internal" && isAudioBufferSilent(pcmBytes),
        )
    }
}
