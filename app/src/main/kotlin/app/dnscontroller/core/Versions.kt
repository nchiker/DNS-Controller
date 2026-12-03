package app.dnscontroller.core

object Versions {
    /** "v0.2.0" newer than "0.1.0"? Compares dotted numbers; anything unreadable is not newer. */
    fun isNewer(tag: String, installed: String): Boolean {
        fun parts(v: String) = Regex("\\d+").findAll(v.substringBefore('-')).map { it.value.toLong() }.toList()
        val a = parts(tag); val b = parts(installed)
        if (a.isEmpty()) return false
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }
}
