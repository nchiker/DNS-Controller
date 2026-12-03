package app.dnscontroller.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.format.DateUtils
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.dnscontroller.BuildConfig
import app.dnscontroller.core.*
import app.dnscontroller.system.*

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { AppTheme { Root(vm) } }
    }
}

private enum class Tab(val label: String, val icon: ImageVector) {
    HOME("Home", Icons.Default.Shield), NETWORKS("Networks", Icons.Default.Wifi), SITES("Sites", Icons.Default.Language),
    DIAG("Checks", Icons.Default.FactCheck), SETTINGS("Settings", Icons.Default.Settings)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Root(vm: MainViewModel) {
    var tab by remember { mutableStateOf(Tab.HOME) }
    val msg by vm.message.collectAsStateWithLifecycle()
    val snack = remember { SnackbarHostState() }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.refresh() }
    LaunchedEffect(msg) { msg?.let { snack.showSnackbar(it, duration = SnackbarDuration.Long); vm.message.value = null } }
    Scaffold(
        snackbarHost = { SnackbarHost(snack) },
        bottomBar = { NavigationBar { Tab.entries.forEach { t ->
            NavigationBarItem(selected = tab == t, onClick = { tab = t }, icon = { Icon(t.icon, null) }, label = { Text(t.label) }) } } },
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when (tab) {
                Tab.HOME -> HomeScreen(vm)
                Tab.NETWORKS -> NetworksScreen(vm)
                Tab.SITES -> SitesScreen(vm)
                Tab.DIAG -> DiagScreen(vm)
                Tab.SETTINGS -> SettingsScreen(vm)
            }
        }
    }
}

private fun iconFor(k: StatusKind) = when (k) {
    StatusKind.PROTECTED -> Icons.Default.VerifiedUser; StatusKind.PROTECTED_UNVERIFIED -> Icons.Default.HelpOutline
    StatusKind.BYPASSED -> Icons.Default.RemoveModerator; StatusKind.TRUSTED_WIFI -> Icons.Default.Home
    StatusKind.VPN_DETECTED -> Icons.Default.VpnKey; StatusKind.PERMISSION_MISSING -> Icons.Default.Lock
    StatusKind.DNS_FAILURE -> Icons.Default.ErrorOutline; StatusKind.DISABLED -> Icons.Default.PowerSettingsNew
    StatusKind.UNMANAGED -> Icons.Default.PauseCircle
}

@Composable private fun Page(content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)

@Composable private fun BigButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, selected: Boolean = false, enabled: Boolean = true) {
    if (selected) Button(onClick, modifier.heightIn(min = 56.dp), enabled = enabled, shape = RoundedCornerShape(14.dp)) { Text(text) }
    else OutlinedButton(onClick, modifier.heightIn(min = 56.dp), enabled = enabled, shape = RoundedCornerShape(14.dp)) { Text(text) }
}

private fun describe(st: Status): String {
    val d = st.decision ?: return "Starting…"
    return when (d.reason) {
        Reason.CONTROL_OFF -> "Not changing Private DNS."
        Reason.MANUAL_PROTECTED -> "Manual: filtering."
        Reason.MANUAL_BYPASS -> "Bypass: unfiltered."
        Reason.MANUAL_DISABLED -> "Manual: DNS off."
        Reason.CELLULAR -> "Mobile data: filtering."
        Reason.UNTRUSTED_WIFI -> if (st.net.ssid == null) "Wi-Fi name hidden, so untrusted: filtering." else "Untrusted Wi-Fi: filtering."
        Reason.TRUSTED_WIFI -> "Trusted: \"${d.trusted?.name}\". DNS off."
        Reason.DISCONNECTED -> "Offline: filtering resumes when back."
        Reason.OTHER_NETWORK -> "Other network: filtering."
        Reason.VPN_EXTERNAL_DNS -> "VPN active. Its DNS is used; AdGuard can't be verified."
    }
}

