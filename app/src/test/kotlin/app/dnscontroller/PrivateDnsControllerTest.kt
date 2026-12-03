package app.dnscontroller

import app.dnscontroller.core.*
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class FakeSettings(var perm: Boolean = true, mode: String? = "opportunistic", spec: String? = null) : SecureSettings {
    val map = mutableMapOf("private_dns_mode" to mode, "private_dns_specifier" to spec)
    val writes = mutableListOf<Pair<String, String?>>()
    override fun hasPermission() = perm
    override fun get(key: String) = map[key]
    override fun put(key: String, value: String?) { if (!perm) throw SecurityException(); writes += key to value; map[key] = value }
}
class MemStore(var o: OriginalConfig? = null) : OriginalStore {
    override suspend fun load() = o
    override suspend fun save(o: OriginalConfig) { this.o = o }
}

class PrivateDnsControllerTest {
    @Test fun appliesHostnameSpecifierFirst() = runBlocking {
        val f = FakeSettings(); val c = PrivateDnsController(f, MemStore())
        assertEquals<ApplyResult>(ApplyResult.Applied, c.apply(DnsConfig.host("dns.adguard-dns.com")))
        assertEquals(listOf("private_dns_specifier", "private_dns_mode"), f.writes.map { it.first })
        assertEquals("hostname", f.map["private_dns_mode"])
    }
    @Test fun noRepeatedWrites() = runBlocking {
        val f = FakeSettings(); val c = PrivateDnsController(f, MemStore())
        c.apply(DnsConfig.host("a.example.com")); f.writes.clear()
        assertEquals<ApplyResult>(ApplyResult.Unchanged, c.apply(DnsConfig.host("A.example.com")))
        assertTrue(f.writes.isEmpty())
    }
    @Test fun offOnlyTouchesMode() = runBlocking {
        val f = FakeSettings(mode = "hostname", spec = "x.example.com"); val c = PrivateDnsController(f, MemStore())
        c.apply(DnsConfig.OFF); assertEquals(listOf<Pair<String, String?>>("private_dns_mode" to "off"), f.writes)
    }
    @Test fun savesOriginalOnceBeforeFirstChange() = runBlocking {
        val f = FakeSettings(mode = "hostname", spec = "mine.example.com"); val st = MemStore(); val c = PrivateDnsController(f, st)
        c.apply(DnsConfig.OFF); c.apply(DnsConfig.host("dns.adguard-dns.com"))
        assertEquals(OriginalConfig("hostname", "mine.example.com"), st.o)
    }
    @Test fun restoreOriginalRestoresExactly() = runBlocking {
        val f = FakeSettings(mode = "hostname", spec = "mine.example.com"); val c = PrivateDnsController(f, MemStore())
        c.apply(DnsConfig.host("dns.adguard-dns.com")); c.apply(DnsConfig.OFF)
        assertEquals<ApplyResult>(ApplyResult.Applied, c.restoreOriginal())
        assertEquals("hostname", f.map["private_dns_mode"]); assertEquals("mine.example.com", f.map["private_dns_specifier"])
    }
    @Test fun restoreWithNothingSaved() { runBlocking { assertEquals<ApplyResult>(ApplyResult.Unchanged, PrivateDnsController(FakeSettings(), MemStore()).restoreOriginal()) } }
    @Test fun missingPermission() = runBlocking {
        val f = FakeSettings(perm = false); val c = PrivateDnsController(f, MemStore())
        assertEquals<ApplyResult>(ApplyResult.NoPermission, c.apply(DnsConfig.OFF)); assertTrue(f.writes.isEmpty())
        assertNull(c.captureOriginalIfNeeded()); assertEquals<ApplyResult>(ApplyResult.Unchanged, c.restoreOriginal())
    }
    @Test fun permissionRevokedMidWrite() = runBlocking {
        val f = object : SecureSettings { override fun hasPermission() = true; override fun get(key: String) = "off"; override fun put(key: String, value: String?) { throw SecurityException() } }
        assertEquals<ApplyResult>(ApplyResult.NoPermission, PrivateDnsController(f, MemStore()).apply(DnsConfig.host("a.example.com")))
    }
    @Test fun blankHostnameRejected() { runBlocking { assertIs<ApplyResult.Failed>(PrivateDnsController(FakeSettings(), MemStore()).apply(DnsConfig(PrivateDnsMode.HOSTNAME, " "))) } }
    @Test fun unsetModeReadsAsOpportunistic() { assertEquals(PrivateDnsMode.OPPORTUNISTIC, PrivateDnsController(FakeSettings(mode = null), MemStore()).current()?.mode) }
}
