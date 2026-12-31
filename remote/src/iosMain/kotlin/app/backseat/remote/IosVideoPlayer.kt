@file:OptIn(ExperimentalForeignApi::class)

package app.backseat.remote

import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitView
import app.backseat.remote.ui.VideoPlayer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.readValue
import kotlinx.coroutines.flow.MutableStateFlow
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionCategoryPlayback
import platform.AVFoundation.AVLayerVideoGravityResizeAspect
import platform.AVFoundation.AVPlayer
import platform.AVFoundation.AVPlayerItem
import platform.AVFoundation.AVPlayerItemDidPlayToEndTimeNotification
import platform.AVFoundation.AVPlayerLayer
import platform.AVFoundation.AVPlayerRateDidChangeNotification
import platform.AVFoundation.currentTime
import platform.AVFoundation.pause
import platform.AVFoundation.play
import platform.AVFoundation.rate
import platform.AVFoundation.replaceCurrentItemWithPlayerItem
import platform.AVFoundation.seekToTime
import platform.CoreGraphics.CGRectZero
import platform.CoreMedia.CMTimeGetSeconds
import platform.CoreMedia.CMTimeMake
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSURL
import platform.QuartzCore.CATransaction
import platform.UIKit.UIColor
import platform.UIKit.UIView
import platform.darwin.NSObjectProtocol

/**
 * Apple's player without any of its own controls: with those, a tap or a swipe closes it. Its sound is heard
 * with the ringer switched to silent, as with any video app; while the sound of the car is on that is so
 * already ([IosSoundOutput]), and its way of sharing the speaker is left alone.
 */
internal class IosVideoPlayer(private val soundIsOn: () -> Boolean) : VideoPlayer {
    private val player = AVPlayer()
    private val center = NSNotificationCenter.defaultCenter
    private var startMs = 0L
    private var ending: NSObjectProtocol? = null

    /** What is open is a copy made for Apple's player ([copyForApple]). */
    private var copy: String? = null

    override val playing = MutableStateFlow(false)

    init {
        // Also when it is the system that stops it: a phone call, or the app being left.
        center.addObserverForName(AVPlayerRateDidChangeNotification, player, NSOperationQueue.mainQueue) { playing.value = player.rate != 0f }
    }

    /** Never less than where it was opened: until it has got there, the player says 0. */
    override val positionMs: Long
        get() {
            val seconds = CMTimeGetSeconds(player.currentTime())
            return maxOf(startMs, if (seconds.isFinite()) (seconds * 1000).toLong() else 0)
        }

    override fun open(path: String, fromMs: Long, onEnd: () -> Unit) {
        close()
        if (!soundIsOn()) AVAudioSession.sharedInstance().setCategory(AVAudioSessionCategoryPlayback, error = null)
        copy = copyForApple(path)
        val item = AVPlayerItem(uRL = NSURL.fileURLWithPath(copy ?: path))
        ending = center.addObserverForName(AVPlayerItemDidPlayToEndTimeNotification, item, NSOperationQueue.mainQueue) { onEnd() }
        startMs = fromMs
        player.replaceCurrentItemWithPlayerItem(item)
        if (fromMs > 0) player.seekToTime(CMTimeMake(fromMs, 1000))
        player.play()
    }

    override fun play() = player.play()

    override fun pause() = player.pause()

    override fun close() {
        ending?.let { center.removeObserver(it) }
        ending = null
        player.pause()
        player.replaceCurrentItemWithPlayerItem(null)
        startMs = 0
        copy?.let(::deleteCopy)
        copy = null
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Composable
    override fun Picture(modifier: Modifier) = UIKitView(
        factory = { PictureView(player) },
        modifier = modifier,
        properties = UIKitInteropProperties(interactionMode = null, isNativeAccessibilityEnabled = false),
    )
}

private class PictureView(player: AVPlayer) : UIView(frame = CGRectZero.readValue()) {
    private val picture = AVPlayerLayer().apply {
        this.player = player
        videoGravity = AVLayerVideoGravityResizeAspect
    }

    init {
        backgroundColor = UIColor.blackColor
        userInteractionEnabled = false
        layer.addSublayer(picture)
    }

    override fun layoutSubviews() {
        super.layoutSubviews()
        CATransaction.begin()
        CATransaction.setDisableActions(true) // else the picture lags behind when the phone is turned
        picture.frame = bounds
        CATransaction.commit()
    }
}