private fun netText(n: NetworkSnapshot) = when (n.transport) {
    Transport.WIFI -> "Wi-Fi " + (n.ssid ?: "(name hidden)")
    Transport.CELLULAR -> "Mobile data"; Transport.OTHER -> "Other network"; Transport.NONE -> "Not connected"
} + if (n.vpnActive) " + VPN" else ""

private fun dnsText(c: DnsConfig?) = when (c?.mode) {
    null -> "unknown"; PrivateDnsMode.OFF -> "Off"; PrivateDnsMode.OPPORTUNISTIC -> "Automatic"; PrivateDnsMode.HOSTNAME -> c.specifier ?: "?"
}

@Composable private fun HomeScreen(vm: MainViewModel) {
    val st by vm.status.collectAsStateWithLifecycle()
    val original by vm.original.collectAsStateWithLifecycle()
    val kind = StatusKind.of(st)
    val dark = isSystemInDarkTheme()
    var showTemp by remember { mutableStateOf(false) }
    val ctx = LocalContext.current
    // Only while this screen is showing the setup card: notice the grant without needing a restart. Not a background loop.
    LaunchedEffect(st.permission) { while (!st.permission) { kotlinx.coroutines.delay(2000); vm.refresh() } }
    Page {
        Card(colors = CardDefaults.cardColors(containerColor = kind.color(dark), contentColor = Color.White), shape = RoundedCornerShape(20.dp)) {
            Column(Modifier.padding(20.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(iconFor(kind), null, Modifier.size(40.dp)); Text(kind.headline, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                }
                Text(describe(st))
                if (st.conflict) Text("Another app keeps changing DNS. We stopped re-applying.", fontWeight = FontWeight.Medium)
                st.lastError?.let { Text("Error: $it") }
                if (st.externalChange) Text("Private DNS was changed outside this app.")
            }
        }
        if (!st.permission) PermissionHelp()
        InfoRow("Mode", modeText(st))
        InfoRow("Network", netText(st.net))
        InfoRow("Private DNS now", dnsText(st.actual))
        InfoRow("Provider", st.decision?.desired?.let { providerName(it, st.settings) } ?: "—")
        InfoRow("Protection", if (st.decision?.reason == Reason.CONTROL_OFF) "—" else if (st.decision?.desired?.mode == PrivateDnsMode.OFF && st.assurance == Assurance.CONFIGURED) "None (DNS off)" else when (st.assurance) {
            Assurance.VERIFIED -> "Verified by Android"; Assurance.UNVERIFIABLE_VPN -> "Cannot be verified (VPN)"
            Assurance.FAILED -> "Failed checks"; Assurance.CONFIGURED, Assurance.REACHABLE -> "Configured, not verified"; Assurance.NOT_CONFIGURED -> "Not configured" })
        InfoRow("VPN", if (st.net.vpnActive) "VPN on (left alone)" else "None")
        if (!st.wifiNameReadable && st.net.isWifi) NameAccessCard()

        Text("Mode", style = MaterialTheme.typography.titleMedium)
        val cur = st.override?.mode ?: OperatingMode.AUTOMATIC
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BigButton("Automatic", { vm.setMode(OperatingMode.AUTOMATIC) }, Modifier.weight(1f), cur == OperatingMode.AUTOMATIC)
            BigButton("Protected", { vm.setMode(OperatingMode.PROTECTED) }, Modifier.weight(1f), cur == OperatingMode.PROTECTED)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BigButton("Bypass…", { showTemp = true }, Modifier.weight(1f), cur == OperatingMode.BYPASS)
            BigButton("DNS off", { vm.setMode(OperatingMode.DISABLED) }, Modifier.weight(1f), cur == OperatingMode.DISABLED)
        }
        st.override?.let { o ->
            Text(buildString {
                append("Override: ${o.mode.name.lowercase()}"); append(o.expiresAt?.let { ", ends " + DateUtils.formatDateTime(ctx, it, DateUtils.FORMAT_SHOW_TIME) } ?: ", until you change it")
            }, style = MaterialTheme.typography.bodyMedium)
        }
        HorizontalDivider()
        if (!st.settings.controlEnabled) BigButton("Resume", { vm.resumeControl() }, Modifier.fillMaxWidth(), true)
        else OutlinedButton({ vm.restoreOriginal() }, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = st.permission && original != null) { Text("Restore original") }
        original?.let { Text("Original: ${it.mode ?: "unset"}${it.specifier?.let { s -> " $s" } ?: ""}", style = MaterialTheme.typography.bodySmall) }
    }
    if (showTemp) AlertDialog(onDismissRequest = { showTemp = false }, confirmButton = {}, title = { Text("Bypass for…") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("15 minutes" to 15L, "30 minutes" to 30L, "1 hour" to 60L, "4 hours" to 240L).forEach { (l, m) ->
                BigButton(l, { vm.setMode(OperatingMode.BYPASS, m * 60_000); showTemp = false }, Modifier.fillMaxWidth()) }
            BigButton("Until I turn it off", { vm.setMode(OperatingMode.BYPASS, null); showTemp = false }, Modifier.fillMaxWidth())
        }
    })
}

