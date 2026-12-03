package app.dnscontroller.data

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import app.dnscontroller.core.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

private val Context.ds by preferencesDataStore("dnscontroller")

data class SyncState(
    val serverId: String = "",
    val serverName: String = "",
    val lastSyncAt: Long = 0,
    /** Hash of the rules that were read back from AdGuard and matched. Empty = never verified. */
    val verifiedHash: String = "",
    val lastError: String = "",
)

/** All persistence. One JSON string per concern, so each write is atomic. */
class AppStore(private val ctx: Context) : OriginalStore {
    private val kSettings = stringPreferencesKey("settings")
    private val kTrusted = stringPreferencesKey("trusted")
    private val kExceptions = stringPreferencesKey("exceptions")
    private val kOverride = stringPreferencesKey("override")
    private val kOriginal = stringPreferencesKey("original")
    private val kSync = stringPreferencesKey("sync")
    private val kApiKey = stringPreferencesKey("apikey_enc")

    private fun <T> flow(k: Preferences.Key<String>, parse: (String?) -> T): Flow<T> = ctx.ds.data.map { parse(it[k]) }
    private suspend fun put(k: Preferences.Key<String>, v: String?) = ctx.ds.edit { if (v == null) it.remove(k) else it[k] = v }

    val settings = flow(kSettings, Codec::settings)
    val trusted = flow(kTrusted, Codec::trusted)
    val exceptions = flow(kExceptions, Codec::exceptions)
    val override = flow(kOverride, Codec::override)
    val sync = flow(kSync, Codec::sync)
    val hasApiKey: Flow<Boolean> = flow(kApiKey) { !it.isNullOrEmpty() }

    suspend fun setSettings(s: AppSettings) = put(kSettings, Codec.enc(s))
    suspend fun setTrusted(l: List<TrustedNetwork>) = put(kTrusted, Codec.enc(l))
    suspend fun setExceptions(l: List<ExceptionEntry>) = put(kExceptions, Codec.encEx(l))
    suspend fun setOverride(o: Override?) = put(kOverride, o?.let { Codec.enc(it) })
    suspend fun setSync(s: SyncState) = put(kSync, Codec.enc(s))
    suspend fun setApiKey(plain: String?) = put(kApiKey, plain?.takeIf { it.isNotBlank() }?.let { SecretStore.encrypt(it.trim()) })
    suspend fun apiKey(): String? = SecretStore.decrypt(ctx.ds.data.first()[kApiKey])

    override suspend fun load(): OriginalConfig? = Codec.original(ctx.ds.data.first()[kOriginal])
    override suspend fun save(o: OriginalConfig) { put(kOriginal, Codec.enc(o)) }
    suspend fun clearOriginal() = put(kOriginal, null)
    val original = flow(kOriginal, Codec::original)

    suspend fun settingsNow() = settings.first()
    suspend fun trustedNow() = trusted.first()
    suspend fun exceptionsNow() = exceptions.first()
    suspend fun overrideNow() = override.first()
}

/** JSON <-> model. org.json so it also runs in plain JVM unit tests. */
object Codec {
    private fun JSONObject.optStr(k: String): String? = if (isNull(k) || !has(k)) null else getString(k)
    private fun <T> arr(s: String?, f: (JSONObject) -> T): List<T> =
        if (s.isNullOrEmpty()) emptyList() else try {
            val a = JSONArray(s); (0 until a.length()).map { f(a.getJSONObject(it)) }
        } catch (e: Exception) { emptyList() }

    fun enc(s: AppSettings) = JSONObject().put("f", s.filteringHost).put("u", s.unfilteredHost).put("fam", s.familyHost)
        .put("useFam", s.useFamily).put("vpn", s.applyDuringVpn).put("ctl", s.controlEnabled)
        .put("enf", s.enforceAgainstExternalChange).put("tile", s.tileBypassMinutes).put("alert", s.alertOnFailure).put("onb", s.onboarded).toString()

    fun settings(s: String?): AppSettings {
        val d = AppSettings()
        if (s.isNullOrEmpty()) return d
        return try {
            val o = JSONObject(s)
            AppSettings(
                filteringHost = o.optString("f", d.filteringHost).ifBlank { d.filteringHost },
                unfilteredHost = o.optString("u", d.unfilteredHost).ifBlank { d.unfilteredHost },
                familyHost = o.optString("fam", d.familyHost).ifBlank { d.familyHost },
                useFamily = o.optBoolean("useFam", false), applyDuringVpn = o.optBoolean("vpn", false),
                controlEnabled = o.optBoolean("ctl", true), enforceAgainstExternalChange = o.optBoolean("enf", true),
                tileBypassMinutes = o.optInt("tile", 60), alertOnFailure = o.optBoolean("alert", true), onboarded = o.optBoolean("onb", false),
            )
        } catch (e: Exception) { d }
    }

    fun enc(l: List<TrustedNetwork>) = JSONArray(l.map {
        JSONObject().put("id", it.id).put("name", it.name).put("ssid", it.ssid).put("bssid", it.bssid ?: JSONObject.NULL)
            .put("mb", it.matchBssid).put("en", it.enabled).put("notes", it.notes).put("fp", it.fingerprint ?: JSONObject.NULL).put("fpm", it.fpMatch).put("pf", it.profile.name)
    }).toString()
    fun trusted(s: String?) = arr(s) {
        TrustedNetwork(it.getString("id"), it.getString("name"), it.getString("ssid"), it.optStr("bssid"),
            it.optBoolean("mb"), it.optBoolean("en", true), it.optString("notes", ""), it.optStr("fp"), it.optBoolean("fpm"), runCatching { NetProfile.valueOf(it.optString("pf")) }.getOrDefault(NetProfile.OFF))
    }

    fun encEx(l: List<ExceptionEntry>) = JSONArray(l.map {
        JSONObject().put("id", it.id).put("d", it.domain).put("sub", it.includeSubdomains).put("en", it.enabled).put("desc", it.description)
    }).toString()
    fun exceptions(s: String?) = arr(s) {
        ExceptionEntry(it.getString("id"), it.getString("d"), it.optBoolean("sub", true), it.optBoolean("en", true), it.optString("desc", ""))
    }

    fun enc(o: Override) = JSONObject().put("m", o.mode.name).put("exp", o.expiresAt ?: JSONObject.NULL).toString()
    fun override(s: String?): Override? = if (s.isNullOrEmpty()) null else try {
        val o = JSONObject(s)
        Override(OperatingMode.valueOf(o.getString("m")), if (o.isNull("exp")) null else o.getLong("exp"))
    } catch (e: Exception) { null }

    fun enc(o: OriginalConfig) = JSONObject().put("m", o.mode ?: JSONObject.NULL).put("s", o.specifier ?: JSONObject.NULL).toString()
    fun original(s: String?): OriginalConfig? = if (s.isNullOrEmpty()) null else try {
        val o = JSONObject(s); OriginalConfig(o.optStr("m"), o.optStr("s"))
    } catch (e: Exception) { null }

    fun enc(s: SyncState) = JSONObject().put("id", s.serverId).put("name", s.serverName).put("at", s.lastSyncAt)
        .put("hash", s.verifiedHash).put("err", s.lastError).toString()
    fun sync(s: String?): SyncState = if (s.isNullOrEmpty()) SyncState() else try {
        val o = JSONObject(s); SyncState(o.optString("id"), o.optString("name"), o.optLong("at"), o.optString("hash"), o.optString("err"))
    } catch (e: Exception) { SyncState() }
}
