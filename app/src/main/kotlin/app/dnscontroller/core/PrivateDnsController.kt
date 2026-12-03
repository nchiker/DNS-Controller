package app.dnscontroller.core

/** Thin seam over Settings.Global so the controller can be tested without a device. */
interface SecureSettings {
    fun hasPermission(): Boolean
    fun get(key: String): String?
    /** @throws SecurityException when WRITE_SECURE_SETTINGS is missing. */
    fun put(key: String, value: String?)
}

interface OriginalStore {
    suspend fun load(): OriginalConfig?
    suspend fun save(o: OriginalConfig)
}

sealed interface ApplyResult {
    data object Applied : ApplyResult
    data object Unchanged : ApplyResult
    data object NoPermission : ApplyResult
    data class Failed(val message: String) : ApplyResult
}

/** The only class that writes Private DNS. Touches private_dns_mode and private_dns_specifier and nothing else. */
class PrivateDnsController(private val ss: SecureSettings, private val originals: OriginalStore) {
    companion object { const val KEY_MODE = "private_dns_mode"; const val KEY_SPECIFIER = "private_dns_specifier" }

    fun hasPermission() = ss.hasPermission()

    /** What Android is using right now, or null if the stored mode is unrecognised. */
    fun current(): DnsConfig? {
        val raw = ss.get(KEY_MODE)
        // Android treats an unset mode as opportunistic.
        val mode = if (raw == null) PrivateDnsMode.OPPORTUNISTIC else PrivateDnsMode.fromRaw(raw) ?: return null
        return DnsConfig(mode, ss.get(KEY_SPECIFIER))
    }

    /** Saves the system's configuration once, before we first change it. Never overwrites a saved original. */
    suspend fun captureOriginalIfNeeded(): OriginalConfig? {
        originals.load()?.let { return it }
        if (!ss.hasPermission()) return null
        val o = OriginalConfig(ss.get(KEY_MODE), ss.get(KEY_SPECIFIER))
        originals.save(o)
        return o
    }

    suspend fun apply(target: DnsConfig): ApplyResult {
        if (!ss.hasPermission()) return ApplyResult.NoPermission
        if (target.mode == PrivateDnsMode.HOSTNAME && target.specifier.isNullOrBlank())
            return ApplyResult.Failed("No hostname configured")
        if (target.sameAs(current())) return ApplyResult.Unchanged // avoid repeated writes
        captureOriginalIfNeeded()
        return try {
            // Hostname first, then mode, so the mode never points at a stale hostname.
            if (target.mode == PrivateDnsMode.HOSTNAME) ss.put(KEY_SPECIFIER, target.specifier!!.trim())
            ss.put(KEY_MODE, target.mode.raw)
            ApplyResult.Applied
        } catch (e: SecurityException) {
            ApplyResult.NoPermission
        } catch (e: Exception) {
            ApplyResult.Failed(e.javaClass.simpleName)
        }
    }

    /** Puts back exactly what was saved. Returns Unchanged if nothing was ever saved. */
    suspend fun restoreOriginal(): ApplyResult {
        val o = originals.load() ?: return ApplyResult.Unchanged
        if (!ss.hasPermission()) return ApplyResult.NoPermission
        return try {
            ss.put(KEY_SPECIFIER, o.specifier)
            ss.put(KEY_MODE, o.mode)
            ApplyResult.Applied
        } catch (e: SecurityException) { ApplyResult.NoPermission }
        catch (e: Exception) { ApplyResult.Failed(e.javaClass.simpleName) }
    }
}