private fun modeText(st: Status): String = when (st.override?.mode ?: OperatingMode.AUTOMATIC) {
    OperatingMode.AUTOMATIC -> "Automatic"; OperatingMode.PROTECTED -> "Protected (manual)"
    OperatingMode.BYPASS -> "Bypass (manual)"; OperatingMode.DISABLED -> "DNS off (manual)"
}
private fun providerName(c: DnsConfig, s: AppSettings) = when {
    c.mode != PrivateDnsMode.HOSTNAME -> "None"
    c.specifier.equals(s.unfilteredHost, true) -> "AdGuard non-filtering"
    c.specifier.equals(s.familyHost, true) -> "AdGuard family"
    s.filteringIsPersonal -> "AdGuard personal (${c.specifier})" else -> "AdGuard filtering"
}

@Composable private fun InfoRow(k: String, v: String) = Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
    Text(k, color = MaterialTheme.colorScheme.onSurfaceVariant); Spacer(Modifier.width(12.dp)); Text(v, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f, false))
}

@Composable private fun NameAccessCard() {
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    ElevatedCard { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Wi-Fi name hidden", fontWeight = FontWeight.Bold)
        val ctx = LocalContext.current
        val granted = ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
        Text(if (granted) "Location is switched off, so Android hides the Wi-Fi name. Turn it on. We never read your location."
        else "Android needs Location to share the Wi-Fi name. Allow \"only while using\". We never read your location.")
        Button({ if (granted) ctx.startActivity(Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS)) else launcher.launch(Manifest.permission.ACCESS_FINE_LOCATION) }) { Text(if (granted) "Location settings" else "Allow") }
    } }
}

@Composable private fun PermissionHelp() {
    val ctx = LocalContext.current
    val cmd = "adb shell pm grant ${ctx.packageName} android.permission.WRITE_SECURE_SETTINGS"
    ElevatedCard { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Setup needed", fontWeight = FontWeight.Bold)
        Text("Setup needed once. With USB debugging on, run this on a computer:")
        Text(cmd, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
        Text("Then return here.")
        OutlinedButton({ copy(ctx, cmd) }) { Text("Copy command") }
    } }
}

private fun copy(ctx: Context, text: String) { ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("dns", text)) }

