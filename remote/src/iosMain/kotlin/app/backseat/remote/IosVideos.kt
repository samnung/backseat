@file:OptIn(ExperimentalForeignApi::class)

package app.backseat.remote

import app.backseat.remote.net.Connector
import app.backseat.remote.ui.VideoPlayer
import app.backseat.remote.videos.PhoneVideos
import app.backseat.remote.videos.SYNC_BATTERY_PERCENT
import app.backseat.remote.videos.SyncChoice
import app.backseat.remote.videos.VideoLook
import app.backseat.remote.videos.VideoProbe
import app.backseat.remote.videos.VideoSync
import app.backseat.remote.videos.refusedByApple
import app.backseat.remote.videos.relabelForApple
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.readBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.IOException
import okio.Path.Companion.toPath
import okio.SYSTEM
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionCategoryPlayback
import platform.AVFoundation.AVAssetImageGenerator
import platform.AVFoundation.AVPlayer
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.duration
import platform.AVFoundation.play
import platform.AVFoundation.playable
import platform.AVKit.AVPlayerViewController
import platform.CoreGraphics.CGImageRelease
import platform.CoreGraphics.CGSizeMake
import platform.CoreMedia.CMTimeGetSeconds
import platform.CoreMedia.CMTimeMakeWithSeconds
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSDocumentDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSHomeDirectory
import platform.Foundation.NSNumber
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.Foundation.NSURLVolumeAvailableCapacityForImportantUsageKey
import platform.Foundation.NSUUID
import platform.Foundation.NSUserDefaults
import platform.Foundation.NSUserDomainMask
import platform.UIKit.UIDevice
import platform.UIKit.UIDeviceBatteryState
import platform.UIKit.UIImage
import platform.UIKit.UIImageJPEGRepresentation
import platform.UIKit.UIViewController

/**
 * The videos on this iPhone: the folder `Movies` in the app's documents, which the Files app shows, so a
 * parent can look at them and take them away there too. They are left out of the iCloud backup: they are
 * large, and the player has them. Copies under way are kept where only the app sees them.
 */
internal fun iosVideoSync(connector: Connector): VideoSync {
    val movies = directory(NSDocumentDirectory) + "/Movies"
    NSFileManager.defaultManager.createDirectoryAtPath(movies, withIntermediateDirectories = true, attributes = null, error = null)
    NSURL.fileURLWithPath(movies).setResourceValue(NSNumber(bool = true), forKey = NSURLIsExcludedFromBackupKey, error = null)
    val parts = directory(NSApplicationSupportDirectory) + "/VideoParts"
    NSFileManager.defaultManager.createDirectoryAtPath(parts, withIntermediateDirectories = true, attributes = null, error = null)
    NSURL.fileURLWithPath(parts).setResourceValue(NSNumber(bool = true), forKey = NSURLIsExcludedFromBackupKey, error = null)
    FileSystem.SYSTEM.deleteRecursively(copies) // what a stopped app left
    val phone = PhoneVideos(FileSystem.SYSTEM, movies.toPath(), parts.toPath(), AssetProbe(), Dispatchers.IO, free = ::freeBytes)
    val device = UIDevice.currentDevice.apply { batteryMonitoringEnabled = true }
    return VideoSync(connector, phone, DefaultsSyncChoice(), Dispatchers.IO, powered = { powered(device) })
}

private fun directory(which: ULong): String =
    NSSearchPathForDirectoriesInDomains(which, NSUserDomainMask, true).firstOrNull() as? String ?: NSHomeDirectory()

/** Room the system would make for something the user wants; 0 when it does not say, so nothing is copied blindly. */
private fun freeBytes(): Long {
    val values = NSURL.fileURLWithPath(NSHomeDirectory())
        .resourceValuesForKeys(listOf(NSURLVolumeAvailableCapacityForImportantUsageKey), error = null)
    return (values?.get(NSURLVolumeAvailableCapacityForImportantUsageKey) as? NSNumber)?.longLongValue ?: 0
}

/** The level is negative where there is no battery to ask (the simulator). */
private fun powered(device: UIDevice): Boolean =
    device.batteryState != UIDeviceBatteryState.UIDeviceBatteryStateUnplugged || device.batteryLevel * 100 > SYNC_BATTERY_PERCENT

private class DefaultsSyncChoice : SyncChoice {
    private val defaults = NSUserDefaults.standardUserDefaults

