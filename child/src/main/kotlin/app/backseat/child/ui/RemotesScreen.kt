package app.backseat.child.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import app.backseat.child.R
import app.backseat.child.pairing.RemoteRegistry
import java.text.DateFormat
import java.util.Date

/** `Remotes`: the paired remotes in the order they were added, each with `Remove`. Closes on [onBack] or [onIdle]. */
@Composable
internal fun RemotesScreen(registry: RemoteRegistry, onBack: () -> Unit, onIdle: () -> Unit) {
    val remotes by registry.remotes.collectAsState()
    // The phone's own date format.
    val dates = DateFormat.getDateInstance(DateFormat.MEDIUM)
    BackHandler(onBack = onBack)
    ParentLayer(onIdle = onIdle) {
        Header(stringResource(R.string.remotes_title)) {
            BigButton(stringResource(R.string.settings_close), onClick = onBack)
        }
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(ROW_GAP),
        ) {
            remotes.forEach { remote ->
                ParentRow {
                    // The name is whatever the other device said: plain text, one line.
                    Text(
                        stringResource(R.string.remotes_item, remote.name, dates.format(Date(remote.addedAtMs))),
                        color = Color.White,
                        fontSize = 22.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    BigButton(stringResource(R.string.remotes_remove)) { registry.remove(remote.id) }
                }
            }
        }
    }
}