// ---------------------------------------------------------------- networks
@Composable private fun NetworksScreen(vm: MainViewModel) {
    val st by vm.status.collectAsStateWithLifecycle()
    val list by vm.trusted.collectAsStateWithLifecycle()
    var adding by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<TrustedNetwork?>(null) }
    Page {
        Text("Trusted Wi-Fi", style = MaterialTheme.typography.headlineSmall)
        Text("Private DNS is off on trusted Wi-Fi. Elsewhere it filters.")
        Button({ adding = true }, Modifier.fillMaxWidth().heightIn(min = 56.dp), enabled = st.net.isWifi && st.net.ssid != null) {
            Icon(Icons.Default.Add, null); Spacer(Modifier.width(8.dp)); Text("Trust current network")
        }
        if (!(st.net.isWifi && st.net.ssid != null)) Text(if (st.net.isWifi) "Wi-Fi name hidden (see Home)." else "Join the Wi-Fi to trust first.", style = MaterialTheme.typography.bodySmall)
        if (list.isEmpty()) Text("No trusted networks yet.")
        list.forEach { t ->
            ElevatedCard(Modifier.fillMaxWidth()) { Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).also { }) {
                    Text(t.name, fontWeight = FontWeight.Bold); Text("SSID ${t.ssid}")
                    Text(if (t.matchBssid) "This router only" else "Any router with this name", style = MaterialTheme.typography.bodySmall)
                    if (t.notes.isNotBlank()) Text(t.notes, style = MaterialTheme.typography.bodySmall)
                }
                Switch(t.enabled, { vm.saveTrusted(t.copy(enabled = it)) })
                IconButton({ editing = t }) { Icon(Icons.Default.Edit, "Edit") }
            } }
        }
    }
    if (adding) NetworkDialog("Trust \"${st.net.ssid}\"", null, st.net.bssid != null, { adding = false }, canFp = st.net.fingerprint != null) { name, bssid, notes, fp ->
        vm.addCurrentNetwork(name, bssid, notes, fp); adding = false }
    editing?.let { t -> NetworkDialog("Edit network", t, true, { editing = null }, canFp = t.fingerprint != null, onDelete = { vm.deleteTrusted(t.id); editing = null }) { name, bssid, notes, fp ->
        vm.saveTrusted(t.copy(name = name.ifBlank { t.ssid }, matchBssid = bssid && t.bssid != null, notes = notes, fpMatch = fp && t.fingerprint != null)); editing = null } }
}

@Composable private fun NetworkDialog(title: String, t: TrustedNetwork?, canBssid: Boolean, onDismiss: () -> Unit, canFp: Boolean = false, onDelete: (() -> Unit)? = null, onOk: (String, Boolean, String, Boolean) -> Unit) {
    var name by remember { mutableStateOf(t?.name ?: "") }
    var bssid by remember { mutableStateOf(t?.matchBssid ?: false) }
    var notes by remember { mutableStateOf(t?.notes ?: "") }
    var fp by remember { mutableStateOf(t?.fpMatch ?: false) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title) },
        confirmButton = { TextButton({ onOk(name, bssid, notes, fp) }) { Text("Save") } },
        dismissButton = { Row { onDelete?.let { TextButton(it) { Text("Delete") } }; TextButton(onDismiss) { Text("Cancel") } } },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Text("This router only"); Text(if (canBssid) "Off = any router with this name" else "Not available here", style = MaterialTheme.typography.bodySmall) }
                Spacer(Modifier.width(8.dp)); Switch(bssid, { bssid = it }, enabled = canBssid)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Text("Also match by router address"); Text(if (canFp) "Works when Android hides the name. Less exact: common router addresses (192.168.x.1) match many networks." else "Not available for this network", style = MaterialTheme.typography.bodySmall) }
                Spacer(Modifier.width(8.dp)); Switch(fp, { fp = it }, enabled = canFp)
            }
            OutlinedTextField(notes, { notes = it }, label = { Text("Notes (optional)") })
        } })
}

