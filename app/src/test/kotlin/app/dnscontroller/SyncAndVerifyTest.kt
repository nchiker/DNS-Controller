package app.dnscontroller

import app.dnscontroller.core.*
import app.dnscontroller.data.*
import app.dnscontroller.system.*
import kotlinx.coroutines.runBlocking
import java.net.InetAddress
import kotlin.test.*

class FakeAdGuard(var rules: MutableList<String> = mutableListOf(), var failPut: Int? = null, var dropOnPut: Boolean = false, var getCode: Int = 200) : AdGuardApi.Http {
    var enabled = true; val seenKeys = mutableListOf<String>()
    override fun call(method: String, url: String, apiKey: String, body: String?): AdGuardApi.Resp {
        seenKeys += apiKey
        if (getCode != 200) return AdGuardApi.Resp(getCode, "")
        if (method == "PUT") {
            failPut?.let { return AdGuardApi.Resp(it, "") }
            if (!dropOnPut) { val u = org.json.JSONObject(body!!).getJSONObject("user_rules_settings"); enabled = u.getBoolean("enabled"); rules = u.getJSONArray("rules").let { a -> (0 until a.length()).map { a.getString(it) }.toMutableList() } }
            return AdGuardApi.Resp(200, "")
        }
        if (url.contains("/oapi/v2/dns_servers")) return AdGuardApi.Resp(200, """{"items":[{"id":"s1","name":"Main","default":true}],"navigation":{}}""")
        return AdGuardApi.Resp(200, org.json.JSONObject().put("user_rules_settings", org.json.JSONObject().put("enabled", enabled).put("rules", org.json.JSONArray(rules))).toString())
    }
}

class SyncAndVerifyTest {
    private val ex = listOf(ExceptionEntry("1", "example.com"))
    @Test fun syncVerifiesByReadBack() = runBlocking {
        val f = FakeAdGuard(mutableListOf("||mine^")); val r = AdGuardApi(http = f).sync("K", "s1", ex)
        assertEquals(1, r.rulesPushed); assertTrue("||mine^" in f.rules); assertTrue(f.enabled)
        assertEquals(AdGuardApi.hash(listOf("@@||example.com^")), r.verifiedHash)
    }
    @Test fun serverDroppingRulesIsNotConfirmed() = runBlocking {
        val e = assertFailsWith<AdGuardApi.ApiException> { AdGuardApi(http = FakeAdGuard(dropOnPut = true)).sync("K", "s1", ex) }
        assertEquals(AdGuardApi.ApiException.Kind.VERIFY, e.kind)
    }
    @Test fun badKey() = runBlocking { assertEquals(AdGuardApi.ApiException.Kind.AUTH, assertFailsWith<AdGuardApi.ApiException> { AdGuardApi(http = FakeAdGuard(getCode = 401)).sync("K", "s1", ex) }.kind) }
    @Test fun putFailure() = runBlocking { assertEquals(AdGuardApi.ApiException.Kind.SERVER, assertFailsWith<AdGuardApi.ApiException> { AdGuardApi(http = FakeAdGuard(failPut = 500)).sync("K", "s1", ex) }.kind) }
    @Test fun networkError() = runBlocking {
        val api = AdGuardApi(http = { _, _, _, _ -> throw java.io.IOException("secret-key-123") })
        val e = assertFailsWith<AdGuardApi.ApiException> { api.servers("secret-key-123") }
        assertEquals(AdGuardApi.ApiException.Kind.NETWORK, e.kind); assertFalse(e.message!!.contains("secret-key-123"))
    }
    @Test fun serversParsed() = runBlocking { assertEquals("Main", AdGuardApi(http = FakeAdGuard()).servers("K").single().name) }
    @Test fun errorMessagesNeverContainKey() = runBlocking {
        val e = assertFailsWith<AdGuardApi.ApiException> { AdGuardApi(http = FakeAdGuard(getCode = 403)).servers("TOPSECRET") }
        assertFalse(e.message!!.contains("TOPSECRET"))
    }

