package dev.autorasqr.xuimanager.ui.common

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import dev.autorasqr.xuimanager.R
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Only pass the configured panel root, never the WebView's current URL or cookies. */
@Composable
fun PanelBrowserButton(address: String) {
    val context = LocalContext.current
    val url = address.toHttpUrlOrNull()?.takeIf {
        it.isHttps && it.username.isEmpty() && it.password.isEmpty() && it.query == null && it.fragment == null
    } ?: return
    TextButton(onClick = {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url.toString())).addCategory(Intent.CATEGORY_BROWSABLE)
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, R.string.panel_browser_missing, Toast.LENGTH_SHORT).show()
        }
    }) { Text(stringResource(R.string.panel_external_browser)) }
}