// ---------------------------------------------------------------- sites (exceptions)
@Composable private fun SitesScreen(vm: MainViewModel) {
    val list by vm.exceptions.collectAsStateWithLifecycle()
    val sync by vm.sync.collectAsStateWithLifecycle()
    val set by vm.settings.collectAsStateWithLifecycle()
    val hasKey by vm.hasApiKey.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    var adding by remember { mutableStateOf(false) }
    val state = vm.exceptionState(list, sync, set)
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { u ->
        u?.let { ctx.contentResolver.openOutputStream(it)?.use { o -> o.write(vm.exportRulesText().toByteArray()) } } }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        u?.let { vm.importExceptions(ctx.contentResolver.openInputStream(it)?.bufferedReader()?.use { r -> r.readText() }.orEmpty()) } }
    Page {
        Text("Sites", style = MaterialTheme.typography.headlineSmall)
        val (txt, good) = when (state) {
            ExceptionState.NONE -> "No exceptions." to true
            ExceptionState.NOT_SYNCED -> "Not active: not synced yet." to false
            ExceptionState.OUT_OF_DATE -> "Not active: list changed since last sync." to false
            ExceptionState.FAILED -> "Not active: sync failed (${sync.lastError})." to false
            ExceptionState.SYNCED_PUBLIC_HOST -> "Not active: public AdGuard hostname ignores your rules. Set your personal one in Settings." to false
            ExceptionState.ACTIVE -> "Active: confirmed by AdGuard (${DateUtils.getRelativeTimeSpanString(sync.lastSyncAt)})." to true
        }
        ElevatedCard { Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(if (good) Icons.Default.CheckCircle else Icons.Default.Info, null); Spacer(Modifier.width(8.dp)); Text(txt) } }
        Button({ adding = true }, Modifier.fillMaxWidth().heightIn(min = 56.dp)) { Icon(Icons.Default.Add, null); Spacer(Modifier.width(8.dp)); Text("Add website") }
        list.forEach { e ->
            ElevatedCard(Modifier.fillMaxWidth()) { Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(e.domain, fontWeight = FontWeight.Bold)
                    Text((if (e.includeSubdomains) "With subdomains" else "This exact name only") + if (e.description.isNotBlank()) " · ${e.description}" else "", style = MaterialTheme.typography.bodySmall)
                }
                Switch(e.enabled, { vm.saveException(e.copy(enabled = it)) })
                IconButton({ vm.deleteException(e.id) }) { Icon(Icons.Default.Delete, "Delete") }
            } }
        }
        HorizontalDivider()
        if (hasKey && sync.serverId.isNotEmpty()) Button({ vm.syncNow() }, Modifier.fillMaxWidth().heightIn(min = 56.dp), enabled = !busy) { Text(if (busy) "Syncing…" else "Sync to AdGuard") }
        else Text("To sync, add an API key in Settings. Or copy the rules into AdGuard.")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ copy(ctx, vm.exportRulesText()); vm.message.value = "Copied. Paste into AdGuard → Custom rules." }, Modifier.weight(1f)) { Text("Copy rules") }
            OutlinedButton({ export.launch("dns-exceptions.txt") }, Modifier.weight(1f)) { Text("Export") }
            OutlinedButton({ import.launch(arrayOf("text/*")) }, Modifier.weight(1f)) { Text("Import") }
        }
    }
    if (adding) {
        var d by remember { mutableStateOf("") }; var sub by remember { mutableStateOf(true) }; var desc by remember { mutableStateOf("") }
        val valid = d.isBlank() || DomainRules.isValid(d)
        AlertDialog(onDismissRequest = { adding = false }, title = { Text("Add website") },
            confirmButton = { TextButton({ if (vm.addException(d, sub, desc)) adding = false }, enabled = d.isNotBlank() && valid) { Text("Add") } },
            dismissButton = { TextButton({ adding = false }) { Text("Cancel") } },
            text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(d, { d = it }, label = { Text("Domain") }, singleLine = true, isError = !valid,
                    supportingText = { if (!valid) Text("Domain only, e.g. example.com") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                Row(verticalAlignment = Alignment.CenterVertically) { Text("Include subdomains", Modifier.weight(1f)); Switch(sub, { sub = it }) }
                OutlinedTextField(desc, { desc = it }, label = { Text("Description (optional)") }, singleLine = true)
            } })
    }
}

