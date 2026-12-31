package app.backseat.remote

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import android.util.Log
import app.backseat.protocol.SoundFormat

/**
 * The car's sound on the media stream: the volume keys set it, and the ringer's silent mode does not
 * touch it. It asks for no audio focus, so other apps' music goes on beside it. During a phone call it
 * is quiet, the beep too.
 *
 * While it runs it keeps the processor and Wi-Fi awake, for a locked phone. The app must hold a
 * foreground service meanwhile, or Android stops it soon after the app is left.
 */
class AndroidSoundOutput(context: Context) : SoundOutput {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val wakeLock = context.getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "backseat:sound").apply { setReferenceCounted(false) }

    // Up to Android 13 the only Wi-Fi lock mode that holds with the screen off. From Android 14 on none does:
    // the system makes it FULL_LOW_LATENCY, and with the phone locked pieces may come in bursts.
    @Suppress("DEPRECATION")
    private val wifiLock = context.getSystemService(WifiManager::class.java)
        .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "backseat:sound").apply { setReferenceCounted(false) }

    private var track: AudioTrack? = null

    /** Samples handed to [track] so far. */
    private var written = 0L

    /** How many of them were played when last looked at. */
    private var played = 0L
    private var progress = Progress()
    private val beep = beepSamples()

    override val muted get() = audio.getStreamVolume(AudioManager.STREAM_MUSIC) == 0

    override fun start() {
        wakeLock.acquire()
        wifiLock.acquire()
        progress = Progress()
    }

    override fun play(chunk: ByteArray): Boolean {
        val track = playing() ?: return false
        when (paceFor(waitingMs(track))) {
            Pace.Skip -> {
                if (!progress.recent) release() // full and standing still: the next piece makes a new one
                return progress.recent
            }
            Pace.AfterCushion -> write(track, silence(maxOf(CUSHION_MS, START_MS - SoundFormat.CHUNK_MS)))
            Pace.Play -> Unit
        }
        write(track, samplesOf(chunk))
        return progress.recent
    }

    override fun beep() {
        val track = playing() ?: return
        write(track, beep)
        val missing = START_MS - waitingMs(track)
        if (missing > 0) write(track, silence(missing))
    }

    override fun stop() {
        release()
        wifiLock.release()
        wakeLock.release()
    }

    private fun silence(ms: Int) = ShortArray(samplesIn(ms))

    private fun waitingMs(track: AudioTrack): Int {
        val head = track.playbackHeadPosition.toLong() and 0xFFFF_FFFFL // it counts as an unsigned int
        if (head != played) {
            played = head
            progress.moved()
        }
        return ((written - played) * 1_000 / SoundFormat.SAMPLE_RATE).toInt()
    }

    /** The track, made anew after [write] gave it up; null during a call, and when Android gives none. */
    private fun playing(): AudioTrack? {
        if (audio.mode == AudioManager.MODE_IN_CALL || audio.mode == AudioManager.MODE_IN_COMMUNICATION) {
            release() // nothing of it is left to be heard after the call
            return null
        }
        track?.let { return it }
        return try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(SoundFormat.SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build(),
                )
                .setBufferSizeInBytes(samplesIn(BUFFER_MS) * 2)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
                .also {
                    if (Build.VERSION.SDK_INT >= 31) {
                        it.startThresholdInFrames = samplesIn(START_MS)
                    } else {
                        it.bufferSizeInFrames = samplesIn(BUFFER_MS) // never more than asked for: it plays only once full
                    }
                    it.play()
                    written = 0
                    played = 0
                    track = it
                }
        } catch (e: Exception) {
            Log.w(TAG, "sound: no track", e)
            null
        }
    }

    /** Never waits: what does not fit is dropped. A track that broke is given up, and the next piece makes a new one. */
    private fun write(track: AudioTrack, samples: ShortArray) {
        val count = track.write(samples, 0, samples.size, AudioTrack.WRITE_NON_BLOCKING)
        if (count >= 0) {
            written += count
        } else {
            Log.w(TAG, "sound: write failed: $count")
            release()
        }
    }

    private fun release() {
        track?.release()
        track = null
    }

    private companion object {
        const val TAG = "Backseat"

        /**
         * A track plays, at first and after each gap, only once this much is in it. Before Android 12 that
         * is always its whole buffer, so there the buffer is small: longer than a beep, and no longer.
         */
        val START_MS = if (Build.VERSION.SDK_INT >= 31) CUSHION_MS else 480

        /** On Android 12+ above the most that may wait, with room for a beep. */
        val BUFFER_MS = if (Build.VERSION.SDK_INT >= 31) MOST_WAITING_MS * 2 else START_MS

        fun samplesIn(ms: Int) = ms * SoundFormat.SAMPLE_RATE / 1_000
    }
}
