package app.dnscontroller.data

import app.dnscontroller.core.*
import org.json.JSONArray
import org.json.JSONObject

/** Export/import of settings, trusted networks and exceptions. Never includes the AdGuard API key. */
object Backup {
    data class Data(val settings: AppSettings, val trusted: List<TrustedNetwork>, val exceptions: List<ExceptionEntry>)

    fun encode(d: Data): String = JSONObject().put("app", "dnscontroller").put("version", 1)
        .put("settings", JSONObject(Codec.enc(d.settings)))
        .put("trusted", JSONArray(Codec.enc(d.trusted)))
        .put("exceptions", JSONArray(Codec.encEx(d.exceptions))).toString(2)

    /** Null if the text is not one of our exports. */
    fun decode(text: String): Data? = try {
        val o = JSONObject(text)
        if (o.optString("app") != "dnscontroller") null
        else Data(Codec.settings(o.getJSONObject("settings").toString()), Codec.trusted(o.getJSONArray("trusted").toString()), Codec.exceptions(o.getJSONArray("exceptions").toString()))
    } catch (e: Exception) { null }
}
