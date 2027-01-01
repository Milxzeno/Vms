package com.localvm.app.core.vm

import android.content.Context
import com.localvm.app.core.model.NetworkIsolationMode

data class DefaultVmPreferences(
    val defaultCpuCores: Int = 2,
    val defaultRamMb: Int = 1536,
    val defaultStorageGb: Int = 8,
    val defaultDisplayWidth: Int = 720,
    val defaultDisplayHeight: Int = 1280,
    val defaultNetworkMode: NetworkIsolationMode = NetworkIsolationMode.ISOLATED_NAT,
    val verboseLoggingEnabled: Boolean = true
)

class PreferencesStore(context: Context) {
    private val prefs = context.getSharedPreferences("localvm_settings", Context.MODE_PRIVATE)

    fun load(): DefaultVmPreferences = DefaultVmPreferences(
        defaultCpuCores = prefs.getInt("cpu_cores", 2),
        defaultRamMb = prefs.getInt("ram_mb", 1536),
        defaultStorageGb = prefs.getInt("storage_gb", 8),
        defaultDisplayWidth = prefs.getInt("display_w", 720),
        defaultDisplayHeight = prefs.getInt("display_h", 1280),
        defaultNetworkMode = runCatching {
            NetworkIsolationMode.valueOf(prefs.getString("net_mode", NetworkIsolationMode.ISOLATED_NAT.name)!!)
        }.getOrDefault(NetworkIsolationMode.ISOLATED_NAT),
        verboseLoggingEnabled = prefs.getBoolean("verbose_logging", true)
    )

    fun save(updated: DefaultVmPreferences) {
        prefs.edit()
            .putInt("cpu_cores", updated.defaultCpuCores)
            .putInt("ram_mb", updated.defaultRamMb)
            .putInt("storage_gb", updated.defaultStorageGb)
            .putInt("display_w", updated.defaultDisplayWidth)
            .putInt("display_h", updated.defaultDisplayHeight)
            .putString("net_mode", updated.defaultNetworkMode.name)
            .putBoolean("verbose_logging", updated.verboseLoggingEnabled)
            .apply()
    }
}
