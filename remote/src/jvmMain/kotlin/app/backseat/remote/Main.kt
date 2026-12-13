package app.backseat.remote

import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import app.backseat.remote.net.Discovery
import app.backseat.remote.net.KtorConnector
import app.backseat.remote.net.NoServiceBrowser
import app.backseat.remote.pairing.PairingStore
import app.backseat.remote.ui.RemoteApp
import io.ktor.client.engine.cio.CIO
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.nio.file.Path

private class MemoryHostStore : HostStore {
    override var lastHost: String? = null
    override var pairedPlayer: String? = null
}

private object NoHaptics : Haptics {
    override fun tick() = Unit
}

/**
 * Development runner: reaches an emulator through `adb forward tcp:8765 tcp:8765`. The pairing is kept
 * in the file named by the system property `backseat.pairing`, by default `~/.backseat-remote-pairing.json`.
 */
fun main() {
    val host = System.getProperty("backseat.host") ?: "127.0.0.1"
    val pairingFile = System.getProperty("backseat.pairing")?.let { Path.of(it) }
        ?: Path.of(System.getProperty("user.home"), ".backseat-remote-pairing.json")
    val connector = KtorConnector(CIO.create())
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val vm = RemoteViewModel(
        connector, Discovery(connector, listOf(host), NoServiceBrowser), MemoryHostStore(),
        PairingStore(FileSecretStore(pairingFile)), name = "Computer", scope,
    )
    application {
        val state = rememberWindowState(size = DpSize(390.dp, 844.dp))
        Window(onCloseRequest = { vm.stop(); exitApplication() }, state = state, title = "Backseat Remote") {
            DisposableEffect(Unit) {
                vm.start()
                onDispose { vm.stop() }
            }
            RemoteApp(vm, NoHaptics)
        }
    }
}
