package app.backseat.probe

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** In-memory log (newest first) that is also appended to a file so it survives a restart. */
object ProbeLog {
    private val _entries = MutableStateFlow<List<String>>(emptyList())
    val entries: StateFlow<List<String>> = _entries

    private var file: File? = null

    @Synchronized
    fun init(context: Context) {
        if (file != null) return
        val f = File(context.filesDir, "probe.log")
        file = f
        if (f.exists()) _entries.value = f.readLines().asReversed()
    }

    @Synchronized
    fun append(message: String) {
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val sinceBoot = SystemClock.elapsedRealtime() / 1000
        val line = "$time (boot+${sinceBoot}s) $message"
        file?.appendText(line + "\n")
        _entries.value = listOf(line) + _entries.value
    }

    @Synchronized
    fun clear() {
        file?.writeText("")
        _entries.value = emptyList()
    }

    fun asText(): String = _entries.value.asReversed().joinToString("\n")
}

/** Live facts shown on the screen; written by [ProbeService], read by [ProbeActivity]. */
data class WifiInfoState(
    val connected: Boolean = false,
    val gateway: String? = null,
    val ipv4: List<String> = emptyList(),
    val linkLocalV6: List<String> = emptyList(),
    val otherV6: List<String> = emptyList(),
)

data class LastRequest(val atElapsedMs: Long, val remote: String)

object ProbeState {
    val wifi = MutableStateFlow(WifiInfoState())
    val lastRequest = MutableStateFlow<LastRequest?>(null)
    val serverError = MutableStateFlow<String?>(null)
}
