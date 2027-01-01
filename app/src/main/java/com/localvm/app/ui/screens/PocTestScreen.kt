package com.localvm.app.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.localvm.app.core.model.VmLifecycleState
import com.localvm.app.core.virt.SupportedVmmBinary
import com.localvm.app.ui.theme.LocalVmColors
import com.localvm.app.ui.viewmodel.LocalVmViewModel

/**
 * Phase 2 Virtualization Proof-of-Concept Runner:
 * Provision VMM binary -> Verify ARM64 Linux kernel Image -> Validate Startup & Serial Console -> Validate Shutdown.
 */
@Composable
fun PocTestScreen(
    viewModel: LocalVmViewModel,
    onBack: () -> Unit
) {
    val binaries by viewModel.vmmBinaries.collectAsStateWithLifecycle()
    val artifacts by viewModel.pocArtifacts.collectAsStateWithLifecycle()
    val session by viewModel.pocSession.collectAsStateWithLifecycle()
    val report by viewModel.compatibilityReport.collectAsStateWithLifecycle()

    var pendingBinaryType by remember { mutableStateOf(SupportedVmmBinary.CROSVM) }

    val binaryPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { viewModel.importVmmBinary(pendingBinaryType, it) }
    }
    val kernelPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { viewModel.importPocKernel(it) }
    }
    val initrdPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { viewModel.importPocInitramfs(it) }
    }

    val isRunning = session.lifecycleState == VmLifecycleState.RUNNING ||
        session.lifecycleState == VmLifecycleState.STARTING
    val canStartPoc = !isRunning &&
        (report?.canCreateHardwareVm == true || report?.canRunSoftwareFallback == true) &&
        (artifacts?.isReadyForBootTest == true)

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Phase 2 PoC Runner",
                        style = MaterialTheme.typography.headlineSmall,
                        color = LocalVmColors.TextPrimary
                    )
                    Text(
                        text = "VMM integration, startup/shutdown validation & minimal ARM64 guest console",
                        style = MaterialTheme.typography.bodyMedium,
                        color = LocalVmColors.TextSecondary
                    )
                }
                OutlinedButton(onClick = onBack) {
                    Text("Back")
                }
            }
        }

        item {
            SurfaceCard(title = "1. VMM Binary Provisioning") {
                binaries.forEach { bin ->
                    MetricRow(
                        label = bin.type.displayName,
                        value = when {
                            !bin.exists -> "Not provisioned"
                            !bin.isArm64Elf -> "Invalid ELF (not ARM64)"
                            else -> bin.versionLine?.take(28) ?: "ARM64 ELF ready"
                        }
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            pendingBinaryType = SupportedVmmBinary.CROSVM
                            binaryPicker.launch(arrayOf("*/*"))
                        },
                        border = BorderStroke(1.dp, LocalVmColors.BorderSubtle),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Import crosvm")
                    }
                    OutlinedButton(
                        onClick = {
                            pendingBinaryType = SupportedVmmBinary.QEMU_AARCH64
                            binaryPicker.launch(arrayOf("*/*"))
                        },
                        border = BorderStroke(1.dp, LocalVmColors.BorderSubtle),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Import QEMU")
                    }
                }
            }
        }

        item {
            SurfaceCard(title = "2. Minimal ARM64 Guest Artifacts") {
                val art = artifacts
                MetricRow(
                    label = "Linux Kernel (Image)",
                    value = when {
                        art?.kernelPath == null -> "Missing"
                        art.kernelValidArm64 -> "ARM64 valid (${String.format("%.1f", art.kernelSizeMb)} MB)"
                        else -> "Invalid ARM64 header"
                    }
                )
                MetricRow(
                    label = "Initramfs (Optional)",
                    value = if (art?.initramfsPath != null) "${String.format("%.1f", art.initramfsSizeMb)} MB" else "None"
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { kernelPicker.launch(arrayOf("*/*")) },
                        border = BorderStroke(1.dp, LocalVmColors.BorderSubtle),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Select Kernel")
                    }
                    OutlinedButton(
                        onClick = { initrdPicker.launch(arrayOf("*/*")) },
                        border = BorderStroke(1.dp, LocalVmColors.BorderSubtle),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Select Initramfs")
                    }
                }
            }
        }

        item {
            SurfaceCard(title = "3. PoC Lifecycle Validation") {
                MetricRow("State", session.lifecycleState.name)
                MetricRow("Backend", session.activeBackend.name)
                MetricRow("Live VMM PID", session.pid?.toString() ?: "None")
                MetricRow("RSS Memory", session.rssMemoryMb?.let { "$it MB" } ?: "—")
                MetricRow("Startup Verified", if (session.startupValidated) "Passed" else "Pending")
                MetricRow("Kernel Serial Seen", if (session.kernelBootDetected) "Passed" else "Pending")
                MetricRow("Shutdown Verified", if (session.shutdownValidated) "Passed" else "Pending")

                session.lastError?.let { err ->
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodyMedium,
                        color = LocalVmColors.StatusRed
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { viewModel.startPocVm(preferQemu = false) },
                        enabled = canStartPoc,
                        colors = ButtonDefaults.buttonColors(containerColor = LocalVmColors.BlueAccent),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Start PoC VM")
                    }
                    OutlinedButton(
                        onClick = { viewModel.stopPocVm() },
                        enabled = isRunning,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Validate Shutdown")
                    }
                }
            }
        }

        item {
            Text(
                text = "Serial Console Output (ttyS0 / ttyAMA0)",
                style = MaterialTheme.typography.titleMedium,
                color = LocalVmColors.TextPrimary
            )
        }

        if (session.consoleLines.isEmpty()) {
            item {
                SurfaceCard(title = null) {
                    Text(
                        text = "No serial console output captured yet. Start the Phase 2 PoC VM on a compatible physical device to inspect guest kernel boot logs.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = LocalVmColors.TextSecondary
                    )
                }
            }
        } else {
            items(session.consoleLines.takeLast(60)) { line ->
                Text(
                    text = line,
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.labelMedium,
                    color = LocalVmColors.TextPrimary
                )
            }
        }
    }
}
