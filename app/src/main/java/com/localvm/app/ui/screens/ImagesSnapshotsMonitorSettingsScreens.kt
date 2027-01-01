package com.localvm.app.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.localvm.app.core.model.NetworkIsolationMode
import com.localvm.app.ui.theme.LocalVmColors
import com.localvm.app.ui.viewmodel.LocalVmViewModel
import java.util.Locale

@Composable
fun ImagesScreen(viewModel: LocalVmViewModel) {
    val images by viewModel.images.collectAsStateWithLifecycle()
    var bundleName by remember { mutableStateOf("AOSP 14 ARM64") }
    var kernelUri by remember { mutableStateOf<Uri?>(null) }
    var systemUri by remember { mutableStateOf<Uri?>(null) }

    val kernelPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        kernelUri = uri
    }
    val systemPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        systemUri = uri
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text("Guest Images", style = MaterialTheme.typography.headlineSmall, color = LocalVmColors.TextPrimary)
            Text("Read-only AOSP ARM64 base images verified via SHA-256", style = MaterialTheme.typography.bodyMedium, color = LocalVmColors.TextSecondary)
        }

        item {
            SurfaceCard(title = "Register AOSP ARM64 Bundle") {
                OutlinedTextField(
                    value = bundleName,
                    onValueChange = { bundleName = it },
                    label = { Text("Image Label") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { kernelPicker.launch(arrayOf("*/*")) },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(if (kernelUri != null) "Kernel Selected" else "Select Kernel")
                    }
                    OutlinedButton(
                        onClick = { systemPicker.launch(arrayOf("*/*")) },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(if (systemUri != null) "System Selected" else "Select system.img")
                    }
                }
                Button(
                    onClick = {
                        val k = kernelUri
                        val s = systemUri
                        if (k != null && s != null) {
                            viewModel.registerAospGuestBundle(
                                name = bundleName,
                                androidVersion = "AOSP 14",
                                apiLevel = 34,
                                kernelUri = k,
                                systemUri = s
                            )
                            kernelUri = null
                            systemUri = null
                        }
                    },
                    enabled = kernelUri != null && systemUri != null && bundleName.isNotBlank(),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Verify & Register Read-Only Image")
                }
            }
        }

        if (images.isEmpty()) {
            item {
                SurfaceCard(title = "No Base Images Registered") {
                    Text(
                        text = "Select an ARM64 Linux kernel and AOSP system.img above to register a read-only base image.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = LocalVmColors.TextSecondary
                    )
                }
            }
        } else {
            items(images, key = { it.id }) { img ->
                SurfaceCard(title = img.name) {
                    MetricRow("Android", "${img.androidVersion} (API ${img.apiLevel})")
                    MetricRow("Arch", img.architecture)
                    MetricRow("Size", "${String.format(Locale.US, "%.1f", img.sizeBytes / (1024.0 * 1024.0))} MB")
                    MetricRow("Read-Only Lock", if (img.isReadOnlyVerified) "Verified" else "Unverified")
                    MetricRow("SHA-256", img.sha256Checksum.take(16) + "...")
                    OutlinedButton(onClick = { viewModel.deleteGuestImage(img.id) }) {
                        Text("Remove Image")
                    }
                }
            }
        }
    }
}

