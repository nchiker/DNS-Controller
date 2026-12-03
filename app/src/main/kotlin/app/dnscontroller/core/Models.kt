package app.dnscontroller.core

/** Android's three Private DNS modes (Settings.Global.private_dns_mode). */
enum class PrivateDnsMode(val raw: String) {
    OFF("off"), OPPORTUNISTIC("opportunistic"), HOSTNAME("hostname");
    companion object { fun fromRaw(s: String?): PrivateDnsMode? = entries.firstOrNull { it.raw == s } }
}

/** A complete Private DNS configuration. [specifier] is only meaningful for HOSTNAME. */
data class DnsConfig(val mode: PrivateDnsMode, val specifier: String? = null) {
    companion object {
        val OFF = DnsConfig(PrivateDnsMode.OFF)
        fun host(h: String) = DnsConfig(PrivateDnsMode.HOSTNAME, h.trim().lowercase())
    }
    /** Equality as Android sees it: the hostname only matters in hostname mode. */
    fun sameAs(o: DnsConfig?): Boolean = o != null && mode == o.mode &&
        (mode != PrivateDnsMode.HOSTNAME || specifier.orEmpty().equals(o.specifier.orEmpty(), true))
    override fun toString() = if (mode == PrivateDnsMode.HOSTNAME) "hostname:$specifier" else mode.raw
}

enum class OperatingMode { AUTOMATIC, PROTECTED, BYPASS, DISABLED }

/** A manual override. [expiresAt] null = until manually restored. Always an absolute wall-clock time so it survives restarts. */
data class Override(val mode: OperatingMode, val expiresAt: Long?) {
    fun isExpired(now: Long) = expiresAt != null && now >= expiresAt
}

enum class Transport { NONE, WIFI, CELLULAR, OTHER }

data class NetworkSnapshot(
    val transport: Transport = Transport.NONE,
    val vpnActive: Boolean = false,
    /** Null when Android does not release the name (permission missing, or not Wi-Fi). */
    val ssid: String? = null,
    val bssid: String? = null,
    /** Gateway + subnet of the Wi-Fi network. Not hidden by Android, so usable in the background. Less precise than the name. */
    val fingerprint: String? = null,
) {
    val isWifi get() = transport == Transport.WIFI
}

/** What a recognised Wi-Fi network gets. OFF is the classic "trusted" behaviour. */
enum class NetProfile { OFF, FILTERING, FAMILY, UNFILTERED }

data class TrustedNetwork(
    val id: String,
    val name: String,
    val ssid: String,
    /** Only used when [matchBssid] is true. */
    val bssid: String? = null,
    /** true = trust this access point only; false = trust every access point with this SSID. */
    val matchBssid: Boolean = false,
    val enabled: Boolean = true,
    val notes: String = "",
    /** Opt-in: when Android hides the Wi-Fi name, recognise this network by [fingerprint]. */
    val fingerprint: String? = null,
    val fpMatch: Boolean = false,
    val profile: NetProfile = NetProfile.OFF,
)

data class ExceptionEntry(
    val id: String,
    val domain: String,
    val includeSubdomains: Boolean = true,
    val enabled: Boolean = true,
    val description: String = "",
)

data class AppSettings(
    val filteringHost: String = Defaults.FILTERING,
    val unfilteredHost: String = Defaults.UNFILTERED,
    val familyHost: String = Defaults.FAMILY,
    /** Which hostname PROTECTED / filtering uses. */
    val useFamily: Boolean = false,
    /** Advanced: apply Private DNS even while an external VPN is active. Off by default. */
    val applyDuringVpn: Boolean = false,
    /** Master switch. False after "Restore original settings": the app then leaves Private DNS alone. */
    val controlEnabled: Boolean = true,
    /** Re-apply when something else changes Private DNS. */
    val enforceAgainstExternalChange: Boolean = true,
    val tileBypassMinutes: Int = 60,
    /** Notify when protection stays broken (or the permission is lost). */
    val alertOnFailure: Boolean = true,
    val onboarded: Boolean = false,
) {
    val protectedHost get() = if (useFamily) familyHost else filteringHost
    val filteringIsPersonal get() = Providers.isAdGuard(filteringHost) && filteringHost.trim().lowercase() != Defaults.FILTERING
}

object Defaults {
    const val FILTERING = "dns.adguard-dns.com"
    const val UNFILTERED = "unfiltered.adguard-dns.com"
    const val FAMILY = "family.adguard-dns.com"
}

/** The system's Private DNS configuration before this app first changed it. */
data class OriginalConfig(val mode: String?, val specifier: String?)
