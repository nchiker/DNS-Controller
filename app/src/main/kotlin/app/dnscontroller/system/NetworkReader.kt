package app.dnscontroller.system

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import app.dnscontroller.core.NetworkSnapshot
import app.dnscontroller.core.Transport

/** Pure decision on raw transport facts, separated from Android calls for testing. */
object TransportPicker {
    data class Net(val wifi: Boolean, val cellular: Boolean, val vpn: Boolean, val internet: Boolean, val validated: Boolean, val other: Boolean = false)

    /** VPN presence plus the best physical transport: Wi-Fi over cellular, validated first. */
    fun pick(nets: List<Net>): Pair<Transport, Boolean> {
        val vpn = nets.any { it.vpn }
        val phys = nets.filter { !it.vpn && it.internet }
        fun best(f: (Net) -> Boolean) = phys.filter(f).let { l -> l.firstOrNull { it.validated } ?: l.firstOrNull() }
        // A Wi-Fi that is merely associated (no working internet) must not count while another network carries the traffic.
        val wifi = best { it.wifi }; val cell = best { it.cellular }
        val t = when {
            wifi?.validated == true -> Transport.WIFI
            cell?.validated == true -> Transport.CELLULAR
            wifi != null -> Transport.WIFI
            cell != null -> Transport.CELLULAR
            phys.isNotEmpty() -> Transport.OTHER
            else -> Transport.NONE
        }
        return t to vpn
    }
}

/** Reads the current network state on demand. No polling: callers invoke it from callbacks. */
class NetworkReader(private val ctx: Context) {
    private val cm = ctx.getSystemService(ConnectivityManager::class.java)
    private val wm = ctx.applicationContext.getSystemService(WifiManager::class.java)

    @SuppressLint("MissingPermission")
    fun snapshot(): NetworkSnapshot {
        val entries = cm.allNetworks.mapNotNull { n -> cm.getNetworkCapabilities(n)?.let { n to it } }
        val nets = entries.map { (_, c) ->
            TransportPicker.Net(
                wifi = c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
                cellular = c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR),
                vpn = c.hasTransport(NetworkCapabilities.TRANSPORT_VPN),
                internet = c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
                validated = c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
            )
        }
        val (transport, vpn) = TransportPicker.pick(nets)
        var ssid: String? = null; var bssid: String? = null; var fp: String? = null
        if (transport == Transport.WIFI) {
            val wifiCaps = entries.firstOrNull { (_, c) -> c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !c.hasTransport(NetworkCapabilities.TRANSPORT_VPN) }
            val info = wifiInfo(wifiCaps?.second)
            fp = wifiCaps?.first?.let { fingerprint(it) }
            ssid = clean(info?.ssid); bssid = info?.bssid?.takeIf { it != "02:00:00:00:00:00" && it.isNotBlank() }
            if (ssid == null) bssid = null
        }
        return NetworkSnapshot(transport, vpn, ssid, bssid, fp)
    }

    /** Default gateway plus the local IPv4 subnet. Needs no location permission. */
    private fun fingerprint(n: Network): String? {
        val lp = cm.getLinkProperties(n) ?: return null
        val gw = lp.routes.firstOrNull { it.isDefaultRoute && it.gateway is java.net.Inet4Address }?.gateway?.hostAddress ?: return null
        val la = lp.linkAddresses.firstOrNull { it.address is java.net.Inet4Address } ?: return null
        val raw = la.address.address
        var bits = la.prefixLength; val net = raw.copyOf()
        for (i in net.indices) { val keep = minOf(8, maxOf(0, bits)); net[i] = (net[i].toInt() and (0xFF shl (8 - keep)) and 0xFF).toByte(); bits -= 8 }
        val dns = lp.dnsServers.joinToString(",") { it.hostAddress ?: "" }
        return "gw=$gw;net=" + net.joinToString(".") { (it.toInt() and 0xFF).toString() } + "/" + la.prefixLength + ";dns=$dns;dom=${lp.domains.orEmpty()}"
    }

    @Suppress("DEPRECATION")
    private fun wifiInfo(caps: NetworkCapabilities?): WifiInfo? {
        (caps?.transportInfo as? WifiInfo)?.takeIf { clean(it.ssid) != null }?.let { return it }
        return try { wm.connectionInfo } catch (e: SecurityException) { null }
    }

    private fun clean(s: String?): String? {
        val t = s?.trim()?.removeSurrounding("\"")
        return if (t.isNullOrEmpty() || t == WifiManager.UNKNOWN_SSID) null else t
    }

    /** Whether Android can currently release the Wi-Fi name to us. */
    fun canReadWifiName(): Boolean {
        val granted = ctx.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
        return granted && ctx.getSystemService(android.location.LocationManager::class.java).isLocationEnabled
    }

    fun defaultNetwork(): Network? = cm.activeNetwork
}
