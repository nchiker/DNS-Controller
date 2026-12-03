package app.dnscontroller

import app.dnscontroller.core.*
import kotlin.test.*

class DomainRulesTest {
    @Test fun validDomains() { assertEquals("example.com", DomainRules.normalize(" Example.COM. ")); assertEquals("a-b.co.uk", DomainRules.normalize("a-b.co.uk")); assertEquals("xn--bcher-kva.example", DomainRules.normalize("bücher.example")) }
    @Test fun invalidDomains() = listOf("", "localhost", "http://example.com", "example.com/path", "*.example.com", "exa mple.com", "-a.com", "a-.com", "a..com", "1.2.3.4", "example.c", "a@b.com", "x".repeat(64) + ".com", "ex_ample.com")
        .forEach { assertNull(DomainRules.normalize(it), "should reject '$it'") }
    @Test fun rules() {
        assertEquals("@@||example.com^", DomainRules.rule(ExceptionEntry("1", "example.com")))
        assertEquals("@@|example.com^", DomainRules.rule(ExceptionEntry("1", "example.com", includeSubdomains = false)))
        assertNull(DomainRules.rule(ExceptionEntry("1", "bad domain")))
    }
    @Test fun disabledAndDuplicatesSkipped() = assertEquals(listOf("@@||a.com^"), DomainRules.rules(listOf(ExceptionEntry("1", "a.com"), ExceptionEntry("2", "A.com"), ExceptionEntry("3", "b.com", enabled = false))))
    @Test fun mergeKeepsForeignRulesAndReplacesOurBlock() {
        val old = listOf("||ads.example^", DomainRules.BEGIN, "@@||old.com^", DomainRules.END, "||tracker.example^")
        val merged = DomainRules.merge(old, listOf(ExceptionEntry("1", "new.com")))
        assertEquals(listOf("||ads.example^", "||tracker.example^", DomainRules.BEGIN, "@@||new.com^", DomainRules.END), merged)
        assertEquals(listOf("@@||new.com^"), DomainRules.managedRules(merged))
    }
    @Test fun mergeIsIdempotent() { val l = listOf(ExceptionEntry("1", "a.com")); assertEquals(DomainRules.merge(emptyList(), l), DomainRules.merge(DomainRules.merge(emptyList(), l), l)) }
    @Test fun importParsesAndReportsBad() {
        val (ok, bad) = DomainRules.parseImport("# c\n@@||a.com^\n@@|b.com^\nc.org\n! x\nnot a domain\n")
        assertEquals(listOf("a.com" to true, "b.com" to false, "c.org" to true), ok.map { it.domain to it.includeSubdomains }); assertEquals(listOf("not a domain"), bad)
    }
}
