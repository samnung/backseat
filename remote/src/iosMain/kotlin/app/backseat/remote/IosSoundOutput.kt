@file:OptIn(ExperimentalForeignApi::class)

package app.backseat.remote

import app.backseat.protocol.SoundFormat
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.get
import kotlinx.cinterop.set
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import platform.AVFAudio.AVAudioEngine
import platform.AVFAudio.AVAudioFormat
import platform.AVFAudio.AVAudioPCMBuffer
import platform.AVFAudio.AVAudioPlayerNode
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionCategoryOptionMixWithOthers
import platform.AVFAudio.AVAudioSessionCategoryPlayback
import platform.AVFAudio.AVAudioSessionInterruptionNotification
import platform.AVFAudio.AVAudioSessionInterruptionTypeBegan
import platform.AVFAudio.AVAudioSessionInterruptionTypeKey
import platform.AVFAudio.setActive
import platform.Foundation.NSNotification
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSNumber
import platform.Foundation.NSOperationQueue
import platform.UIKit.UIApplicationDidBecomeActiveNotification
import platform.darwin.NSObjectProtocol
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * The car's sound through an [AVAudioEngine]. Category "playback": it plays with the ringer switched to
 * silent and, with the app's `audio` background mode, with the phone locked; mixing with other apps'
 * sound leaves their music alone. The engine runs from [start] to [stop] also while there is nothing to
 * play: that is what keeps the app alive in the background to look for a lost player, and to beep.
 *
 * A phone call interrupts it. It goes on when iOS says the call is over, or when the app comes back to
 * the front, because iOS does not promise to say so. An engine that stopped by itself (headphones
 * unplugged, say) is started again with the next piece or beep.
 */
internal class IosSoundOutput : SoundOutput {
    private val session = AVAudioSession.sharedInstance()
    private val format = AVAudioFormat(standardFormatWithSampleRate = SoundFormat.SAMPLE_RATE.toDouble(), channels = 1u)
    private var engine: AVAudioEngine? = null
    private var player: AVAudioPlayerNode? = null
    private val observers = mutableListOf<NSObjectProtocol>()

    /** Samples handed to [player] and not yet played. */
    private var waiting = 0

    /** Counts the players, so the last word of an earlier one changes nothing. */
    private var generation = 0
    private val beep = beepSamples()

    /** When [open] last ran: pieces come 25 times a second, and an engine that does not start is not tried with each. */
    private var triedAt: TimeSource.Monotonic.ValueTimeMark? = null

    private val _interrupted = MutableStateFlow(false)
    override val interrupted: StateFlow<Boolean> = _interrupted

    override fun start() {
        observe(AVAudioSessionInterruptionNotification) { note ->
            val type = (note?.userInfo?.get(AVAudioSessionInterruptionTypeKey) as? NSNumber)?.unsignedLongValue
            iosLog("backseat: sound, interruption type $type")
            if (type == AVAudioSessionInterruptionTypeBegan) {
                _interrupted.value = true
                close()
            } else {
                goOn()
            }
        }
        observe(UIApplicationDidBecomeActiveNotification) { if (_interrupted.value) goOn() }
        _interrupted.value = false
        open()
    }

    override fun play(chunk: ByteArray) {
        val player = running() ?: return
        when (paceFor(waiting * 1_000 / SoundFormat.SAMPLE_RATE)) {
            Pace.Skip -> return
            Pace.AfterCushion -> schedule(player, ShortArray(CUSHION_MS * SoundFormat.SAMPLE_RATE / 1_000))
            Pace.Play -> Unit
        }
        schedule(player, samplesOf(chunk))
    }

    override fun beep() {
        schedule(running() ?: return, beep)
    }

    override fun stop() {
        observers.forEach { NSNotificationCenter.defaultCenter.removeObserver(it) }
        observers.clear()
        close()
        session.setActive(false, null)
    }

    private fun observe(name: String?, then: (NSNotification?) -> Unit) {
        observers += NSNotificationCenter.defaultCenter.addObserverForName(name, null, NSOperationQueue.mainQueue, then)
    }

    private fun goOn() {
        if (open()) _interrupted.value = false
    }

    /** The player, its engine started again if it stopped; null while interrupted, or when it does not start. */
    private fun running(): AVAudioPlayerNode? {
        if (_interrupted.value) return null
        if (engine?.running != true) {
            if (triedAt?.let { it.elapsedNow() < RETRY } == true || !open()) return null
        }
        return player
    }

    /** A new engine, playing. */
    private fun open(): Boolean {
        close()
        triedAt = TimeSource.Monotonic.markNow()
        session.setCategory(AVAudioSessionCategoryPlayback, withOptions = AVAudioSessionCategoryOptionMixWithOthers, error = null)
        if (!session.setActive(true, null)) {
            iosLog("backseat: sound, no audio session")
            return false
        }
        val engine = AVAudioEngine()
        val player = AVAudioPlayerNode()
        engine.attachNode(player)
        engine.connect(player, engine.mainMixerNode, format)
        engine.prepare()
        if (!engine.startAndReturnError(null)) {
            iosLog("backseat: sound, the engine does not start")
            return false
        }
        player.play()
        this.engine = engine
        this.player = player
        return true
    }

    private fun close() {
        generation++
        waiting = 0
        player?.stop()
        engine?.stop()
        player = null
        engine = null
    }

    private fun schedule(player: AVAudioPlayerNode, samples: ShortArray) {
        if (samples.isEmpty()) return
        val buffer = AVAudioPCMBuffer(pCMFormat = format, frameCapacity = samples.size.toUInt())
        buffer.frameLength = samples.size.toUInt()
        val out = buffer.floatChannelData?.get(0) ?: return
        for (i in samples.indices) out[i] = samples[i] / 32_768f
        waiting += samples.size
        val mine = generation
        player.scheduleBuffer(buffer) {
            // Called on the engine's own thread.
            dispatch_async(dispatch_get_main_queue()) { if (mine == generation) waiting -= samples.size }
        }
    }

    private companion object {
        val RETRY = 1.seconds
    }
}
