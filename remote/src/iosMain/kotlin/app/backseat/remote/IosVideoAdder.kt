@file:OptIn(ExperimentalForeignApi::class)

package app.backseat.remote

import app.backseat.remote.ui.AddStatus
import app.backseat.remote.ui.VideoAdder
import app.backseat.remote.videos.PhoneVideos
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.Foundation.NSFileManager
import platform.Foundation.NSItemProvider
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSUUID
import platform.PhotosUI.PHPickerConfiguration
import platform.PhotosUI.PHPickerConfigurationAssetRepresentationModeCurrent
import platform.PhotosUI.PHPickerFilter
import platform.PhotosUI.PHPickerResult
import platform.PhotosUI.PHPickerViewController
import platform.PhotosUI.PHPickerViewControllerDelegateProtocol
import platform.UIKit.UIDocumentPickerDelegateProtocol
import platform.UIKit.UIDocumentPickerViewController
import platform.UIKit.UIViewController
import platform.UniformTypeIdentifiers.UTTypeMovie
import platform.darwin.NSObject
import kotlin.coroutines.resume

/**
 * The system's own pickers. They run outside the app, which sees only what the parent picked, so neither
 * needs a permission. Everything here happens on the main thread but the copying itself.
 */
internal class IosVideoAdder(
    private val phone: PhoneVideos,
    private val scope: CoroutineScope,
    private val host: () -> UIViewController?,
) : VideoAdder {
    private val _status = MutableStateFlow<AddStatus>(AddStatus.Idle)
    override val status: StateFlow<AddStatus> = _status.asStateFlow()

    /** A picked video: its name, and a way to a copy of it the app may keep. */
    private class Picked(val name: String?, val copy: suspend () -> NSURL?)

    // The pickers hold their delegates weakly, so these are kept here.
    private val photos = object : NSObject(), PHPickerViewControllerDelegateProtocol {
        override fun picker(picker: PHPickerViewController, didFinishPicking: List<*>) {
            picker.dismissViewControllerAnimated(true, null)
            add(didFinishPicking.filterIsInstance<PHPickerResult>().map { result ->
                Picked(result.itemProvider.suggestedName) { result.itemProvider.movie() }
            })
        }
    }

    private val documents = object : NSObject(), UIDocumentPickerDelegateProtocol {
        override fun documentPicker(controller: UIDocumentPickerViewController, didPickDocumentsAtURLs: List<*>) {
            add(didPickDocumentsAtURLs.filterIsInstance<NSURL>().map { url -> Picked(null) { url } }) // copies already
        }
    }

    override fun fromPhotos() {
        val configuration = PHPickerConfiguration().apply {
            filter = PHPickerFilter.videosFilter
            selectionLimit = 0 // any number
            // As it was filmed: converting takes minutes, and the player's decoders take the phone's formats.
            preferredAssetRepresentationMode = PHPickerConfigurationAssetRepresentationModeCurrent
        }
        show(PHPickerViewController(configuration).apply { delegate = photos })
    }

    override fun fromFiles() {
        show(UIDocumentPickerViewController(forOpeningContentTypes = listOf(UTTypeMovie), asCopy = true).apply {
            allowsMultipleSelection = true
            delegate = documents
        })
    }

    private fun show(picker: UIViewController) {
        val from = host() ?: return
        if (from.presentedViewController == null) from.presentViewController(picker, animated = true, completion = null)
    }

    private fun add(picked: List<Picked>) {
        if (picked.isEmpty()) return
        scope.launch {
            var failed = 0
            picked.forEachIndexed { index, video ->
                _status.value = AddStatus.Adding(picked.size - index)
                val copy = video.copy()
                val file = copy?.lastPathComponent
                val path = copy?.path
                val taken = if (file == null || path == null) false else {
                    // Photos names a video without its extension, and only sometimes; the file always has both.
                    val extension = file.substringAfterLast('.', "")
                    phone.take(path, video.name?.takeIf { it.isNotBlank() && extension.isNotEmpty() }?.let { "${it.removeSuffix(".$extension")}.$extension" } ?: file)
                }
                if (!taken) failed++
            }
            _status.value = if (failed == 0) AddStatus.Idle else AddStatus.Failed(failed)
        }
    }

    /** The file the provider hands out is gone when its callback returns, so it is moved away inside it. */
    private suspend fun NSItemProvider.movie(): NSURL? = suspendCancellableCoroutine { waiting ->
        val progress = loadFileRepresentationForTypeIdentifier(UTTypeMovie.identifier) { url, _ ->
            val name = url?.lastPathComponent
            val mine = if (url == null || name == null) null else {
                val folder = NSURL.fileURLWithPath(NSTemporaryDirectory() + NSUUID().UUIDString, isDirectory = true)
                val files = NSFileManager.defaultManager
                files.createDirectoryAtURL(folder, withIntermediateDirectories = true, attributes = null, error = null)
                val to = folder.URLByAppendingPathComponent(name)
                if (to != null && (files.moveItemAtURL(url, to, null) || files.copyItemAtURL(url, to, null))) to else null
            }
            waiting.resume(mine)
        }
        waiting.invokeOnCancellation { progress.cancel() }
    }
}