// ---------------------------------------------------------------- diagnostics
@Composable private fun DiagScreen(vm: MainViewModel) {
    val rep by vm.report.collectAsStateWithLifecycle(); val busy by vm.busy.collectAsStateWithLifecycle()
    val st by vm.status.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.runDiagnostics() }
    Page {
        Text("Checks", style = MaterialTheme.typography.headlineSmall)
        Text("Configured = set. Verified = Android confirms it, and a test lookup works.")
        Button({ vm.runDiagnostics() }, Modifier.fillMaxWidth().heightIn(min = 56.dp), enabled = !busy) { Text(if (busy) "Running…" else "Run checks") }
        rep?.let { r ->
            ElevatedCard { Text(when (r.assurance) {
                Assurance.VERIFIED -> "Verified: Android confirms AdGuard."
                Assurance.REACHABLE -> "Reachable: not confirmed in use."
                Assurance.CONFIGURED -> "Configured only, not verified."
                Assurance.FAILED -> "Failed: a check failed."
                Assurance.UNVERIFIABLE_VPN -> "VPN active: AdGuard can't be verified."
                Assurance.NOT_CONFIGURED -> "Not set as intended." }, Modifier.padding(12.dp), fontWeight = FontWeight.Bold) }
            r.checks.forEach { c -> Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                Icon(when (c.result) { Check.PASS -> Icons.Default.CheckCircle; Check.FAIL -> Icons.Default.Cancel; Check.UNKNOWN -> Icons.Default.HelpOutline; Check.NA -> Icons.Default.Info }, c.result.name, Modifier.size(22.dp))
                Spacer(Modifier.width(8.dp)); Column { Text(c.name, fontWeight = FontWeight.Medium); Text(c.detail, style = MaterialTheme.typography.bodySmall) } } }
        }
        Text("Setup permission: " + if (st.permission) "granted" else "MISSING")
    }
}

