package dev.autorasqr.xuimanager.ui.common

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.launch
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.autorasqr.xuimanager.R
import dev.autorasqr.xuimanager.data.deploy.SitePage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStream

/** The decoy page picked for self-steal: [bytes] null means a random template. */
class SitePageChoice(val name: String? = null, val bytes: ByteArray? = null, val invalid: Boolean = false) {
    // Keep an open draft with its form across rotation, never in the saved-state Bundle.
    internal var draft by mutableStateOf<String?>(null)
}

/** Reads and checks an index.html the user picked; a bad file comes back as [SitePageChoice.invalid]. */
suspend fun readSitePage(resolver: ContentResolver, uri: Uri): SitePageChoice = withContext(Dispatchers.IO) {
    val name = runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull()
    // One byte over the limit is enough to tell that the file is too big.
    val bytes = runCatching { resolver.openInputStream(uri)?.use { it.readNBytesCompat(SitePage.MAX_BYTES + 1) } }.getOrNull()
    if (bytes != null && SitePage.validate(bytes)) SitePageChoice(name ?: "index.html", bytes) else SitePageChoice(invalid = true)
}

@Composable
fun SitePageField(choice: SitePageChoice, onChange: (SitePageChoice) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val current by androidx.compose.runtime.rememberUpdatedState(choice)
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val page = readSitePage(context.contentResolver, uri)
            if (current === choice && choice.draft == null) onChange(page)
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.site_page_title), style = MaterialTheme.typography.titleSmall)
        if (choice.invalid) {
            Text(stringResource(R.string.site_page_invalid), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        } else {
            Text(choice.name ?: stringResource(R.string.site_page_random), style = MaterialTheme.typography.bodyMedium)
        }
        OutlinedButton(
            onClick = { choice.draft = choice.bytes?.decodeToString().orEmpty() },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(if (choice.bytes == null) R.string.site_html_enter else R.string.site_html_edit))
        }
        // Some file managers report HTML as octet-stream. Validate the actual content.
        OutlinedButton(onClick = { picker.launch(arrayOf("text/html", "*/*")) }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.site_page_pick))
        }
        if (choice.bytes != null || choice.invalid) {
            TextButton(onClick = { onChange(SitePageChoice()) }) { Text(stringResource(R.string.site_page_reset)) }
        }
        Text(stringResource(R.string.site_page_hint), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (choice.draft != null) {
        HtmlEditor(choice, onChange)
    }
}

@Composable
private fun HtmlEditor(choice: SitePageChoice, onChange: (SitePageChoice) -> Unit) {
    val text = choice.draft ?: return
    var error by remember(choice) { mutableStateOf<Int?>(null) }
    val cancel = { choice.draft = null }
    Dialog(
        onDismissRequest = cancel,
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false),
    ) {
        Surface(Modifier.fillMaxSize()) {
            Column(
                Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = cancel) { Text(stringResource(R.string.cancel)) }
                    Text("index.html", style = MaterialTheme.typography.titleMedium)
                    Button(onClick = {
                        val bytes = SitePage.fromText(text)
                        if (bytes == null) {
                            error = if (text.toByteArray().size > SitePage.MAX_BYTES) R.string.site_html_size
                                else R.string.site_html_invalid
                        } else {
                            choice.draft = null
                            onChange(SitePageChoice("index.html", bytes))
                        }
                    }, enabled = text.isNotEmpty()) { Text(stringResource(R.string.site_html_use)) }
                }
                Text(stringResource(error ?: R.string.site_html_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (error == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
                OutlinedTextField(
                    value = text,
                    onValueChange = { choice.draft = it; error = null },
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                    placeholder = { Text("<!DOCTYPE html>\n<html>\n  <body>…</body>\n</html>", fontFamily = FontFamily.Monospace) },
                    isError = error != null,
                )
            }
        }
    }
}

internal fun InputStream.readNBytesCompat(limit: Int): ByteArray {
    val buffer = java.io.ByteArrayOutputStream()
    val chunk = ByteArray(8 * 1024)
    while (buffer.size() < limit) {
        val read = read(chunk, 0, minOf(chunk.size, limit - buffer.size()))
        if (read < 0) break
        buffer.write(chunk, 0, read)
    }
    return buffer.toByteArray()
}
