package app.dnscontroller.system

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.LinkProperties
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import app.dnscontroller.core.*
import app.dnscontroller.data.AndroidSecureSettings
import app.dnscontroller.data.AppStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class Status(
    val net: NetworkSnapshot = NetworkSnapshot(),
    val decision: Decision? = null,
    val actual: DnsConfig? = null,
    val permission: Boolean = true,
    val assurance: Assurance = Assurance.NOT_CONFIGURED,
    val os: OsDnsState? = null,
    val override: Override? = null,
    val settings: AppSettings = AppSettings(),
    val wifiNameReadable: Boolean = true,
    val lastError: String? = null,
    val externalChange: Boolean = false,
    /** Another app keeps changing Private DNS; we stopped re-applying. */
    val conflict: Boolean = false,
    val evaluatedAt: Long = 0,
)

/** Reads state, decides with [PolicyEngine], applies through [PrivateDnsController]. All triggers funnel into [evaluateNow]. */
class Coordinator(private val ctx: Context, val store: AppStore, private val clock: Clock = SystemClock) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mutex = Mutex()
    val controller = PrivateDnsController(AndroidSecureSettings(ctx), store)
    val reader = NetworkReader(ctx)
    val verifier = Verifier(ctx)
    private val cm = ctx.getSystemService(ConnectivityManager::class.java)
    private val alarms = ctx.getSystemService(AlarmManager::class.java)

    private val _status = MutableStateFlow(Status(permission = controller.hasPermission()))
    val status: StateFlow<Status> = _status

    private var pending: Job? = null
    private var lastDesired: DnsConfig? = null
    private var lastApplied: DnsConfig? = null
    private val applyTimes = ArrayDeque<Long>()
    private val settleMs = 1200L
    private val alerts = Alerts(ctx)
    private var alertJob: Job? = null
    private var alerted = false

    /** Schedule one evaluation after a short settle time. Triggers during the wait are absorbed: no rapid switching. */
    fun requestEvaluate(): Job {
        pending?.takeIf { it.isActive }?.let { return it }
        return scope.launch { delay(settleMs); evaluateNow() }.also { pending = it }
    }

    suspend fun evaluateNow() = mutex.withLock {
        val now = clock.now()
        val s = store.settingsNow()
        var ov = store.overrideNow()
        if (ov != null && (ov.isExpired(now) || ov.mode == OperatingMode.AUTOMATIC)) { // expiry: return to automatic
            ov = null; store.setOverride(null); cancelExpiry()
        }
        ov?.expiresAt?.let { scheduleExpiry(it) }
        val net = reader.snapshot()
        val d = PolicyEngine.decide(s, net, store.trustedNow(), ov, now)
        val perm = controller.hasPermission()
        var err: String? = null; var external = false; var conflict = false
        var desired = d.desired
        // A VPN started while we had Private DNS off for a trusted Wi-Fi: undo our own change, leave the VPN alone.
        if (desired == null && d.reason == Reason.VPN_EXTERNAL_DNS && lastApplied?.mode == PrivateDnsMode.OFF && controller.current()?.mode == PrivateDnsMode.OFF)
            desired = DnsConfig.host(s.protectedHost)
        if (desired != null && perm) {
            val actualBefore = controller.current()
            val changedTarget = lastDesired == null || !lastDesired!!.sameAs(desired)
            if (!desired.sameAs(actualBefore)) {
                if (changedTarget || s.enforceAgainstExternalChange) {
                    applyTimes.addLast(now); while (applyTimes.isNotEmpty() && now - applyTimes.first() > 60_000) applyTimes.removeFirst()
                    if (!changedTarget && applyTimes.size > 4) conflict = true // something keeps undoing us
                    else when (val r = controller.apply(desired)) {
                        is ApplyResult.Applied -> { lastApplied = desired; if (!changedTarget) external = true }
                        is ApplyResult.Failed -> err = r.message
                        ApplyResult.NoPermission -> {}
                        else -> if (!changedTarget) external = true
                    }
                } else external = true
            }
            lastDesired = desired
        } else if (desired == null) lastDesired = null
        if (desired != null && desired.sameAs(controller.current())) lastApplied = desired
        publish(net, if (desired != null && d.desired == null) Decision(desired, Reason.VPN_EXTERNAL_DNS) else d, ov, s, perm, err, external, conflict)
        learnFingerprints(net)
        handleAlert()
        DnsWidget.update(ctx, _status.value)
        // The OS needs a moment to validate a new hostname; re-read its verdict once.
        scope.launch { delay(2500); refreshOnly() }
    }

    private suspend fun publish(net: NetworkSnapshot, d: Decision, ov: Override?, s: AppSettings, perm: Boolean, err: String?, ext: Boolean, conflict: Boolean) {
        val actual = controller.current()
        val os = verifier.osState()
        val a = VerdictLogic.assurance(d.desired, actual, os, Check.UNKNOWN, Check.UNKNOWN, net.vpnActive, s.applyDuringVpn, osOnly = true)
        _status.value = Status(net, d, actual, perm, a, os, ov, s, reader.canReadWifiName(), err, ext, conflict, clock.now())
    }

    /** While the name is visible, remember each matching network's address fingerprint (used only if the person opts in). */
    private suspend fun learnFingerprints(net: NetworkSnapshot) {
        val fp = net.fingerprint ?: return; val ssid = TrustedMatcher.norm(net.ssid).takeIf { it.isNotEmpty() } ?: return
        val list = store.trustedNow()
        if (list.none { TrustedMatcher.norm(it.ssid) == ssid && it.fingerprint == null }) return
        store.setTrusted(list.map { if (TrustedMatcher.norm(it.ssid) == ssid && it.fingerprint == null) it.copy(fingerprint = fp) else it })
    }

    /** Notify only if the problem is still there after a wait, so normal switching never alerts. */
    private fun handleAlert() {
        val st = _status.value
        val kind = StatusKind.of(st)
        val bad = kind == StatusKind.DNS_FAILURE || (kind == StatusKind.PERMISSION_MISSING && st.settings.controlEnabled && st.settings.onboarded)
        if (!bad || !st.settings.alertOnFailure) { alertJob?.cancel(); if (alerted) { alerts.clear(); alerted = false }; return }
        if (alerted || alertJob?.isActive == true) return
        alertJob = scope.launch {
            delay(25_000); refreshOnly()
            val now = StatusKind.of(_status.value)
            if (now == StatusKind.DNS_FAILURE || now == StatusKind.PERMISSION_MISSING) { alerts.show(now); alerted = true }
        }
    }

    /** Re-read system state without applying anything. */
    suspend fun refreshOnly() {
        val cur = _status.value
        val d = cur.decision ?: return
        val actual = controller.current(); val os = verifier.osState()
        val a = VerdictLogic.assurance(d.desired, actual, os, Check.UNKNOWN, Check.UNKNOWN, cur.net.vpnActive, cur.settings.applyDuringVpn, osOnly = true)
        _status.value = cur.copy(actual = actual, os = os, assurance = a, permission = controller.hasPermission())
        if (alerted && StatusKind.of(_status.value).healthy) { alerts.clear(); alerted = false }
    }

    // ---- user actions ----
    suspend fun setMode(mode: OperatingMode, durationMs: Long? = null) {
        val exp = if (mode == OperatingMode.AUTOMATIC) null else durationMs?.let { clock.now() + it }
        store.setOverride(if (mode == OperatingMode.AUTOMATIC) null else Override(mode, exp))
        if (mode == OperatingMode.AUTOMATIC) cancelExpiry()
        if (!store.settingsNow().controlEnabled) store.setSettings(store.settingsNow().copy(controlEnabled = true))
        evaluateNow()
    }

    suspend fun restoreOriginal(): ApplyResult {
        val r = mutex.withLock {
            store.setSettings(store.settingsNow().copy(controlEnabled = false)) // stop managing, or we would undo the restore
            controller.restoreOriginal()
        }
        evaluateNow(); return r
    }

    suspend fun resumeControl() { store.setSettings(store.settingsNow().copy(controlEnabled = true)); evaluateNow() }

    // ---- expiry alarm ----
    private fun expiryIntent() = PendingIntent.getBroadcast(ctx, 2, Intent(ctx, OverrideExpiryReceiver::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    private fun scheduleExpiry(at: Long) {
        val pi = expiryIntent()
        if (alarms.canScheduleExactAlarms()) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
    }
    private fun cancelExpiry() = alarms.cancel(expiryIntent())

    // ---- registration ----
    private var registered = false
    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { requestEvaluate() }
        override fun onLost(network: Network) { requestEvaluate() }
        override fun onCapabilitiesChanged(network: Network, c: NetworkCapabilities) { requestEvaluate() }
        override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) { scope.launch { delay(800); refreshOnly() } }
    }
    private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) { requestEvaluate() } // externally modified Private DNS
    }

    /** In-process callbacks for a live UI plus a persistent, process-independent registration. Idempotent. */
    fun start() {
        if (!registered) {
            registered = true
            cm.registerDefaultNetworkCallback(callback)
            val cr = ctx.contentResolver
            cr.registerContentObserver(Settings.Global.getUriFor(PrivateDnsController.KEY_MODE), false, observer)
            cr.registerContentObserver(Settings.Global.getUriFor(PrivateDnsController.KEY_SPECIFIER), false, observer)
        }
        registerPersistent()
        requestEvaluate()
    }

    /** The system delivers these to NetworkChangeReceiver even when our process was killed. Needs re-registering after boot/update. */
    fun registerPersistent() {
        val pi = PendingIntent.getBroadcast(ctx, 1, Intent(ctx, NetworkChangeReceiver::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
        val req = NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build()
        try { cm.registerNetworkCallback(req, pi) } catch (e: Exception) { /* too many callbacks or revoked; the in-process one still works */ }
    }
}
