package app.dnscontroller.data

import app.dnscontroller.core.DomainRules
import app.dnscontroller.core.ExceptionEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** Minimal client for the official AdGuard DNS API (https://api.adguard-dns.io/oapi/v1, API-key auth). */
class AdGuardApi(private val base: String = "https://api.adguard-dns.io", private val http: Http = UrlConnectionHttp()) {
    data class Resp(val code: Int, val body: String)
    fun interface Http { fun call(method: String, url: String, apiKey: String, body: String?): Resp }

    class UrlConnectionHttp : Http {
        override fun call(method: String, url: String, apiKey: String, body: String?): Resp {
            val c = URL(url).openConnection() as HttpURLConnection
            try {
                c.instanceFollowRedirects = false; c.requestMethod = method; c.connectTimeout = 10000; c.readTimeout = 15000
                c.setRequestProperty("Authorization", "ApiKey $apiKey"); c.setRequestProperty("Accept", "application/json")
                if (body != null) { c.doOutput = true; c.setRequestProperty("Content-Type", "application/json"); c.outputStream.use { it.write(body.toByteArray()) } }
                val code = c.responseCode
                val s = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
                return Resp(code, s)
            } finally { c.disconnect() }
        }
    }

    /** Failures carry a message safe to show: never the key. */
    class ApiException(val kind: Kind, message: String) : Exception(message) { enum class Kind { AUTH, NOT_FOUND, SERVER, NETWORK, VERIFY } }

    data class Server(val id: String, val name: String, val isDefault: Boolean)
    data class Rules(val enabled: Boolean, val rules: List<String>)

    private fun call(method: String, path: String, key: String, body: String? = null): String {
        val r = try { http.call(method, base + path, key, body) } catch (e: Exception) { throw ApiException(ApiException.Kind.NETWORK, "Network error: ${e.javaClass.simpleName}") }
        return when (r.code) {
            in 200..299 -> r.body
            401, 403 -> throw ApiException(ApiException.Kind.AUTH, "AdGuard rejected the API key (HTTP ${r.code})")
            404 -> throw ApiException(ApiException.Kind.NOT_FOUND, "Not found (HTTP 404)")
            else -> throw ApiException(ApiException.Kind.SERVER, "AdGuard returned HTTP ${r.code}")
        }
    }

    private inline fun <T> parsing(f: () -> T): T = try { f() } catch (e: org.json.JSONException) { throw ApiException(ApiException.Kind.SERVER, "Unexpected response from AdGuard") }

    suspend fun servers(key: String): List<Server> = withContext(Dispatchers.IO) { parsing {
        val out = ArrayList<Server>()
        var cursor: String? = null
        repeat(20) {
            val b = JSONObject(call("GET", "/oapi/v2/dns_servers?limit=100" + (cursor?.let { "&cursor=" + java.net.URLEncoder.encode(it, "UTF-8") } ?: ""), key))
            val items = b.optJSONArray("items") ?: JSONArray()
            for (i in 0 until items.length()) items.getJSONObject(i).let { out += Server(it.getString("id"), it.optString("name"), it.optBoolean("default")) }
            cursor = b.optJSONObject("navigation")?.optJSONObject("next")?.optString("page_cursor")?.takeIf { it.isNotEmpty() }
            if (cursor == null) return@withContext out
        }
        out
    } }

    suspend fun rules(key: String, serverId: String): Rules = withContext(Dispatchers.IO) { parsing {
        val u = JSONObject(call("GET", "/oapi/v1/dns_servers/${enc(serverId)}/settings", key)).getJSONObject("user_rules_settings")
        val a = u.optJSONArray("rules") ?: JSONArray()
        Rules(u.optBoolean("enabled"), (0 until a.length()).map { a.getString(it) })
    } }

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")

    suspend fun putRules(key: String, serverId: String, r: Rules) = withContext(Dispatchers.IO) {
        val body = JSONObject().put("user_rules_settings", JSONObject().put("enabled", r.enabled).put("rules", JSONArray(r.rules))).toString()
        call("PUT", "/oapi/v1/dns_servers/${enc(serverId)}/settings", key, body); Unit
    }

    data class SyncResult(val rulesPushed: Int, val verifiedHash: String)

    /**
     * Read the account's rules, replace only our managed block, write, then READ BACK and compare.
     * Throws unless the read-back matches, so "synced" always means verified.
     */
    suspend fun sync(key: String, serverId: String, entries: List<ExceptionEntry>): SyncResult {
        val cur = rules(key, serverId)
        if (DomainRules.damagedBlock(cur.rules)) throw ApiException(ApiException.Kind.VERIFY, "The DNS Controller block in AdGuard is damaged. Remove it in the AdGuard dashboard, then sync again.")
        val merged = DomainRules.merge(cur.rules, entries)
        putRules(key, serverId, Rules(cur.enabled, merged)) // never flips the account's own on/off switch
        val back = rules(key, serverId)
        if (!back.enabled) throw ApiException(ApiException.Kind.VERIFY, "Custom rules are switched off in your AdGuard account. Turn them on there, then sync again.")
        if (back.rules != merged) throw ApiException(ApiException.Kind.VERIFY,
            "AdGuard did not return the rules we sent (read-back differs). Exceptions are NOT confirmed active.")
        val mine = DomainRules.managedRules(back.rules)
        return SyncResult(mine.size, hash(mine))
    }

    companion object {
        fun hash(rules: List<String>): String =
            MessageDigest.getInstance("SHA-256").digest(rules.sorted().joinToString("\n").toByteArray()).joinToString("") { "%02x".format(it) }.take(16)
    }
}
