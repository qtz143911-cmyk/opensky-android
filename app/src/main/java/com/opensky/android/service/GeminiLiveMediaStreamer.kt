package com.opensky.android.service

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Streams 16 kHz mono 16-bit PCM microphone audio and ~1 fps JPEG screen frames
 * into GeminiLiveClient (matching Opensky desktop's live conversation loop).
 */
class GeminiLiveMediaStreamer(
    private val onAudioChunk: (String) -> Unit,
    private val onScreenFrame: (String) -> Unit,
    private val onError: (String) -> Unit,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var audioJob: Job? = null
    private var screenJob: Job? = null
    private var audioRecord: AudioRecord? = null

    @SuppressLint("MissingPermission")
    fun start(frameIntervalMs: Long = 1000L): Boolean {
        stop()

        val sampleRate = 16000
        val minBuffer = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuffer <= 0) {
            onError("Microphone buffer unavailable on this device.")
            return false
        }

        val bufferSize = maxOf(minBuffer, sampleRate / 5 * 2) // ~200 ms chunk
        val recorder = runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSize,
            )
        }.getOrElse {
            onError("Couldn't open microphone: ${it.message}")
            return false
        }

        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            onError("Microphone permission is required for Gemini Live.")
            return false
        }

        audioRecord = recorder
        recorder.startRecording()

        audioJob = scope.launch {
            val chunk = ByteArray(3200) // 100 ms @ 16kHz 16-bit mono
            while (isActive) {
                val read = recorder.read(chunk, 0, chunk.size)
                if (read > 0) {
                    val encoded = Base64.encodeToString(chunk, 0, read, Base64.NO_WRAP)
                    onAudioChunk(encoded)
                }
            }
        }

        screenJob = scope.launch {
            while (isActive) {
                val shot = OpenskyAccessibilityService.instance?.captureJpegBase64(maxWidth = 768, quality = 68)
                if (!shot.isNullOrBlank()) {
                    onScreenFrame(shot)
                }
                delay(frameIntervalMs)
            }
        }

        return true
    }

    fun stop() {
        audioJob?.cancel()
        audioJob = null
        screenJob?.cancel()
        screenJob = null
        audioRecord?.let { rec ->
            runCatching {
                if (rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    rec.stop()
                }
            }
            runCatching { rec.release() }
        }
        audioRecord = null
    }
}