    // ---- verification honesty / VPN
    private val host = DnsConfig.host("dns.adguard-dns.com")
    @Test fun configuredAloneIsNotVerified() = assertEquals(Assurance.CONFIGURED, VerdictLogic.assurance(host, host, null, Check.UNKNOWN, Check.UNKNOWN, false, false))
    @Test fun verifiedNeedsOsAndTlsAndLookup() {
        val os = OsDnsState(true, "dns.adguard-dns.com")
        assertEquals(Assurance.VERIFIED, VerdictLogic.assurance(host, host, os, Check.PASS, Check.PASS, false, false))
        assertEquals(Assurance.REACHABLE, VerdictLogic.assurance(host, host, OsDnsState(false, null), Check.PASS, Check.PASS, false, false))
        assertEquals(Assurance.REACHABLE, VerdictLogic.assurance(host, host, OsDnsState(true, "other.example"), Check.PASS, Check.PASS, false, false))
    }
    @Test fun failuresReported() { assertEquals(Assurance.FAILED, VerdictLogic.assurance(host, host, null, Check.FAIL, Check.PASS, false, false)); assertEquals(Assurance.FAILED, VerdictLogic.assurance(host, host, null, Check.PASS, Check.FAIL, false, false)) }
    @Test fun osOnlyQuickMode() { assertEquals(Assurance.VERIFIED, VerdictLogic.assurance(host, host, OsDnsState(true, host.specifier), Check.UNKNOWN, Check.UNKNOWN, false, false, osOnly = true)); assertEquals(Assurance.CONFIGURED, VerdictLogic.assurance(host, host, OsDnsState(false, null), Check.UNKNOWN, Check.UNKNOWN, false, false, osOnly = true)) }
    @Test fun vpnIsUnverifiable() = assertEquals(Assurance.UNVERIFIABLE_VPN, VerdictLogic.assurance(host, host, OsDnsState(true, host.specifier), Check.PASS, Check.PASS, true, false))
    @Test fun wrongSystemConfigNotConfigured() = assertEquals(Assurance.NOT_CONFIGURED, VerdictLogic.assurance(host, DnsConfig.OFF, null, Check.PASS, Check.PASS, false, false))
    @Test fun blockedProbe() { assertTrue(VerdictLogic.looksBlocked(null)); assertTrue(VerdictLogic.looksBlocked(listOf(InetAddress.getByName("0.0.0.0")))); assertFalse(VerdictLogic.looksBlocked(listOf(InetAddress.getByName("8.8.8.8")))) }

    // ---- VPN / transport detection
    @Test fun vpnDetectedAndPhysicalKept() {
        val (t, v) = TransportPicker.pick(listOf(TransportPicker.Net(false, false, true, true, true), TransportPicker.Net(true, false, false, true, true)))
        assertEquals(Transport.WIFI, t); assertTrue(v)
    }
    @Test fun noVpn() = assertFalse(TransportPicker.pick(listOf(TransportPicker.Net(false, true, false, true, true))).second)
    @Test fun validatedWifiPreferredOverCellular() = assertEquals(Transport.WIFI, TransportPicker.pick(listOf(TransportPicker.Net(false, true, false, true, true), TransportPicker.Net(true, false, false, true, true))).first)
    @Test fun unvalidatedWifiDoesNotCountWhenCellularWorks() = assertEquals(Transport.CELLULAR, TransportPicker.pick(listOf(TransportPicker.Net(false, true, false, true, true), TransportPicker.Net(true, false, false, true, false))).first)
    @Test fun unvalidatedWifiAloneStillWifi() = assertEquals(Transport.WIFI, TransportPicker.pick(listOf(TransportPicker.Net(true, false, false, true, false))).first)
    @Test fun quickModeNeedsValidatedNetwork() = assertEquals(Assurance.FAILED, VerdictLogic.assurance(host, host, OsDnsState(true, host.specifier, validated = false), Check.UNKNOWN, Check.UNKNOWN, false, false, osOnly = true))
    @Test fun accountRulesSwitchedOffIsNotActive() = runBlocking {
        val e = assertFailsWith<AdGuardApi.ApiException> { AdGuardApi(http = FakeAdGuard().also { it.enabled = false }).sync("K", "s1", ex) }
        assertEquals(AdGuardApi.ApiException.Kind.VERIFY, e.kind)
    }
    @Test fun damagedManagedBlockAborts() = runBlocking {
        val e = assertFailsWith<AdGuardApi.ApiException> { AdGuardApi(http = FakeAdGuard(mutableListOf("||mine^", DomainRules.BEGIN, "||x^"))).sync("K", "s1", ex) }
        assertEquals(AdGuardApi.ApiException.Kind.VERIFY, e.kind)
    }
    @Test fun garbageResponseIsApiException() = runBlocking {
        assertFailsWith<AdGuardApi.ApiException> { AdGuardApi(http = { _, _, _, _ -> AdGuardApi.Resp(200, "<html>") }).servers("K") }; Unit
    }
    @Test fun nothingMeansNone() = assertEquals(Transport.NONE, TransportPicker.pick(emptyList()).first)

