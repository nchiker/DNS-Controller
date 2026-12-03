package app.dnscontroller

import app.dnscontroller.core.*
import kotlin.test.*

class PolicyEngineTest {
    private val s = AppSettings()
    private val home = TrustedNetwork("1", "Home", "HomeNet")
    private val ap = TrustedNetwork("2", "Office AP", "Office", "aa:bb:cc:dd:ee:ff", matchBssid = true)
    private fun d(net: NetworkSnapshot, ov: Override? = null, set: AppSettings = s, list: List<TrustedNetwork> = listOf(home, ap), now: Long = 1000) =
        PolicyEngine.decide(set, net, list, ov, now)
    private val prot = DnsConfig.host(Defaults.FILTERING)

    @Test fun cellularFilters() = assertEquals(prot, d(NetworkSnapshot(Transport.CELLULAR)).desired)
    @Test fun untrustedWifiFilters() { val x = d(NetworkSnapshot(Transport.WIFI, ssid = "Cafe")); assertEquals(prot, x.desired); assertEquals(Reason.UNTRUSTED_WIFI, x.reason) }
    @Test fun trustedWifiTurnsOff() { val x = d(NetworkSnapshot(Transport.WIFI, ssid = "HomeNet")); assertEquals(DnsConfig.OFF, x.desired); assertEquals(home, x.trusted) }
    @Test fun disconnectedFilters() = assertEquals(prot, d(NetworkSnapshot(Transport.NONE)).desired)
    @Test fun unknownSsidIsUntrusted() = assertEquals(prot, d(NetworkSnapshot(Transport.WIFI, ssid = null)).desired)
    @Test fun familyHost() = assertEquals(DnsConfig.host(Defaults.FAMILY), d(NetworkSnapshot(Transport.CELLULAR), set = s.copy(useFamily = true)).desired)

    @Test fun manualProtectedBeatsTrusted() =
        assertEquals(prot, d(NetworkSnapshot(Transport.WIFI, ssid = "HomeNet"), Override(OperatingMode.PROTECTED, null)).desired)
    @Test fun manualBypassUsesUnfiltered() =
        assertEquals(DnsConfig.host(Defaults.UNFILTERED), d(NetworkSnapshot(Transport.CELLULAR), Override(OperatingMode.BYPASS, 5000)).desired)
    @Test fun disabledMode() = assertEquals(DnsConfig.OFF, d(NetworkSnapshot(Transport.CELLULAR), Override(OperatingMode.DISABLED, null)).desired)
    @Test fun expiredOverrideReturnsToAutomatic() {
        val x = d(NetworkSnapshot(Transport.WIFI, ssid = "HomeNet"), Override(OperatingMode.BYPASS, 999), now = 1000)
        assertEquals(Reason.TRUSTED_WIFI, x.reason)
    }
    @Test fun overrideActiveJustBeforeExpiry() = assertEquals(Reason.MANUAL_BYPASS, d(NetworkSnapshot(Transport.CELLULAR), Override(OperatingMode.BYPASS, 1001), now = 1000).reason)
    @Test fun untilRestoredNeverExpires() = assertFalse(Override(OperatingMode.BYPASS, null).isExpired(Long.MAX_VALUE))

    @Test fun vpnLeavesDnsAlone() { val x = d(NetworkSnapshot(Transport.WIFI, true, "Cafe")); assertNull(x.desired); assertEquals(Reason.VPN_EXTERNAL_DNS, x.reason) }
    @Test fun vpnWinsOverManualToo() = assertNull(d(NetworkSnapshot(Transport.CELLULAR, true), Override(OperatingMode.PROTECTED, null)).desired)
    @Test fun vpnAdvancedOptionApplies() = assertEquals(prot, d(NetworkSnapshot(Transport.CELLULAR, true), set = s.copy(applyDuringVpn = true)).desired)
    @Test fun controlOffDoesNothing() = assertNull(d(NetworkSnapshot(Transport.CELLULAR), set = s.copy(controlEnabled = false)).desired)

    @Test fun ssidMatchesCaseAndQuotes() = assertEquals(home, TrustedMatcher.match(listOf(home), "\"homenet\"", null))
    @Test fun bssidRequired() {
        assertNull(TrustedMatcher.match(listOf(ap), "Office", "11:22:33:44:55:66"))
        assertNull(TrustedMatcher.match(listOf(ap), "Office", null))
        assertEquals(ap, TrustedMatcher.match(listOf(ap), "Office", "AA:BB:CC:DD:EE:FF"))
    }
    @Test fun disabledNetworkIgnored() = assertNull(TrustedMatcher.match(listOf(home.copy(enabled = false)), "HomeNet", null))
    @Test fun unknownSsidNeverMatches() = assertNull(TrustedMatcher.match(listOf(home.copy(ssid = "<unknown ssid>")), "<unknown ssid>", null))
    @Test fun fingerprintMatchesOnlyWhenNameHiddenAndOptedIn() {
        val fpNet = home.copy(fingerprint = "gw=1.1.1.1;net=1.1.1.0/24", fpMatch = true)
        assertEquals(fpNet, TrustedMatcher.match(listOf(fpNet), null, null, "gw=1.1.1.1;net=1.1.1.0/24"))
        assertNull(TrustedMatcher.match(listOf(fpNet.copy(fpMatch = false)), null, null, "gw=1.1.1.1;net=1.1.1.0/24"))
        assertNull(TrustedMatcher.match(listOf(fpNet), null, null, "gw=2.2.2.2;net=2.2.2.0/24"))
        assertNull(TrustedMatcher.match(listOf(fpNet.copy(matchBssid = true)), null, null, "gw=1.1.1.1;net=1.1.1.0/24")) // "this router only" is never relaxed
        // A visible, different name beats a matching fingerprint.
        assertNull(TrustedMatcher.match(listOf(fpNet), "Cafe", null, "gw=1.1.1.1;net=1.1.1.0/24"))
    }
    @Test fun profilesPerNetwork() {
        fun go(pf: NetProfile) = d(NetworkSnapshot(Transport.WIFI, ssid = "HomeNet"), list = listOf(home.copy(profile = pf)))
        assertEquals(DnsConfig.OFF, go(NetProfile.OFF).desired)
        assertEquals(DnsConfig.host(Defaults.FILTERING), go(NetProfile.FILTERING).desired)
        assertEquals(DnsConfig.host(Defaults.FAMILY), go(NetProfile.FAMILY).desired)
        assertEquals(DnsConfig.host(Defaults.UNFILTERED), go(NetProfile.UNFILTERED).desired)
        assertEquals(Reason.NETWORK_PROFILE, go(NetProfile.FAMILY).reason)
        assertEquals(Reason.TRUSTED_WIFI, go(NetProfile.OFF).reason)
    }
    @Test fun manualOverrideStillBeatsProfile() = assertEquals(DnsConfig.host(Defaults.UNFILTERED),
        d(NetworkSnapshot(Transport.WIFI, ssid = "HomeNet"), Override(OperatingMode.BYPASS, null), list = listOf(home.copy(profile = NetProfile.FAMILY))).desired)
    @Test fun deterministic() { val n = NetworkSnapshot(Transport.WIFI, ssid = "Cafe"); assertEquals(d(n), d(n)) }
}
