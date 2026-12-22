package dev.autorasqr.xuimanager.ui.transfer

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.Lifecycle
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.autorasqr.xuimanager.R
import dev.autorasqr.xuimanager.data.db.ServerDao
import dev.autorasqr.xuimanager.data.db.ServerEntity
import dev.autorasqr.xuimanager.data.secure.SecretStore
import dev.autorasqr.xuimanager.data.transfer.MacExport
import dev.autorasqr.xuimanager.data.transfer.MacInvite
import dev.autorasqr.xuimanager.ui.common.SecureScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
class MacViewModel @Inject constructor(
    private val dao: ServerDao, private val secrets: SecretStore,
) : ViewModel() {
    suspend fun panels() = dao.all().filter { it.panel != null }
    internal fun export(rows: List<ServerEntity>) = MacExport.from(rows, secrets)
}

@Composable
fun MacScreen(viewModel: MacViewModel = hiltViewModel(), onBack: () -> Unit) {
    SecureScreen()
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
    ) {
        MacContent(viewModel, onBack)
    }
}

@Composable
private fun MacContent(viewModel: MacViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var rows by remember { mutableStateOf<List<ServerEntity>?>(null) }
    var selected by remember { mutableStateOf(setOf<Long>()) }
    var frames by remember { mutableStateOf(emptyList<String>()) }
    var scanning by remember { mutableStateOf(false) }
    var invite by remember { mutableStateOf<MacInvite?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableIntStateOf(0) }

    LaunchedEffect(Unit) {
        rows = runCatching { viewModel.panels() }.getOrElse { emptyList() }
        selected = rows.orEmpty().filter { it.masterServerId == null }.map { it.id }.toSet()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { frames = emptyList() }

    fun submit(target: MacInvite?) {
        val chosen = rows.orEmpty().filter { it.id in selected }
        busy = true
        message = 0
        scope.launch {
            try {
                frames = withContext(Dispatchers.IO) {
                    val export = viewModel.export(chosen)
                    if (target == null) return@withContext export.frames()
                    val cm = checkNotNull(context.getSystemService(ConnectivityManager::class.java))
                    @Suppress("DEPRECATION")
                    val wifi = cm.allNetworks.first { network ->
                        cm.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
                    }
                    check(target.send(export.bytes(), wifi.socketFactory))
                    emptyList()
                }
                if (target != null) message = R.string.mac_success
            } catch (_: Exception) {
                message = if (target == null) R.string.transfer_export_failed else R.string.mac_failed
            } finally {
                invite = null
                busy = false
            }
        }
    }

    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text(stringResource(R.string.back)) }
            Text(stringResource(R.string.mac_title), style = MaterialTheme.typography.titleLarge)
        }
        if (message != 0) Text(stringResource(message))
        val target = invite
        when {
            busy || rows == null -> {
                CircularProgressIndicator()
                if (target != null) Text(stringResource(R.string.mac_wait))
            }
            rows.isNullOrEmpty() -> Text(stringResource(R.string.transfer_export_failed))
            frames.isNotEmpty() -> {
                QrContent(frames, R.string.mac_warning)
                Button(onClick = { frames = emptyList() }) { Text(stringResource(R.string.mac_hide)) }
            }
            scanning -> {
                Text(stringResource(R.string.mac_scan))
                QrScanner(onCode = { code ->
                    if (scanning) {
                        invite = MacInvite.parse(code)
                        scanning = false
                        message = if (invite == null) R.string.mac_invalid else 0
                    }
                }, modifier = Modifier.fillMaxWidth().aspectRatio(1f))
                OutlinedButton(onClick = { scanning = false }) { Text(stringResource(R.string.back)) }
            }
            else -> {
                Text(stringResource(R.string.mac_choose))
                rows.orEmpty().forEach { row ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(row.id in selected, onCheckedChange = {
                            selected = if (it) selected + row.id else selected - row.id
                        })
                        Text(row.name + " · " + (row.panel?.host ?: row.host))
                    }
                }
                if (target == null) {
                    Button(onClick = { message = 0; scanning = true }, enabled = selected.isNotEmpty()) {
                        Text(stringResource(R.string.mac_wifi))
                    }
                    HorizontalDivider()
                    Text(stringResource(R.string.mac_warning))
                    OutlinedButton(onClick = { submit(null) }, enabled = selected.isNotEmpty()) {
                        Text(stringResource(R.string.mac_show))
                    }
                } else {
                    Text(stringResource(R.string.mac_check, target.ip, target.checkCode))
                    Button(onClick = { submit(target) }, enabled = selected.isNotEmpty()) {
                        Text(stringResource(R.string.mac_send))
                    }
                    OutlinedButton(onClick = { invite = null }) { Text(stringResource(R.string.back)) }
                }
            }
        }
    }
}
