package com.localvm.app.core.vm

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import com.localvm.app.core.model.HostTelemetrySnapshot
import com.localvm.app.core.model.LocalVmError
import com.localvm.app.core.model.LocalVmErrorCode
import com.localvm.app.core.model.VmConfigModel
import com.localvm.app.core.storage.StorageManager
import java.io.File

/**
 * Resource-aware scheduler preventing unsafe RAM, CPU, storage, or thermal oversubscription.
 * Samples real host /proc/stat CPU utilization deltas when readable.
 */
class ResourceScheduler(
    private val context: Context,
    private val storageManager: StorageManager
) {
    private var prevIdleJiffies: Long = 0L
    private var prevTotalJiffies: Long = 0L

    fun sampleHostTelemetry(activeVmCount: Int): HostTelemetrySnapshot {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mem = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mem)
        val totalRamMb = mem.totalMem / (1024L * 1024L)
        val availRamMb = mem.availMem / (1024L * 1024L)

        val thermalStatus = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            when (pm.currentThermalStatus) {
                PowerManager.THERMAL_STATUS_NONE -> "Nominal"
                PowerManager.THERMAL_STATUS_LIGHT -> "Light"
                PowerManager.THERMAL_STATUS_MODERATE -> "Moderate"
                PowerManager.THERMAL_STATUS_SEVERE -> "Severe"
                PowerManager.THERMAL_STATUS_CRITICAL,
                PowerManager.THERMAL_STATUS_EMERGENCY,
                PowerManager.THERMAL_STATUS_SHUTDOWN -> "Critical"
                else -> "Unknown"
            }
        } else "Unavailable"

        return HostTelemetrySnapshot(
            timestampEpochMs = System.currentTimeMillis(),
            cpuUtilizationPercent = sampleProcStatCpuPercent(),
            totalRamMb = totalRamMb,
            availableRamMb = availRamMb,
            freeStorageGb = storageManager.getAvailableStorageGb(),
            totalStorageGb = storageManager.getTotalStorageGb(),
            thermalCelsius = readThermalZoneCelsius(),
            thermalStatusLabel = thermalStatus,
            activeVmProcessCount = activeVmCount
        )
    }

    fun validateAllocationForCreation(requestedCpu: Int, requestedRamMb: Int, requestedStorageGb: Int): LocalVmError? {
        val hostCores = Runtime.getRuntime().availableProcessors()
        if (requestedCpu < 1 || requestedCpu > (hostCores - 1).coerceAtLeast(1)) {
            return LocalVmError(
                code = LocalVmErrorCode.INSUFFICIENT_RAM,
                message = "Requested CPU cores ($requestedCpu) exceed safe host limit.",
                technicalDetail = "Host exposes $hostCores logical cores; at least 1 core must remain reserved for Host Android UI.",
                recoveryGuidance = "Select between 1 and ${(hostCores - 1).coerceAtLeast(1)} vCPUs."
            )
        }

        val telemetry = sampleHostTelemetry(0)
        if (requestedRamMb > telemetry.totalRamMb * 0.65) {
            return LocalVmError(
                code = LocalVmErrorCode.INSUFFICIENT_RAM,
                message = "Requested RAM (${requestedRamMb} MB) exceeds safe 65% ceiling of host RAM (${telemetry.totalRamMb} MB).",
                technicalDetail = "Preventing host Android LMK (Low Memory Killer) termination.",
                recoveryGuidance = "Lower VM RAM allocation to <= ${(telemetry.totalRamMb * 0.65).toInt()} MB."
            )
        }

        if (requestedStorageGb + 2.0 > telemetry.freeStorageGb) {
            return LocalVmError(
                code = LocalVmErrorCode.INSUFFICIENT_STORAGE,
                message = "Insufficient free storage for ${requestedStorageGb} GB VM allocation.",
                technicalDetail = "Only ${String.format("%.2f", telemetry.freeStorageGb)} GB available; 2.0 GB host reserve required.",
                recoveryGuidance = "Free device storage or choose a smaller virtual disk size."
            )
        }
        return null
    }

    fun validateStartupResources(config: VmConfigModel, runningVmCount: Int): LocalVmError? {
        val telemetry = sampleHostTelemetry(runningVmCount)
        val requiredFreeMb = config.ramMb + 768L
        if (telemetry.availableRamMb < requiredFreeMb) {
            return LocalVmError(
                code = LocalVmErrorCode.INSUFFICIENT_RAM,
                message = "Insufficient available RAM to start ${config.name}.",
                technicalDetail = "Available=${telemetry.availableRamMb} MB, Required=${requiredFreeMb} MB (including 768 MB host reserve).",
                recoveryGuidance = "Stop another running Virtual Phone or close heavy host apps."
            )
        }

        if (telemetry.thermalStatusLabel == "Severe" || telemetry.thermalStatusLabel == "Critical") {
            return LocalVmError(
                code = LocalVmErrorCode.THERMAL_THROTTLING_BLOCK,
                message = "Host device thermal state (${telemetry.thermalStatusLabel}) blocks new VM startup.",
                technicalDetail = "Thermal zone=${telemetry.thermalCelsius ?: "N/A"} C",
                recoveryGuidance = "Allow the physical device to cool before starting additional VMs."
            )
        }
        return null
    }

    private fun sampleProcStatCpuPercent(): Float? {
        val procStat = File("/proc/stat")
        if (!procStat.exists() || !procStat.canRead()) return null
        return runCatching {
            val firstLine = procStat.bufferedReader().use { it.readLine() } ?: return@runCatching null
            val tokens = firstLine.trim().split(Regex("\\s+")).drop(1).mapNotNull { it.toLongOrNull() }
            if (tokens.size < 4) return@runCatching null
            val idle = tokens[3] + (tokens.getOrNull(4) ?: 0L)
            val total = tokens.sum()
            val result = if (prevTotalJiffies > 0L && total > prevTotalJiffies) {
                val deltaTotal = (total - prevTotalJiffies).toFloat()
                val deltaIdle = (idle - prevIdleJiffies).coerceAtLeast(0L).toFloat()
                (((deltaTotal - deltaIdle) / deltaTotal) * 100f).coerceIn(0f, 100f)
            } else {
                null
            }
            prevTotalJiffies = total
            prevIdleJiffies = idle
            result
        }.getOrNull()
    }

    private fun readThermalZoneCelsius(): Float? {
        val zone = File("/sys/class/thermal/thermal_zone0/temp")
        if (!zone.exists() || !zone.canRead()) return null
        return runCatching {
            val raw = zone.readText().trim().toFloat()
            if (raw > 1000f) raw / 1000f else raw
        }.getOrNull()
    }
}
