package app.dnscontroller.core

import java.net.IDN

/** Domain validation and AdGuard rule generation / parsing. */
object DomainRules {
    const val BEGIN = "! --- DNS Controller exceptions begin (managed, do not edit) ---"
    const val END = "! --- DNS Controller exceptions end ---"

    /** Returns the normalized ASCII domain, or null if [input] is not a plain hostname. */
    fun normalize(input: String): String? {
        var s = input.trim().lowercase().trimEnd('.')
        if (s.isEmpty() || s.any { it.isWhitespace() } || s.length > 253) return null
        if (s.any { it in "/:*?#@\\|^$,;\"'" }) return null
        s = try { IDN.toASCII(s, IDN.USE_STD3_ASCII_RULES) } catch (e: Exception) { return null }
        val labels = s.split('.')
        if (labels.size < 2 || s.length > 253) return null
        for (l in labels) {
            if (l.isEmpty() || l.length > 63 || l.startsWith('-') || l.endsWith('-')) return null
            if (!l.all { it in 'a'..'z' || it in '0'..'9' || it == '-' }) return null
        }
        if (labels.last().all { it in '0'..'9' }) return null // IP address or numeric TLD
        if (labels.last().length < 2) return null
        return s
    }

    fun isValid(input: String) = normalize(input) != null

    fun rule(e: ExceptionEntry): String? {
        val d = normalize(e.domain) ?: return null
        return if (e.includeSubdomains) "@@||$d^" else "@@|$d^"
    }

    fun rules(list: List<ExceptionEntry>): List<String> =
        list.filter { it.enabled }.mapNotNull { rule(it) }.distinct()

    /** The managed block: begin marker, rules, end marker. */
    fun block(list: List<ExceptionEntry>): List<String> = listOf(BEGIN) + rules(list) + END

    /** Remove an earlier managed block from [existing], keep everything else, append the fresh block. */
    fun merge(existing: List<String>, list: List<ExceptionEntry>): List<String> {
        val kept = ArrayList<String>()
        var inBlock = false
        for (l in existing) {
            when {
                l.trim() == BEGIN -> inBlock = true
                l.trim() == END -> inBlock = false
                !inBlock -> kept += l
            }
        }
        return kept + block(list)
    }

    /** A BEGIN marker without its END (or an END without BEGIN): merging would drop foreign rules. */
    fun damagedBlock(existing: List<String>): Boolean {
        var open = false
        for (l in existing) when (l.trim()) {
            BEGIN -> { if (open) return true; open = true }
            END -> { if (!open) return true; open = false }
        }
        return open
    }

    /** Rules currently in the account's managed block. */
    fun managedRules(existing: List<String>): List<String> {
        val out = ArrayList<String>(); var inBlock = false
        for (l in existing) when {
            l.trim() == BEGIN -> inBlock = true
            l.trim() == END -> inBlock = false
            inBlock -> out += l.trim()
        }
        return out
    }

    /** Parse a plain list: bare domains, or @@||domain^ / @@|domain^ rules. Invalid lines are returned separately. */
    fun parseImport(text: String): Pair<List<ExceptionEntry>, List<String>> {
        val ok = ArrayList<ExceptionEntry>(); val bad = ArrayList<String>()
        var n = 0
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("!") || line.startsWith("#")) continue
            var sub = true; var body = line
            if (line.startsWith("@@||")) { body = line.removePrefix("@@||") }
            else if (line.startsWith("@@|")) { body = line.removePrefix("@@|"); sub = false }
            body = body.removeSuffix("^")
            val d = normalize(body)
            if (d == null) bad += line else ok += ExceptionEntry("imp${System.nanoTime()}_${n++}", d, sub)
        }
        return ok to bad
    }
}
