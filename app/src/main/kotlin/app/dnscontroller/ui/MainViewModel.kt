package app.dnscontroller.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.dnscontroller.DnsApp
import app.dnscontroller.core.*
import app.dnscontroller.data.AdGuardApi
import app.dnscontroller.data.SyncState
import app.dnscontroller.system.Verifier
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.util.UUID

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val a = app as DnsApp
    val coordinator = a.coordinator
    private val store = a.store
    private val api = AdGuardApi()

    val status = coordinator.status
    val trusted = store.trusted.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val exceptions = store.exceptions.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val settings = store.settings.stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())
    val sync = store.sync.stateIn(viewModelScope, SharingStarted.Eagerly, SyncState())
    val hasApiKey = store.hasApiKey.stateIn(viewModelScope, SharingStarted.Eagerly, false)
    val original = store.original.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val message = MutableStateFlow<String?>(null)
    val servers = MutableStateFlow<List<AdGuardApi.Server>>(emptyList())
    val report = MutableStateFlow<Verifier.Report?>(null)
    val busy = MutableStateFlow(false)

    fun refresh() = viewModelScope.launch { coordinator.evaluateNow() }
    fun setMode(m: OperatingMode, durMs: Long? = null) = viewModelScope.launch { coordinator.setMode(m, durMs) }
    fun restoreOriginal() = viewModelScope.launch {
        message.value = when (val r = coordinator.restoreOriginal()) {
            ApplyResult.Applied -> "Original Private DNS settings restored. DNS Controller is now paused."
            ApplyResult.Unchanged -> "Nothing to restore: no original settings were saved. Control is paused."
            ApplyResult.NoPermission -> "Cannot restore: WRITE_SECURE_SETTINGS is missing."
            is ApplyResult.Failed -> "Restore failed: ${r.message}"
        }
    }
    fun resumeControl() = viewModelScope.launch { coordinator.resumeControl() }

    fun updateSettings(f: (AppSettings) -> AppSettings) = viewModelScope.launch {
        store.setSettings(f(store.settingsNow()).let {
            it.copy(filteringHost = it.filteringHost.trim().lowercase(), unfilteredHost = it.unfilteredHost.trim().lowercase(), familyHost = it.familyHost.trim().lowercase())
        }); coordinator.evaluateNow()
    }

    // ---- trusted networks ----
    fun addCurrentNetwork(name: String, matchBssid: Boolean, notes: String, fpMatch: Boolean = false): Boolean {
        val n = status.value.net
        val ssid = n.ssid ?: return false
        viewModelScope.launch {
            store.setTrusted(store.trustedNow() + TrustedNetwork(UUID.randomUUID().toString(), name.ifBlank { ssid }, ssid, if (matchBssid) n.bssid else null, matchBssid && n.bssid != null, true, notes, n.fingerprint, fpMatch && n.fingerprint != null))
            coordinator.evaluateNow()
        }
        return true
    }
    fun saveTrusted(t: TrustedNetwork) = viewModelScope.launch { store.setTrusted(store.trustedNow().map { if (it.id == t.id) t else it }); coordinator.evaluateNow() }
    fun deleteTrusted(id: String) = viewModelScope.launch { store.setTrusted(store.trustedNow().filter { it.id != id }); coordinator.evaluateNow() }

    // ---- exceptions ----
    fun addException(domain: String, sub: Boolean, desc: String): Boolean {
        val d = DomainRules.normalize(domain) ?: return false
        viewModelScope.launch { store.setExceptions(store.exceptionsNow() + ExceptionEntry(UUID.randomUUID().toString(), d, sub, true, desc)) }
        return true
    }
    fun saveException(e: ExceptionEntry) = viewModelScope.launch { store.setExceptions(store.exceptionsNow().map { if (it.id == e.id) e else it }) }
    fun deleteException(id: String) = viewModelScope.launch { store.setExceptions(store.exceptionsNow().filter { it.id != id }) }
    fun importExceptions(text: String) = viewModelScope.launch {
        val (ok, bad) = DomainRules.parseImport(text)
        val have = store.exceptionsNow().map { it.domain to it.includeSubdomains }.toSet()
        val fresh = ok.filter { (it.domain to it.includeSubdomains) !in have }
        store.setExceptions(store.exceptionsNow() + fresh)
        message.value = "Imported ${fresh.size} domain(s)" + (if (bad.isNotEmpty()) "; ${bad.size} invalid line(s) skipped: ${bad.take(3).joinToString()}" else "")
    }
    fun exportRulesText(): String = DomainRules.rules(exceptions.value).joinToString("\n")

    // ---- AdGuard sync ----
    fun saveApiKey(k: String) = viewModelScope.launch { store.setApiKey(k); message.value = "API key saved (encrypted with the Android Keystore)." }
    fun clearApiKey() = viewModelScope.launch { store.setApiKey(null); servers.value = emptyList(); store.setSync(SyncState()); message.value = "API key removed." }

    fun loadServers() = viewModelScope.launch {
        val key = store.apiKey() ?: run { message.value = "Enter an API key first."; return@launch }
        busy.value = true
        message.value = try {
            val l = api.servers(key); servers.value = l
            val cur = store.sync.first()
            if (cur.serverId.isEmpty() && l.size == 1) store.setSync(cur.copy(serverId = l[0].id, serverName = l[0].name))
            "Connected. ${l.size} DNS server(s) found."
        } catch (e: AdGuardApi.ApiException) { e.message } finally { busy.value = false }
    }
    fun chooseServer(s: AdGuardApi.Server) = viewModelScope.launch { store.setSync(store.sync.first().copy(serverId = s.id, serverName = s.name, verifiedHash = "")) }

    fun syncNow() = viewModelScope.launch {
        val key = store.apiKey() ?: run { message.value = "Enter an API key first."; return@launch }
        val cur = store.sync.first()
        if (cur.serverId.isEmpty()) { message.value = "Choose a DNS server first."; return@launch }
        busy.value = true
        try {
            val r = api.sync(key, cur.serverId, store.exceptionsNow())
            store.setSync(cur.copy(lastSyncAt = System.currentTimeMillis(), verifiedHash = r.verifiedHash, lastError = ""))
            message.value = "Synced and verified: ${r.rulesPushed} rule(s) read back from AdGuard."
        } catch (e: AdGuardApi.ApiException) {
            store.setSync(cur.copy(lastError = e.message.orEmpty(), verifiedHash = "")); message.value = "Sync failed: ${e.message}"
        } finally { busy.value = false }
    }

    /** "Active" only if the read-back hash matches the current list AND our filtering hostname is the personal one. */
    fun exceptionState(ex: List<ExceptionEntry>, s: SyncState, set: AppSettings): ExceptionState = when {
        ex.none { it.enabled } -> ExceptionState.NONE
        s.lastError.isNotEmpty() -> ExceptionState.FAILED
        s.verifiedHash.isEmpty() -> ExceptionState.NOT_SYNCED
        s.verifiedHash != AdGuardApi.hash(DomainRules.rules(ex)) -> ExceptionState.OUT_OF_DATE
        !set.filteringIsPersonal -> ExceptionState.SYNCED_PUBLIC_HOST
        else -> ExceptionState.ACTIVE
    }

    fun runDiagnostics() = viewModelScope.launch {
        busy.value = true
        try {
            coordinator.evaluateNow()
            val st = coordinator.status.value
            report.value = coordinator.verifier.full(st.decision?.desired, st.actual, st.net, st.decision?.trusted?.name, st.settings.applyDuringVpn)
        } finally { busy.value = false }
    }
}

enum class ExceptionState { NONE, NOT_SYNCED, OUT_OF_DATE, FAILED, SYNCED_PUBLIC_HOST, ACTIVE }