@Composable
fun SnapshotsScreen(viewModel: LocalVmViewModel) {
    val snapshots by viewModel.snapshots.collectAsStateWithLifecycle()

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text("Snapshots", style = MaterialTheme.typography.headlineSmall, color = LocalVmColors.TextPrimary)
            Text("Backend-aware disk and VM state snapshots", style = MaterialTheme.typography.bodyMedium, color = LocalVmColors.TextSecondary)
        }
        if (snapshots.isEmpty()) {
            item {
                SurfaceCard(title = "No Snapshots Available") {
                    Text(
                        text = "Create snapshots from any stopped Virtual Phone under the VMs tab. Backends explicitly report Disk-Only vs. Full State support.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = LocalVmColors.TextSecondary
                    )
                }
            }
        } else {
            items(snapshots, key = { it.id }) { snap ->
                SurfaceCard(title = snap.name) {
                    MetricRow("VM ID", snap.vmId)
                    MetricRow("Snapshot Type", snap.snapshotKind)
                    MetricRow("Backend", snap.backendType)
                    MetricRow("Size", "${snap.sizeBytes / (1024L * 1024L)} MB")
                    MetricRow("Integrity", if (snap.isIntegrityVerified) "Verified" else "Unverified")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { viewModel.restoreSnapshot(snap) }) {
                            Text("Restore")
                        }
                        OutlinedButton(onClick = { viewModel.verifySnapshot(snap) }) {
                            Text("Verify SHA-256")
                        }
                        OutlinedButton(onClick = { viewModel.deleteSnapshot(snap) }) {
                            Text("Delete")
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ResourceMonitorScreen(viewModel: LocalVmViewModel) {
    val telemetry by viewModel.telemetry.collectAsStateWithLifecycle()
    val vms by viewModel.vms.collectAsStateWithLifecycle()
    val samples by viewModel.vmResourceSamples.collectAsStateWithLifecycle()
    val events by viewModel.events.collectAsStateWithLifecycle()

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text("Resource Monitor", style = MaterialTheme.typography.headlineSmall, color = LocalVmColors.TextPrimary)
            Text("Live host /proc/stat & memory telemetry + per-VM RSS metrics", style = MaterialTheme.typography.bodyMedium, color = LocalVmColors.TextSecondary)
        }
        item {
            SurfaceCard(title = "Host System Metrics") {
                MetricRow("Host CPU Load", telemetry.cpuUtilizationPercent?.let { "${String.format(Locale.US, "%.1f", it)}%" } ?: "Sampling...")
                MetricRow("Available RAM", "${telemetry.availableRamMb} MB / ${telemetry.totalRamMb} MB")
                MetricRow("Free Storage", "${String.format(Locale.US, "%.2f", telemetry.freeStorageGb)} GB / ${String.format(Locale.US, "%.2f", telemetry.totalStorageGb)} GB")
                MetricRow("Thermal Status", telemetry.thermalStatusLabel)
                MetricRow("Thermal Sensor", telemetry.thermalCelsius?.let { "${String.format(Locale.US, "%.1f", it)} °C" } ?: "Unavailable")
                MetricRow("Running VM Processes", telemetry.activeVmProcessCount.toString())
            }
        }

        val runningVms = vms.filter { it.vm.status == "RUNNING" }
        item {
            SurfaceCard(title = "Active VM Instances (${runningVms.size})") {
                if (runningVms.isEmpty()) {
                    Text(
                        text = "No VM processes currently executing.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = LocalVmColors.TextSecondary
                    )
                } else {
                    runningVms.forEach { item ->
                        val s = samples[item.vm.id]
                        MetricRow(
                            label = item.vm.displayName,
                            value = if (s != null) "PID ${s.pid} · ${s.rssMemoryMb} MB RSS" else "Probing..."
                        )
                    }
                }
            }
        }

        item {
            Text("Security & Lifecycle Events", style = MaterialTheme.typography.titleMedium, color = LocalVmColors.TextPrimary)
        }
        items(events.take(12), key = { it.id }) { ev ->
            SurfaceCard(title = null) {
                MetricRow(ev.eventType, ev.severity)
                Text(ev.summary, style = MaterialTheme.typography.bodyMedium, color = LocalVmColors.TextPrimary)
                if (ev.detail.isNotBlank()) {
                    Text(ev.detail, style = MaterialTheme.typography.bodyMedium, color = LocalVmColors.TextSecondary)
                }
            }
        }
    }
}

@Composable
fun SettingsScreen(
    viewModel: LocalVmViewModel,
    onOpenCompatibility: () -> Unit
) {
    val rootStatus by viewModel.rootStatus.collectAsStateWithLifecycle()
    val report by viewModel.compatibilityReport.collectAsStateWithLifecycle()
    val prefs by viewModel.preferences.collectAsStateWithLifecycle()
    val events by viewModel.events.collectAsStateWithLifecycle()

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text("Settings", style = MaterialTheme.typography.headlineSmall, color = LocalVmColors.TextPrimary)
        }
        item {
            SurfaceCard(title = "Root & Privilege Isolation") {
                MetricRow("Root Granted", if (rootStatus.isRootGranted) "Yes" else "No")
                MetricRow("su Binary", rootStatus.suBinaryPath ?: "Not found")
                MetricRow("SELinux Mode", rootStatus.selinuxMode)
                MetricRow("Command Mode", "Strict Enum Allowlist Only")
                MetricRow("Audit Events Logged", events.size.toString())
            }
        }
        item {
            SurfaceCard(title = "Default VM & Network Policy") {
                MetricRow("Default vCPUs / RAM", "${prefs.defaultCpuCores} vCPU · ${prefs.defaultRamMb} MB")
                MetricRow("Default Storage / Display", "${prefs.defaultStorageGb} GB · ${prefs.defaultDisplayWidth}x${prefs.defaultDisplayHeight}")
                MetricRow("Default Network Mode", prefs.defaultNetworkMode.name)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    NetworkIsolationMode.entries.forEach { mode ->
                        OutlinedButton(
                            onClick = { viewModel.updatePreferences(prefs.copy(defaultNetworkMode = mode)) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                when (mode) {
                                    NetworkIsolationMode.ISOLATED_NAT -> "NAT"
                                    NetworkIsolationMode.HOST_ONLY_RESTRICTED -> "Host-Only"
                                    NetworkIsolationMode.AIRGAPPED -> "Airgap"
                                }
                            )
                        }
                    }
                }
            }
        }
        item {
            SurfaceCard(title = "Virtualization Engine, Storage & Backup") {
                MetricRow("Selected Backend", report?.selectedBackend?.name ?: "NONE")
                MetricRow("VM Directory", viewModel.getStorageDirectoryPath())
                OutlinedButton(
                    onClick = onOpenCompatibility,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Inspect Hardware Compatibility")
                }
                Button(
                    onClick = { viewModel.exportBackupToAppFiles() },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Export Metadata Backup Manifest")
                }
            }
        }
    }
}
