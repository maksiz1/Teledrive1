package com.drdisagree.teledrive.presentation.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.drdisagree.teledrive.core.webdav.WebDavController
import com.drdisagree.teledrive.resources.Res
import com.drdisagree.teledrive.resources.webdav_copy_url
import com.drdisagree.teledrive.resources.webdav_stop
import com.drdisagree.teledrive.resources.webdav_subtitle
import com.drdisagree.teledrive.resources.webdav_title
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject

/**
 * Shared Android & Desktop settings row to start/stop the local read-only WebDAV server and copy
 * its mount URL (`http://127.0.0.1:<port>/<token>/`) to the clipboard.
 */
@Composable
fun WebDavSettingsRow(
    modifier: Modifier = Modifier,
    controller: WebDavController = koinInject()
) {
    val state by controller.state.collectAsState()
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                Text(
                    text = stringResource(Res.string.webdav_title),
                    style = MaterialTheme.typography.titleMedium
                )
                Text(
                    text = stringResource(Res.string.webdav_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = state.running,
                onCheckedChange = { enabled ->
                    scope.launch(Dispatchers.IO) {
                        if (enabled) controller.start() else controller.stop()
                    }
                }
            )
        }

        val url = state.url
        if (state.running && url != null) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = url,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { clipboard.setText(AnnotatedString(url)) }) {
                    Text(stringResource(Res.string.webdav_copy_url))
                }
                OutlinedButton(onClick = { scope.launch(Dispatchers.IO) { controller.stop() } }) {
                    Text(stringResource(Res.string.webdav_stop))
                }
            }
        }
    }
}
