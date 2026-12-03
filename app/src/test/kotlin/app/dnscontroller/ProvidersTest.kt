package app.dnscontroller

import app.dnscontroller.core.*
import kotlin.test.*

class ProvidersTest {
    private val ag = AppSettings()
    @Test fun defaultsAreAdGuardPreset() = assertEquals(Providers.ADGUARD, Providers.detect(ag))
    @Test fun applyControlD() {
        val s = Providers.apply(ag, Providers.CONTROLD)
        assertEquals(Providers.CONTROLD, Providers.detect(s)); assertEquals("p2.freedns.controld.com", s.filteringHost)
        assertFalse(s.filteringIsPersonal)
    }
    @Test fun editedHostIsCustom() = assertNull(Providers.detect(ag.copy(filteringHost = "abc123.d.adguard-dns.com")))
    @Test fun personalAdGuardOnlyForAdGuardHosts() {
        assertTrue(ag.copy(filteringHost = "abc123.d.adguard-dns.com").filteringIsPersonal)
        assertFalse(ag.copy(filteringHost = "p2.freedns.controld.com").filteringIsPersonal)
        assertFalse(ag.filteringIsPersonal)
    }
    @Test fun labels() {
        val c = Providers.apply(ag, Providers.CONTROLD)
        assertEquals("Control D filtering", Providers.label("p2.freedns.controld.com", c))
        assertEquals("Control D non-filtering", Providers.label("p0.freedns.controld.com", c))
        assertEquals("Control D family", Providers.label("family.freedns.controld.com", c))
        assertEquals("AdGuard filtering", Providers.label("dns.adguard-dns.com", ag))
        assertEquals("AdGuard personal (abc.d.adguard-dns.com)", Providers.label("abc.d.adguard-dns.com", ag.copy(filteringHost = "abc.d.adguard-dns.com")))
        assertEquals("Custom (dns.example.net)", Providers.label("dns.example.net", ag.copy(filteringHost = "dns.example.net")))
    }
}
