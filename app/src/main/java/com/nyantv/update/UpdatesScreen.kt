package com.nyantv.update

import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.NavController
import com.nyantv.BuildConfig
import com.nyantv.ui.utils.SubScreenHeader
import com.nyantv.ui.utils.focusBorder
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

// Only composed on Home. Neither a check nor a completed download can open UI over playback.
@Composable
internal fun HomeUpdateNotice(vm: UpdateViewModel, modifier: Modifier) {
    val owner = LocalLifecycleOwner.current
    val state by vm.state.collectAsStateWithLifecycle()
    LaunchedEffect(owner, state.automatic) {
        if (state.automatic) owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                vm.check(manual = false)
                delay(60 * 60 * 1000L)
            }
        }
    }
    state.notice?.let { notice ->
        LaunchedEffect(notice) {
            delay(7000)
            vm.dismissNotice()
        }
        Surface(modifier.padding(24.dp), shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.primaryContainer) {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 14.dp)) {
                Text(notice, style = MaterialTheme.typography.titleMedium)
                Text("Settings  /  About  /  Updates", style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
internal fun UpdatesScreen(nav: NavController, vm: UpdateViewModel) {
    val context = LocalContext.current
    val state by vm.state.collectAsStateWithLifecycle()
    val release = state.release
    val install = rememberLauncherForActivityResult(StartActivityForResult()) {
        if (vm.state.value.stage == Stage.INSTALLING) vm.discard("Installation closed. Check for updates to try again.")
    }
    fun openInstaller() {
        runCatching { install.launch(vm.installer()) }
            .onFailure { vm.discard("Could not open the installer. Download the update again.") }
    }
    var permissionHint by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(StartActivityForResult()) {
        if (context.packageManager.canRequestPackageInstalls() && vm.state.value.stage == Stage.READY) openInstaller()
        else permissionHint = true
    }
    LaunchedEffect(state.notice) { vm.dismissNotice() }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        SubScreenHeader("Updates", nav)
        Card(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large) {
            Column(Modifier.fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Installed  ·  NyanTV ${BuildConfig.VERSION_NAME}", color = MaterialTheme.colorScheme.primary)
                Text(when (state.stage) {
                    Stage.CHECKING -> "Checking GitHub…"
                    Stage.DOWNLOADING -> "Downloading  ·  ${state.progress}%"
                    Stage.VERIFYING -> "Verifying update…"
                    Stage.READY -> "Ready to install"
                    Stage.INSTALLING -> "Waiting for Android…"
                    Stage.AVAILABLE -> "NyanTV ${release?.version} available"
                    Stage.IDLE -> state.message ?: "Software update"
                }, style = MaterialTheme.typography.headlineSmall)
                if (state.stage == Stage.DOWNLOADING) {
                    LinearProgressIndicator(progress = { state.progress / 100f }, modifier = Modifier.fillMaxWidth())
                }
                if (release != null && state.stage != Stage.CHECKING) {
                    Text("Version ${release.version}  ·  ${(release.bytes / 1e6).roundToInt()} MB")
                    if (release.notes.isNotBlank()) Text(release.notes, style = MaterialTheme.typography.bodyMedium, maxLines = 5)
                    state.message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
                if (state.stage == Stage.READY && !context.packageManager.canRequestPackageInstalls()) {
                    Text(if (permissionHint) "Permission required. Allow NyanTV to install apps and try again."
                        else "Android will ask you to allow installs from NyanTV. Return here to continue.")
                }
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    val focus = Modifier.focusBorder(CircleShape)
                    when (state.stage) {
                        Stage.IDLE -> Button({ vm.check(true) }, focus) { Text("Check for updates") }
                        Stage.AVAILABLE -> {
                            Button({ vm.download() }, focus) { Text("Download update") }
                            OutlinedButton({ nav.popBackStack() }, focus) { Text("Later") }
                            TextButton({ vm.check(true) }, focus) { Text("Check again") }
                        }
                        Stage.DOWNLOADING -> OutlinedButton({ vm.cancel() }, focus) { Text("Cancel download") }
                        Stage.READY -> {
                            Button({
                                if (context.packageManager.canRequestPackageInstalls()) openInstaller()
                                else runCatching {
                                    permission.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                        "package:${context.packageName}".toUri()))
                                }.onFailure { permissionHint = true }
                            }, focus) { Text("Install update") }
                            OutlinedButton({ vm.discard() }, focus) { Text("Discard") }
                        }
                        else -> LinearProgressIndicator()
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Automatically check for updates", style = MaterialTheme.typography.titleMedium)
                Text("Check for stable releases once a day on Home. Downloads always require your approval.",
                    style = MaterialTheme.typography.bodyMedium)
            }
            Switch(state.automatic, vm::automatic, Modifier.focusBorder(CircleShape))
        }
    }
}
