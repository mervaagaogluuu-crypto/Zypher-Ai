package studio.zypher.rendernode

import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.tanh

/** Original, locally synthesized ZAIpher sonic ident. No recording or network access. */
internal class ZypherIntroAudio {
    private val started = AtomicBoolean(false)
    private val stopped = AtomicBoolean(false)
    private val activeTrack = AtomicReference<AudioTrack?>(null)

    fun start() {
        if (!started.compareAndSet(false, true) || stopped.get()) return
        Thread({
            try {
                val pcm = compose()
                if (stopped.get()) return@Thread
                val track = AudioTrack(
                    AudioManager.STREAM_MUSIC, SAMPLE_RATE,
                    AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT,
                    pcm.size * 2, AudioTrack.MODE_STATIC
                )
                if (track.state != AudioTrack.STATE_INITIALIZED || stopped.get()) {
                    track.release()
                    return@Thread
                }
                activeTrack.set(track)
                track.setVolume(0.62f)
                val written = track.write(pcm, 0, pcm.size)
                if (written <= 0 || stopped.get()) {
                    activeTrack.compareAndSet(track, null)
                    track.release()
                    return@Thread
                }
                track.play()
                while (!stopped.get() && track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    Thread.sleep(40L)
                }
                activeTrack.compareAndSet(track, null)
                runCatching { track.release() }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                activeTrack.getAndSet(null)?.let { runCatching { it.release() } }
            } catch (_: Throwable) {
                activeTrack.getAndSet(null)?.let { runCatching { it.release() } }
            }
        }, "ZAIpher-Sonic-Ident").apply { isDaemon = true }.start()
    }

    fun stop() {
        if (!stopped.compareAndSet(false, true)) return
        activeTrack.getAndSet(null)?.let { audio ->
            runCatching { audio.pause() }
            runCatching { audio.flush() }
            runCatching { audio.stop() }
            runCatching { audio.release() }
        }
    }

    private fun compose(): ShortArray {
        val count = (SAMPLE_RATE * DURATION_SECONDS).toInt()
        val output = ShortArray(count)
        val chords = arrayOf(
            doubleArrayOf(146.83, 174.61, 220.00),
            doubleArrayOf(116.54, 146.83, 174.61),
            doubleArrayOf(174.61, 220.00, 261.63),
            doubleArrayOf(130.81, 164.81, 196.00)
        )
        val arp = doubleArrayOf(587.33, 698.46, 880.00, 1046.50, 880.00, 698.46, 1174.66, 1396.91)
        val twoPi = 2.0 * PI
        for (index in 0 until count) {
            val time = index.toDouble() / SAMPLE_RATE
            val chordIndex = (time / 1.3).toInt().coerceIn(0, chords.lastIndex)
            val chordPhase = (time % 1.3) / 1.3
            val padEnvelope = minOf(1.0, chordPhase / 0.22, (1.0 - chordPhase) / 0.28).coerceAtLeast(0.0)
            var sample = 0.0
            for (note in chords[chordIndex]) {
                sample += sin(twoPi * note * time) * 0.105
                sample += sin(twoPi * note * 2.002 * time) * 0.018
            }
            sample *= padEnvelope
            val bassEnvelope = kotlin.math.exp(-((time % 1.3) * 2.8))
            sample += sin(twoPi * (55.0 + 8.0 * sin(time * 1.2)) * time) * 0.13 * bassEnvelope
            if (time in 0.55..4.85) {
                val beat = ((time - 0.55) / 0.205).toInt()
                val local = ((time - 0.55) % 0.205) / 0.205
                val noteEnvelope = exp(-local * 5.2) * minOf(1.0, (time - 0.55) / 0.12)
                val frequency = arp[beat % arp.size]
                sample += sin(twoPi * frequency * time) * 0.115 * noteEnvelope
                sample += sin(twoPi * frequency * 2.01 * time) * 0.025 * noteEnvelope
            }
            if (time in 1.45..4.35) {
                val rise = (time - 1.45) / 2.9
                val frequency = 180.0 + 520.0 * rise * rise
                val envelope = sin(PI * rise).coerceAtLeast(0.0)
                sample += sin(twoPi * frequency * time) * 0.045 * envelope
            }
            if (time >= 4.18) {
                val impactTime = time - 4.18
                sample += sin(twoPi * (92.0 - 30.0 * minOf(1.0, impactTime * 2.0)) * time) *
                    0.19 * exp(-impactTime * 4.0)
                val bellEnvelope = exp(-impactTime * 2.7)
                sample += sin(twoPi * 1318.51 * time) * 0.085 * bellEnvelope
                sample += sin(twoPi * 1760.0 * time) * 0.035 * bellEnvelope
            }
            val fadeIn = minOf(1.0, time / 0.22)
            val fadeOut = minOf(1.0, (DURATION_SECONDS - time) / 0.42).coerceAtLeast(0.0)
            val limited = tanh(sample * 1.45) * fadeIn * fadeOut
            output[index] = (limited * Short.MAX_VALUE).toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return output
    }

    private companion object {
        const val SAMPLE_RATE = 44_100
        const val DURATION_SECONDS = 5.2
    }
}
