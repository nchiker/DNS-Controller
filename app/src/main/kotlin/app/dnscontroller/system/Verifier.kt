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
data class OsDnsState(val privateDnsActive: Boolean, val serverName: String?)

/** Outcome levels. Only VERIFIED may be shown as "protection active". */
enum class Assurance { NOT_CONFIGURED, CONFIGURED, REACHABLE, VERIFIED, FAILED, UNVERIFIABLE_VPN }

object VerdictLogic {
    /**
     * VERIFIED needs: OS reports Private DNS active for exactly our hostname, the hostname completes a TLS handshake,
     * and resolution works. Configured-only is never VERIFIED.
     */
    fun assurance(
        expected: DnsConfig?, actual: DnsConfig?, os: OsDnsState?, tls: Check, resolves: Check, vpn: Boolean, applyDuringVpn: Boolean,
        /** Quick mode (Home): Android's own validated report is enough; it only sets the server name after a successful TLS validation. */
        osOnly: Boolean = false,
    ): Assurance {
        if (expected == null) return Assurance.NOT_CONFIGURED
        if (!expected.sameAs(actual)) return Assurance.NOT_CONFIGURED
        if (expected.mode == PrivateDnsMode.OFF) return Assurance.CONFIGURED
        if (vpn && !applyDuringVpn) return Assurance.UNVERIFIABLE_VPN
        if (resolves == Check.FAIL || tls == Check.FAIL) return Assurance.FAILED
        val osMatches = os?.privateDnsActive == true &&
            (expected.mode != PrivateDnsMode.HOSTNAME || os.serverName.equals(expected.specifier, true))
        if (osMatches && osOnly) return Assurance.VERIFIED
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
        return OsDnsState(lp.isPrivateDnsActive, lp.privateDnsServerName)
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
            CheckResult("DoT handshake to $host:853", Check.PASS, "TLS handshake and certificate OK")
        } catch (e: Exception) {
            CheckResult("DoT handshake to $host:853", Check.FAIL, e.javaClass.simpleName)
        }
    }

    suspend fun resolve(name: String): Pair<List<InetAddress>?, String> = withContext(Dispatchers.IO) {
        try { InetAddress.getAllByName(name).toList() to "ok" } catch (e: Exception) { null to e.javaClass.simpleName }
    }

    data class Report(val checks: List<CheckResult>, val assurance: Assurance)

    suspend fun full(expected: DnsConfig?, actual: DnsConfig?, net: NetworkSnapshot, trustedName: String?, applyDuringVpn: Boolean): Report {
        val out = ArrayList<CheckResult>()
        out += CheckResult("Private DNS configured", if (expected != null && expected.sameAs(actual)) Check.PASS else Check.FAIL,
            "expected ${expected ?: "(no change)"}, system has ${actual ?: "unknown"}")
        out += CheckResult("Current network trusted", Check.NA, trustedName?.let { "Trusted: $it" } ?: if (net.isWifi) "Not a trusted network" else "Not Wi-Fi")
        out += CheckResult("VPN", Check.NA, if (net.vpnActive) "External VPN active" else "No VPN")
        val os = osState()
        out += CheckResult("Android reports Private DNS in use",
            when { os == null -> Check.UNKNOWN; os.privateDnsActive -> Check.PASS; else -> Check.FAIL },
            os?.let { "active=${it.privateDnsActive}, server=${it.serverName ?: "-"}" } ?: "no active network")
        var tls = Check.NA; var res = Check.NA
        val host = expected?.takeIf { it.mode == PrivateDnsMode.HOSTNAME }?.specifier
        if (host != null) { val r = tlsReachable(host); out += r; tls = r.result }
        val (a, why) = resolve("example.com")
        res = if (a != null) Check.PASS else Check.FAIL
        out += CheckResult("DNS resolution (example.com)", res, if (a != null) a.joinToString { it.hostAddress ?: "?" } else why)
        // Filtering probe: only meaningful when we expect filtering.
        out += CheckResult("Filtering probe (ad.doubleclick.net)", Check.UNKNOWN, "informational").let {
            val (ad, w) = resolve("ad.doubleclick.net")
            val blocked = VerdictLogic.looksBlocked(ad)
            it.copy(result = if (host != null && host.equals(app.dnscontroller.core.Defaults.UNFILTERED, true)) Check.NA else if (blocked) Check.PASS else Check.UNKNOWN,
                detail = if (blocked) "blocked/unspecified (${ad?.joinToString { a2 -> a2.hostAddress ?: "?" } ?: w}); consistent with filtering" else "resolved normally; this hostname may not filter this domain")
        }
        if (net.vpnActive) out += CheckResult("VPN DNS conflict", if (os?.privateDnsActive == true) Check.PASS else Check.UNKNOWN,
            if (applyDuringVpn) "Private DNS applied during VPN; the VPN's own DNS may still take precedence" else "Respecting the VPN's DNS; AdGuard cannot be verified")
        return Report(out, VerdictLogic.assurance(expected, actual, os, tls, res, net.vpnActive, applyDuringVpn))
    }
}