    override var wanted: Boolean?
        get() = if (defaults.objectForKey(KEY) == null) null else defaults.boolForKey(KEY)
        set(value) = if (value == null) defaults.removeObjectForKey(KEY) else defaults.setBool(value, forKey = KEY)

    override var skipped: Set<String>
        get() = defaults.stringArrayForKey(SKIPPED_KEY).orEmpty().filterIsInstance<String>().toSet()
        set(value) = defaults.setObject(value.toList(), forKey = SKIPPED_KEY)

    private companion object {
        const val KEY = "copyVideos"
        const val SKIPPED_KEY = "skippedVideos"
    }
}

/** Copies for Apple's player alone; nothing in here is missed. */
private val copies = (NSTemporaryDirectory() + "/ForApple").toPath(normalize = true)

/**
 * A copy of the video at [path] that Apple's player takes, where only a name in the file keeps it from
 * that ([relabelForApple]); null when it is not so. The copy takes no room and no time: the system shares what is the same.
 */
private fun copyForApple(path: String, name: String): String? {
    if (!refusedByApple(FileSystem.SYSTEM, path.toPath())) return null
    val copy = copies / "$name.${path.substringAfterLast('.')}"
    return try {
        FileSystem.SYSTEM.createDirectories(copies)
        FileSystem.SYSTEM.delete(copy)
        if (!NSFileManager.defaultManager.copyItemAtPath(path, toPath = copy.toString(), error = null)) return null
        relabelForApple(FileSystem.SYSTEM, copy)
        copy.toString()
    } catch (_: IOException) {
        null
    }
}

private inline fun <T> forApple(path: String, use: (String) -> T): T {
    val copy = copyForApple(path, NSUUID().UUIDString)
    try {
        return use(copy ?: path)
    } finally {
        if (copy != null) FileSystem.SYSTEM.delete(copy.toPath())
    }
}

private class AssetProbe : VideoProbe {
    override suspend fun look(path: String): VideoLook = withContext(Dispatchers.IO) {
        forApple(path) { file ->
            val asset = AVURLAsset(uRL = NSURL.fileURLWithPath(file), options = null)
            val seconds = CMTimeGetSeconds(asset.duration)
            VideoLook(if (seconds.isFinite() && seconds > 0) (seconds * 1000).toLong() else 0, asset.playable)
        }
    }

    /** A little way in, as the first picture of a film is often black. */
    override suspend fun thumb(path: String): ByteArray? = withContext(Dispatchers.IO) { forApple(path, ::picture) }

    private fun picture(file: String): ByteArray? {
        val asset = AVURLAsset(uRL = NSURL.fileURLWithPath(file), options = null)
        val seconds = CMTimeGetSeconds(asset.duration).takeIf { it.isFinite() } ?: return null
        val generator = AVAssetImageGenerator(asset = asset)
        generator.appliesPreferredTrackTransform = true
        generator.maximumSize = CGSizeMake(THUMB_PX, THUMB_PX)
        val image = generator.copyCGImageAtTime(CMTimeMakeWithSeconds(minOf(seconds / 10, 10.0), 600), actualTime = null, error = null)
            ?: return null
        return try {
            val jpeg = UIImageJPEGRepresentation(UIImage(cGImage = image), 0.8) ?: return null
            jpeg.bytes?.readBytes(jpeg.length.toInt())
        } finally {
            CGImageRelease(image)
        }
    }

    private companion object {
        const val THUMB_PX = 480.0
    }
}

/**
 * The system's full-screen player over [host]. Its sound is heard with the ringer switched to silent, as
 * with any video app; while the sound of the car is on that is so already ([IosSoundOutput]), and its
 * way of sharing the speaker is left alone.
 */
internal class SystemVideoPlayer(private val host: () -> UIViewController?, private val soundIsOn: () -> Boolean) : VideoPlayer {
    override fun play(path: String) {
        val from = host() ?: return
        if (from.presentedViewController != null) return // a second tap
        if (!soundIsOn()) AVAudioSession.sharedInstance().setCategory(AVAudioSessionCategoryPlayback, error = null)
        val player = AVPlayer(uRL = NSURL.fileURLWithPath(copyForApple(path, "playing") ?: path)) // the copy stays until the next one
        val screen = AVPlayerViewController().apply { this.player = player }
        from.presentViewController(screen, animated = true) { player.play() }
    }
}
