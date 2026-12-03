package app.dnscontroller.core

/** Known public Private-DNS providers. Anything else is "Custom" (e.g. a personal AdGuard hostname). */
data class Preset(val id: String, val name: String, val filtering: String, val unfiltered: String, val family: String, val note: String)

object Providers {
    val ADGUARD = Preset("adguard", "AdGuard", Defaults.FILTERING, Defaults.UNFILTERED, Defaults.FAMILY,
        "Public AdGuard. Site exceptions need your personal hostname (Custom).")
    // Hostnames from docs.controld.com/docs/free-dns: p2 = ads, trackers, malware; p0 = unfiltered.
    val CONTROLD = Preset("controld", "Control D", "p2.freedns.controld.com", "p0.freedns.controld.com", "family.freedns.controld.com",
        "Free Control D. Blocks ads, trackers and malware. Site exceptions don't apply.")
    val all = listOf(ADGUARD, CONTROLD)

    private fun eq(a: String, b: String) = a.trim().equals(b.trim(), ignoreCase = true)

    /** The preset whose three hostnames match the settings, or null for Custom. */
    fun detect(s: AppSettings): Preset? =
        all.firstOrNull { eq(it.filtering, s.filteringHost) && eq(it.unfiltered, s.unfilteredHost) && eq(it.family, s.familyHost) }

    fun apply(s: AppSettings, p: Preset) = s.copy(filteringHost = p.filtering, unfilteredHost = p.unfiltered, familyHost = p.family)

    fun isAdGuard(host: String): Boolean { val h = host.trim().lowercase(); return h.endsWith("adguard-dns.com") || h.endsWith("adguard-dns.io") }
    fun isControlD(host: String): Boolean = host.trim().lowercase().endsWith(".controld.com")
    fun brand(host: String): String? = when { isAdGuard(host) -> "AdGuard"; isControlD(host) -> "Control D"; else -> null }

    /** Short name for what is active now, for the Home screen. */
    fun label(spec: String, s: AppSettings): String {
        val brand = brand(spec)
        val role = when {
            eq(spec, s.unfilteredHost) -> "non-filtering"
            eq(spec, s.familyHost) -> "family"
            isAdGuard(spec) && !eq(spec, Defaults.FILTERING) -> "personal ($spec)"
            else -> "filtering"
        }
        return if (brand == null) (if (role == "filtering") "Custom ($spec)" else "Custom $role") else "$brand $role"
    }
}
