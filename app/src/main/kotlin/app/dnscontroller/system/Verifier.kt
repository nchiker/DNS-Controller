package app.dnscontroller.system

import android.content.Context
import android.net.ConnectivityManager
import app.dnscontroller.core.DnsConfig
import app.dnscontroller.core.NetworkSnapshot
import app.dnscontroller.core.PrivateDnsMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.InetAddress
import java.net.InetSocketAddress
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

enum class Check { PASS, FAIL, UNKNOWN, NA }
data class CheckResult(val name: String, val result: Check, val detail: String)

/** What the OS says about the active network's Private DNS. */
data class OsDnsState(val privateDnsActive: Boolean, val serverName: String?, /** Network validated by Android (includes the private DNS probe in strict mode). */ val validated: Boolean = true)

/** Outcome levels. Only VERIFIED may be shown as "protection active". */
enum class Assurance { NOT_CONFIGURED, CONFIGURED, REACHABLE, VERIFIED, FAILED, UNVERIFIABLE_VPN }

object VerdictLogic {
    /**
     * VERIFIED needs: OS reports Private DNS active for exactly our hostname, the hostname completes a TLS handshake,
     * and resolution works. Configured-only is never VERIFIED.
     */
    fun assurance(
        expected: DnsConfig?, actual: DnsConfig?, os: OsDnsState?, tls: Check, resolves: Check, vpn: Boolean, applyDuringVpn: Boolean,
        /** Quick mode (Home): Android's report AND a validated network (a mistyped or unreachable host leaves the network unvalidated). */
        osOnly: Boolean = false,
    ): Assurance {
        if (expected == null) return Assurance.NOT_CONFIGURED
        if (!expected.sameAs(actual)) return Assurance.NOT_CONFIGURED
        if (expected.mode == PrivateDnsMode.OFF) return Assurance.CONFIGURED
        if (vpn && !applyDuringVpn) return Assurance.UNVERIFIABLE_VPN
        if (resolves == Check.FAIL || tls == Check.FAIL) return Assurance.FAILED
        val osMatches = os?.privateDnsActive == true &&
            (expected.mode != PrivateDnsMode.HOSTNAME || os.serverName.equals(expected.specifier, true))
        if (osMatches && osOnly) return if (os?.validated == true) Assurance.VERIFIED else Assurance.FAILED
        if (osOnly && os != null && !os.validated) return Assurance.FAILED  // e.g. mistyped host: OS drops the active report and leaves the network unvalidated
        if (osMatches && tls == Check.PASS && resolves == Check.PASS) return Assurance.VERIFIED
        if (tls == Check.PASS) return Assurance.REACHABLE
        return Assurance.CONFIGURED
    }

    /** A "blocked" answer for a known ad domain: lookup failure or an unspecified/loopback address. */
    fun looksBlocked(addrs: List<InetAddress>?): Boolean =
        addrs == null || addrs.all { it.isAnyLocalAddress || it.isLoopbackAddress }
}

class Verifier(private val ctx: Context) {
    private val cm = ctx.getSystemService(ConnectivityManager::class.java)

    /** Cheap: reads only OS state. Safe to call after every change. */
    fun osState(): OsDnsState? {
        val n = cm.activeNetwork ?: return null
        val lp = cm.getLinkProperties(n) ?: return null
        val validated = cm.getNetworkCapabilities(n)?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        return OsDnsState(lp.isPrivateDnsActive, lp.privateDnsServerName, validated)
    }

    suspend fun tlsReachable(host: String, timeoutMs: Int = 4000): CheckResult = withContext(Dispatchers.IO) {
        try {
            val s = SSLSocketFactory.getDefault().createSocket() as SSLSocket
            s.use {
                it.soTimeout = timeoutMs
                it.connect(InetSocketAddress(host, 853), timeoutMs)
                val p = it.sslParameters; p.endpointIdentificationAlgorithm = "HTTPS"; it.sslParameters = p
                it.startHandshake()
            }
            CheckResult("Secure connection to $host", Check.PASS, "Certificate OK")
        } catch (e: Exception) {
            CheckResult("Secure connection to $host", Check.FAIL, "Could not connect")
        }
    }

