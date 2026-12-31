@file:OptIn(ExperimentalForeignApi::class)

package app.backseat.remote

import app.backseat.protocol.SoundFormat
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.get
import kotlinx.cinterop.set
import platform.AVFAudio.AVAudioEngine
import platform.AVFAudio.AVAudioEngineConfigurationChangeNotification
import platform.AVFAudio.AVAudioFormat
import platform.AVFAudio.AVAudioPCMBuffer
import platform.AVFAudio.AVAudioPlayerNode
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionCategoryOptionMixWithOthers
import platform.AVFAudio.AVAudioSessionCategoryPlayback
import platform.AVFAudio.AVAudioSessionInterruptionNotification
import platform.AVFAudio.AVAudioSessionInterruptionTypeBegan
import platform.AVFAudio.AVAudioSessionInterruptionTypeKey
import platform.AVFAudio.AVAudioSessionMediaServicesWereResetNotification
import platform.AVFAudio.outputVolume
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
 * A phone call interrupts it. It goes on when iOS says the call is over or the app comes back to the
 * front. iOS does not promise to say so, and starting again may fail, so every few seconds a piece or a
 * beep tries as well; iOS refuses while the call lasts. All of that needs the app to be running: should
 * iOS suspend it during the call and never wake it, it stays silent until opened.
 *
 * An engine that iOS stopped (headphones unplugged, say) is started again at once, because without a
 * running one the app may be suspended.
 */
internal class IosSoundOutput : SoundOutput {
    private val session = AVAudioSession.sharedInstance()
    private val format = AVAudioFormat(standardFormatWithSampleRate = SoundFormat.SAMPLE_RATE.toDouble(), channels = 1u)
    private var engine: AVAudioEngine? = null
    private var player: AVAudioPlayerNode? = null
    private val observers = mutableListOf<NSObjectProtocol>()

    /** Samples handed to [player] and not yet played. */
    private var waiting = 0
    private var progress = Progress()

    /** Counts the players, so the last word of an earlier one changes nothing. */
    private var generation = 0
    private val beep = beepSamples()

    /** When [open] last ran: pieces come 25 times a second, and an engine that does not start is not tried with each. */
    private var triedAt: TimeSource.Monotonic.ValueTimeMark? = null

    private var interrupted = false

    /** Between [start] and [stop]. */
    private var started = false

    override val muted get() = session.outputVolume == 0f

    override fun start() {
        observe(AVAudioSessionInterruptionNotification) { note ->
            val type = (note?.userInfo?.get(AVAudioSessionInterruptionTypeKey) as? NSNumber)?.unsignedLongValue
            iosLog("backseat: sound, interruption type $type")
            if (type == AVAudioSessionInterruptionTypeBegan) {
                interrupted = true
                close()
                triedAt = TimeSource.Monotonic.markNow()
            } else {
                open()
            }
        }
        observe(UIApplicationDidBecomeActiveNotification) { if (engine?.running != true) open() }
        // Not within the notification itself: there Apple forbids to let go of the engine.
        observe(AVAudioEngineConfigurationChangeNotification) { later { if (!interrupted && engine?.running != true) open() } }
        observe(AVAudioSessionMediaServicesWereResetNotification) { later { open() } }
        started = true
        interrupted = false
        progress = Progress()
        open()
    }

    override fun play(chunk: ByteArray): Boolean {
        val player = running() ?: return false
        when (paceFor(waiting * 1_000 / SoundFormat.SAMPLE_RATE)) {
            Pace.Skip -> {
                if (!progress.recent) close() // full and standing still: a piece soon after opens a new one
                return progress.recent
            }
            Pace.AfterCushion -> schedule(player, ShortArray(CUSHION_MS * SoundFormat.SAMPLE_RATE / 1_000))
            Pace.Play -> Unit
        }
        schedule(player, samplesOf(chunk))
        return progress.recent
    }

    override fun beep() {
        schedule(running() ?: return, beep)
    }

    override fun stop() {
        started = false
        observers.forEach { NSNotificationCenter.defaultCenter.removeObserver(it) }
        observers.clear()
        close()
        session.setActive(false, null)
    }

    private fun observe(name: String?, then: (NSNotification?) -> Unit) {
        observers += NSNotificationCenter.defaultCenter.addObserverForName(name, null, NSOperationQueue.mainQueue, then)
    }

    private fun later(then: () -> Unit) = dispatch_async(dispatch_get_main_queue()) { if (started) then() }

    /** The player, its engine started again if it stopped; null when it does not start, as during a call. */
    private fun running(): AVAudioPlayerNode? {
        if (engine?.running != true) {
            val pause = if (interrupted) RETRY_INTERRUPTED else RETRY
            if (triedAt?.let { it.elapsedNow() < pause } == true || !open()) return null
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
        if (!engine.running) return false // play() on an engine that stopped again would end the app
        player.play()
        this.engine = engine
        this.player = player
        interrupted = false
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
            dispatch_async(dispatch_get_main_queue()) {
                if (mine == generation) {
                    waiting -= samples.size
                    progress.moved()
                }
            }
        }
    }

    private companion object {
        val RETRY = 1.seconds
        val RETRY_INTERRUPTED = 3.seconds
    }
}