// ---------------------------------------------------------------- settings
@Composable private fun SettingsScreen(vm: MainViewModel) {
    val s by vm.settings.collectAsStateWithLifecycle(); val sync by vm.sync.collectAsStateWithLifecycle()
    val hasKey by vm.hasApiKey.collectAsStateWithLifecycle(); val servers by vm.servers.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    var key by remember { mutableStateOf("") }
    Page {
        Text("Settings", style = MaterialTheme.typography.headlineSmall)
        Text("DNS provider", style = MaterialTheme.typography.titleMedium)
        HostField("Filtering host (or your personal one)", s.filteringHost) { h -> vm.updateSettings { it.copy(filteringHost = h) } }
        HostField("Bypass host", s.unfilteredHost) { h -> vm.updateSettings { it.copy(unfilteredHost = h) } }
        HostField("Family", s.familyHost) { h -> vm.updateSettings { it.copy(familyHost = h) } }
        ToggleRow("Use Family instead of Filtering", s.useFamily) { v -> vm.updateSettings { it.copy(useFamily = v) } }
        Text("Your exceptions need your personal hostname. Public ones ignore them.", style = MaterialTheme.typography.bodySmall)
        HorizontalDivider()
        Text("Behaviour", style = MaterialTheme.typography.titleMedium)
        ToggleRow("Undo changes by other apps", s.enforceAgainstExternalChange) { v -> vm.updateSettings { it.copy(enforceAgainstExternalChange = v) } }
        ToggleRow("Apply during VPN (advanced)", s.applyDuringVpn) { v -> vm.updateSettings { it.copy(applyDuringVpn = v) } }
        Text("Many VPNs ignore this, so AdGuard may still not apply.", style = MaterialTheme.typography.bodySmall)
        Text("Tile bypass: ${s.tileBypassMinutes} min", Modifier.padding(top = 4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { listOf(15, 30, 60, 240).forEach { m ->
            FilterChip(s.tileBypassMinutes == m, { vm.updateSettings { it.copy(tileBypassMinutes = m) } }, { Text(if (m < 60) "$m m" else "${m / 60} h") }) } }
        HorizontalDivider()
        Text("AdGuard sync (optional)", style = MaterialTheme.typography.titleMedium)
        Text("Get a key in AdGuard → Settings → API keys. Stored encrypted.", style = MaterialTheme.typography.bodySmall)
        if (hasKey) {
            Text("Key saved.", fontWeight = FontWeight.Medium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ vm.loadServers() }, enabled = !busy) { Text("Test connection") }
                OutlinedButton({ vm.clearApiKey() }) { Text("Remove key") } }
            servers.forEach { sv -> FilterChip(sync.serverId == sv.id, { vm.chooseServer(sv) }, { Text(sv.name.ifBlank { sv.id }) }) }
            if (sync.serverId.isNotEmpty()) Text("Server: ${sync.serverName.ifBlank { sync.serverId }}")
            Text("Rules apply to every device on this server. Your other rules stay.", style = MaterialTheme.typography.bodySmall)
        } else {
            OutlinedTextField(key, { key = it }, label = { Text("API key") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false))
            Button({ vm.saveApiKey(key); key = "" }, enabled = key.isNotBlank()) { Text("Save key") }
        }
        HorizontalDivider()
        HorizontalDivider()
        UpdateSection()
        Text("DNS Controller ${BuildConfig.VERSION_NAME}. No analytics. Data goes only to AdGuard when you sync.", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable private fun ToggleRow(label: String, v: Boolean, on: (Boolean) -> Unit) =
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { Text(label, Modifier.weight(1f)); Switch(v, on) }

@Composable private fun HostField(label: String, value: String, onCommit: (String) -> Unit) {
    var t by remember(value) { mutableStateOf(value) }
    // Saved only when the field loses focus and holds a valid hostname: never half-typed values.
    OutlinedTextField(t, { t = it },
        label = { Text(label) }, singleLine = true, isError = !DomainRules.isValid(t),
        modifier = Modifier.fillMaxWidth().onFocusChanged { if (!it.isFocused && DomainRules.isValid(t) && t.trim().lowercase() != value) onCommit(DomainRules.normalize(t)!!) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
}

@Composable private fun UpdateSection() {
    val ctx = LocalContext.current
    val up = (ctx.applicationContext as app.dnscontroller.DnsApp).updater
    val st = up.state
    Text("Updates", style = MaterialTheme.typography.titleMedium)
    Text("Version ${up.installedVersion}")
    when (st) {
        is app.dnscontroller.update.UpdateState.Idle -> OutlinedButton({ up.check() }) { Text("Check for updates") }
        is app.dnscontroller.update.UpdateState.Checking -> Text("Checking…")
        is app.dnscontroller.update.UpdateState.UpToDate -> { Text("You have the newest version."); OutlinedButton({ up.check() }) { Text("Check again") } }
        is app.dnscontroller.update.UpdateState.Available -> { Text("Version ${st.version} is available."); if (st.notes.isNotBlank()) Text(st.notes, style = MaterialTheme.typography.bodySmall, maxLines = 6); Button({ up.download() }) { Text("Download") } }
        is app.dnscontroller.update.UpdateState.Downloading -> Text("Downloading ${st.percent}%")
        is app.dnscontroller.update.UpdateState.Ready -> { Text("Version ${st.version} downloaded and checked."); Button({ up.install(ctx) }) { Text("Install") } }
        is app.dnscontroller.update.UpdateState.Installing -> Text("Waiting for Android to confirm…")
        is app.dnscontroller.update.UpdateState.NeedsPermission -> {
            Text(if (st.opened) "Allow DNS Controller to install apps, come back, then tap Install." else "Android needs you to allow this app to install updates.")
            Button({ up.install(ctx) }) { Text(if (st.opened) "Install" else "Allow") }
        }
        is app.dnscontroller.update.UpdateState.Failed -> { Text(st.reason); OutlinedButton({ up.reset() }) { Text("OK") } }
    }
    Text("Used only when you tap. Your settings are kept.", style = MaterialTheme.typography.bodySmall)
}