    suspend fun resolve(name: String): Pair<List<InetAddress>?, String> = withContext(Dispatchers.IO) {
        try { InetAddress.getAllByName(name).toList() to "ok" } catch (e: Exception) { null to e.javaClass.simpleName }
    }

    data class Report(val checks: List<CheckResult>, val assurance: Assurance)

    suspend fun full(expected: DnsConfig?, actual: DnsConfig?, net: NetworkSnapshot, trustedName: String?, applyDuringVpn: Boolean): Report {
        val out = ArrayList<CheckResult>()
        fun plain(c: DnsConfig?) = when (c?.mode) { null -> "unknown"; PrivateDnsMode.OFF -> "off"; PrivateDnsMode.OPPORTUNISTIC -> "automatic"; PrivateDnsMode.HOSTNAME -> c.specifier ?: "?" }
        out += CheckResult("Private DNS as planned", if (expected != null && expected.sameAs(actual)) Check.PASS else Check.FAIL,
            if (expected == null) "No change planned. Now: ${plain(actual)}." else "Planned: ${plain(expected)}. Now: ${plain(actual)}.")
        out += CheckResult("Network trusted", Check.NA, trustedName?.let { "Trusted: $it" } ?: if (net.isWifi) "Not trusted" else "Not Wi-Fi")
        out += CheckResult("VPN", Check.NA, if (net.vpnActive) "On" else "Off")
        val os = osState()
        if (expected?.mode == PrivateDnsMode.OFF) {
            // Intended "off": nothing to confirm; only a surprise (Android says it IS active) is a problem.
            out += CheckResult("Private DNS is off", when { os == null -> Check.UNKNOWN; os.privateDnsActive -> Check.FAIL; else -> Check.PASS },
                if (os?.privateDnsActive == true) "Android reports it active (server ${os.serverName ?: "-"})" else "Off, as intended here")
        } else out += CheckResult("Android confirms Private DNS",
            when { os == null -> Check.UNKNOWN; os.privateDnsActive -> Check.PASS; else -> Check.FAIL },
            os?.let { "Active: ${if (it.privateDnsActive) "yes" else "no"}, server ${it.serverName ?: "-"}" } ?: "no active network")
        var tls = Check.NA; var res = Check.NA
        val host = expected?.takeIf { it.mode == PrivateDnsMode.HOSTNAME }?.specifier
        if (host != null) { val r = tlsReachable(host); out += r; tls = r.result }
        val (a, why) = resolve("example.com")
        res = if (a != null) Check.PASS else Check.FAIL
        out += CheckResult("Lookup works (example.com)", res, if (a != null) a.joinToString { it.hostAddress ?: "?" } else why)
        // Filtering probe: only meaningful when we expect filtering.
        out += CheckResult("Ad-blocking test", Check.UNKNOWN, "informational").let {
            val (ad, w) = resolve("doubleclick.net")
            val blocked = VerdictLogic.looksBlocked(ad)
            it.copy(result = if (host != null && host.equals(app.dnscontroller.core.Defaults.UNFILTERED, true)) Check.NA else if (blocked) Check.PASS else Check.UNKNOWN,
                detail = if (host == null) (if (blocked) "Ad blocked by this network's own DNS" else "Ad not blocked by this network's DNS") else if (blocked) "Ad blocked (consistent with filtering)" else "Not blocked. If you just switched provider, Android may keep the old answer for a few minutes: run again later.")
        }
        if (net.vpnActive) out += CheckResult("VPN and DNS", if (os?.privateDnsActive == true) Check.PASS else Check.UNKNOWN,
            if (applyDuringVpn) "Applied, but VPN DNS may win" else "VPN DNS used; AdGuard can't be verified")
        return Report(out, VerdictLogic.assurance(expected, actual, os, tls, res, net.vpnActive, applyDuringVpn))
    }
}
