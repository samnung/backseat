package app.backseat.probe

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

class ProbeActivity : ComponentActivity() {
    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        ProbeLog.init(this)
        notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        startForegroundService(Intent(this, ProbeService::class.java))
        setContent { MaterialTheme { Screen(onCopy = ::copyReport) } }
    }

    private fun copyReport() {
        val clipboard = getSystemService(ClipboardManager::class.java)
        clipboard.setPrimaryClip(ClipData.newPlainText("backseat probe report", ProbeLog.asText()))
    }
}

@Composable
private fun Screen(onCopy: () -> Unit) {
    val wifi by ProbeState.wifi.collectAsState()
    val last by ProbeState.lastRequest.collectAsState()
    val serverError by ProbeState.serverError.collectAsState()
    val log by ProbeLog.entries.collectAsState()
    var now by mutableLongStateOf(SystemClock.elapsedRealtime())
    LaunchedEffect(Unit) {
        while (true) {
            now = SystemClock.elapsedRealtime()
            delay(1000)
        }
    }

    val big = 20.sp
    val gatewayNote = if (wifi.gateway == "172.20.10.1") " (iPhone hotspot)" else ""
    LazyColumn(
        modifier = Modifier.fillMaxSize().statusBarsPadding().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item { Text("Wi-Fi connected: ${if (wifi.connected) "yes" else "no"}", fontSize = big) }
        item { Text("Gateway: ${wifi.gateway ?: "-"}$gatewayNote", fontSize = big) }
        item { Text("IPv4: ${wifi.ipv4.joinToString().ifEmpty { "-" }}", fontSize = big) }
        item { Text("IPv6 link-local: ${wifi.linkLocalV6.joinToString().ifEmpty { "-" }}", fontSize = big) }
        item { Text("Other IPv6: ${wifi.otherV6.joinToString("\n").ifEmpty { "-" }}", fontSize = big) }
        item {
            val text = last?.let { "Last request: ${(now - it.atElapsedMs) / 1000} s ago from ${it.remote}" }
                ?: "Last request: none yet"
            Text(text, fontSize = big)
        }
        serverError?.let { item { Text("Server error: $it", fontSize = big, color = MaterialTheme.colorScheme.error) } }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onCopy) { Text("Copy report", fontSize = 18.sp) }
                Button(onClick = { ProbeLog.clear() }) { Text("Clear log", fontSize = 18.sp) }
            }
        }
        items(log) { Text(it, fontSize = 14.sp) }
    }
}
