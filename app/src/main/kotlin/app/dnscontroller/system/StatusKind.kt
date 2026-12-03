package app.dnscontroller.system

import app.dnscontroller.core.*

/** The six visually distinct states the UI must tell apart, plus the manual/unmanaged ones. */
enum class StatusKind(val short: String, val headline: String, val healthy: Boolean, val tileDetail: String) {
    PERMISSION_MISSING("No permission", "Permission missing", false, "Setup needed"),
    DNS_FAILURE("Failure", "DNS failure", false, "See Checks"),
    VPN_DETECTED("VPN", "VPN detected", true, "VPN in use"),
    TRUSTED_WIFI("Trusted", "Trusted Wi-Fi", true, "DNS off"),
    BYPASSED("Bypass", "Bypassed", true, "Unfiltered"),
    DISABLED("Off", "Private DNS off", true, "Disabled"),
    PROTECTED("Protected", "Protected", true, "Filtering"),
    PROTECTED_UNVERIFIED("Protected?", "Configured, not verified", false, "Not verified"),
    UNMANAGED("Unmanaged", "Paused", false, "Paused");

    companion object {
        fun of(s: Status): StatusKind {
            if (!s.permission) return PERMISSION_MISSING
            val d = s.decision ?: return UNMANAGED
            if (d.reason == Reason.CONTROL_OFF) return UNMANAGED
            if (s.lastError != null || s.conflict || s.assurance == Assurance.FAILED) return DNS_FAILURE
            if (d.reason == Reason.VPN_EXTERNAL_DNS) return VPN_DETECTED
            val want = d.desired
            if (want != null && !want.sameAs(s.actual)) return DNS_FAILURE
            return when (d.reason) {
                Reason.TRUSTED_WIFI -> TRUSTED_WIFI
                Reason.MANUAL_BYPASS -> BYPASSED
                Reason.MANUAL_DISABLED -> DISABLED
                Reason.NETWORK_PROFILE -> if (want?.specifier.equals(s.settings.unfilteredHost, true)) BYPASSED else if (s.assurance == Assurance.VERIFIED) PROTECTED else PROTECTED_UNVERIFIED
                else -> if (s.assurance == Assurance.VERIFIED) PROTECTED else PROTECTED_UNVERIFIED
            }
        }
    }
}
