package app.dnscontroller.core

enum class Reason {
    CONTROL_OFF, MANUAL_PROTECTED, MANUAL_BYPASS, MANUAL_DISABLED,
    CELLULAR, UNTRUSTED_WIFI, TRUSTED_WIFI, DISCONNECTED, OTHER_NETWORK,
    VPN_EXTERNAL_DNS, NETWORK_PROFILE,
}

/** [desired] null = leave the system as it is. */
data class Decision(val desired: DnsConfig?, val reason: Reason, val trusted: TrustedNetwork? = null)

object TrustedMatcher {
    fun norm(s: String?) = s?.trim()?.trim('"')?.lowercase().orEmpty()

    /** First enabled trusted network matching. An unknown SSID never matches. */
    fun match(list: List<TrustedNetwork>, ssid: String?, bssid: String?, fingerprint: String? = null): TrustedNetwork? {
        val s = norm(ssid)
        if (s.isEmpty() || s == "<unknown ssid>") {
            // Name hidden by Android: only networks that opted in to address matching can match.
            if (fingerprint.isNullOrEmpty()) return null
            return list.firstOrNull { it.enabled && it.fpMatch && !it.matchBssid && it.fingerprint == fingerprint }
        }
        return list.firstOrNull { t ->
            t.enabled && norm(t.ssid) == s &&
                (!t.matchBssid || (norm(bssid).isNotEmpty() && norm(t.bssid) == norm(bssid)))
        }
    }
}

/** Pure and deterministic: same inputs, same answer. */
object PolicyEngine {
    fun effectiveOverride(o: Override?, now: Long): Override? =
        o?.takeIf { it.mode != OperatingMode.AUTOMATIC && !it.isExpired(now) }

    fun decide(
        settings: AppSettings,
        net: NetworkSnapshot,
        trusted: List<TrustedNetwork>,
        override: Override?,
        now: Long,
    ): Decision {
        if (!settings.controlEnabled) return Decision(null, Reason.CONTROL_OFF)
        val protect = DnsConfig.host(settings.protectedHost)
        val bypass = DnsConfig.host(settings.unfilteredHost)

        // An external VPN supplies its own DNS; do not fight it unless the advanced option is on.
        if (net.vpnActive && !settings.applyDuringVpn) return Decision(null, Reason.VPN_EXTERNAL_DNS)

        when (effectiveOverride(override, now)?.mode) {
            OperatingMode.PROTECTED -> return Decision(protect, Reason.MANUAL_PROTECTED)
            OperatingMode.BYPASS -> return Decision(bypass, Reason.MANUAL_BYPASS)
            OperatingMode.DISABLED -> return Decision(DnsConfig.OFF, Reason.MANUAL_DISABLED)
            else -> {}
        }
        return when (net.transport) {
            Transport.WIFI -> {
                val t = TrustedMatcher.match(trusted, net.ssid, net.bssid, net.fingerprint)
                if (t == null) Decision(protect, Reason.UNTRUSTED_WIFI)
                else when (t.profile) {
                    NetProfile.OFF -> Decision(DnsConfig.OFF, Reason.TRUSTED_WIFI, t)
                    NetProfile.FILTERING -> Decision(DnsConfig.host(settings.filteringHost), Reason.NETWORK_PROFILE, t)
                    NetProfile.FAMILY -> Decision(DnsConfig.host(settings.familyHost), Reason.NETWORK_PROFILE, t)
                    NetProfile.UNFILTERED -> Decision(bypass, Reason.NETWORK_PROFILE, t)
                }
            }
            Transport.CELLULAR -> Decision(protect, Reason.CELLULAR)
            Transport.NONE -> Decision(protect, Reason.DISCONNECTED)
            Transport.OTHER -> Decision(protect, Reason.OTHER_NETWORK)
        }
    }
}