    @Test fun versionComparison() {
        assertTrue(Versions.isNewer("v0.2.0", "0.1.0")); assertTrue(Versions.isNewer("0.10.0", "0.9.9")); assertTrue(Versions.isNewer("v1.0", "0.9.9"))
        assertFalse(Versions.isNewer("v0.1.0", "0.1.0")); assertFalse(Versions.isNewer("0.1.0", "0.2.0")); assertFalse(Versions.isNewer("latest", "0.1.0"))
    }

    @Test fun quickModeFailsWhenOsLeavesNetworkUnvalidated() {
        val want = DnsConfig.host("dns.adguard-dns.com")
        assertEquals(Assurance.FAILED, VerdictLogic.assurance(want, want, OsDnsState(false, null, false), Check.UNKNOWN, Check.UNKNOWN, false, false, osOnly = true))
        assertEquals(Assurance.VERIFIED, VerdictLogic.assurance(want, want, OsDnsState(true, "dns.adguard-dns.com", true), Check.UNKNOWN, Check.UNKNOWN, false, false, osOnly = true))
    }
    @Test fun backupRoundTripWithoutSecrets() {
        val d = app.dnscontroller.data.Backup.Data(AppSettings(filteringHost = "abc.d.adguard-dns.com", alertOnFailure = false),
            listOf(TrustedNetwork("1", "H", "H", null, false, true, "n", "gw=1", true, NetProfile.FAMILY)), listOf(ExceptionEntry("e", "a.com", false, true, "x")))
        val text = app.dnscontroller.data.Backup.encode(d)
        assertEquals(d, app.dnscontroller.data.Backup.decode(text)); assertFalse(text.contains("apikey", true))
        assertNull(app.dnscontroller.data.Backup.decode("{}")); assertNull(app.dnscontroller.data.Backup.decode("garbage"))
    }

    // ---- persistence codecs
    @Test fun codecRoundTrips() {
        val t = listOf(TrustedNetwork("1", "Home", "H", "aa:bb", true, false, "n")); assertEquals(t, Codec.trusted(Codec.enc(t)))
        val o = Override(OperatingMode.BYPASS, 123L); assertEquals(o, Codec.override(Codec.enc(o)))
        val u = Override(OperatingMode.BYPASS, null); assertEquals(u, Codec.override(Codec.enc(u)))
        val s = AppSettings(filteringHost = "abc.d.adguard-dns.com", applyDuringVpn = true); assertEquals(s, Codec.settings(Codec.enc(s)))
        val tn = listOf(TrustedNetwork("1", "H", "H", null, false, true, "", "gw=1;net=2", true)); assertEquals(tn, Codec.trusted(Codec.enc(tn)))
        val og = OriginalConfig("hostname", "x.y"); assertEquals(og, Codec.original(Codec.enc(og)))
        assertEquals(OriginalConfig(null, null), Codec.original(Codec.enc(OriginalConfig(null, null))))
        assertEquals(AppSettings(), Codec.settings("garbage"))
    }
}
