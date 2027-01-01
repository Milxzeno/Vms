package com.localvm.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.localvm.app.core.model.VmLifecycleState
import com.localvm.app.ui.theme.LocalVmColors
import com.localvm.app.ui.viewmodel.LocalVmViewModel

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VirtualPhonesScreen(
    viewModel: LocalVmViewModel,
    onCreateVm: () -> Unit,
    onOpenCompatibility: () -> Unit,
    onOpenDisplay: (String) -> Unit
) {
    val vms by viewModel.vms.collectAsStateWithLifecycle()
    val report by viewModel.compatibilityReport.collectAsStateWithLifecycle()
    val samples by viewModel.vmResourceSamples.collectAsStateWithLifecycle()
    val canLaunch = report?.canCreateHardwareVm == true || report?.canRunSoftwareFallback == true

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
                Text(
                    text = "Virtual Phones",
                    style = MaterialTheme.typography.headlineSmall,
                    color = LocalVmColors.TextPrimary
                )
                Button(
                    onClick = onCreateVm,
                    enabled = canLaunch,
                    colors = ButtonDefaults.buttonColors(containerColor = LocalVmColors.BlueAccent)
                ) {
                    Text("Create Virtual Phone")
                }
            }
        }

        if (!canLaunch) {
            item {
                SurfaceCard(title = "VM Creation Disabled") {
                    Text(
                        text = "Hardware virtualization (/dev/kvm) and Root access must be verified before creating or booting Android Guest VMs.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = LocalVmColors.TextSecondary
                    )
                    OutlinedButton(onClick = onOpenCompatibility) {
                        Text("Inspect Compatibility Report")
                    }
                }
            }
        }

        if (vms.isEmpty()) {
            item {
                SurfaceCard(title = "No Virtual Phones Registered") {
                    Text(
                        text = "Register an AOSP ARM64 guest image under Images and create an independent virtual phone configuration.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = LocalVmColors.TextSecondary
                    )
                }
            }
        } else {
            items(vms, key = { it.vm.id }) { item ->
                val vm = item.vm
                val cfg = item.config
                val live = samples[vm.id]
                val isRunning = vm.status == VmLifecycleState.RUNNING.name
                val isPaused = vm.status == VmLifecycleState.PAUSED.name
                val isError = vm.status == VmLifecycleState.ERROR.name

                SurfaceCard(title = vm.displayName) {
                    Text(
                        text = "${vm.androidVersion} · ${vm.status} · ${vm.backendType}",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (isError) LocalVmColors.StatusRed else LocalVmColors.BlueAccent
                    )
                    if (cfg != null) {
                        MetricRow("Compute", "${cfg.cpuCores} vCPU · ${cfg.ramMb} MB RAM")
                        MetricRow("Storage / Display", "${cfg.storageGb} GB · ${cfg.displayWidth}x${cfg.displayHeight}")
                        MetricRow("Network", cfg.networkMode)
                    }
                    if (live != null) {
                        MetricRow("Live RSS / Disk", "${live.rssMemoryMb} MB RSS · ${live.diskUsedMb} MB disk")
                    }
                    vm.lastErrorMessage?.let { err ->
                        Text(text = err, style = MaterialTheme.typography.bodyMedium, color = LocalVmColors.StatusRed)
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (!isRunning && !isPaused) {
                            Button(
                                onClick = { viewModel.startVm(vm.id) },
                                enabled = canLaunch
                            ) {
                                Text("Start")
                            }
                        }
                        if (isRunning) {
                            Button(
                                onClick = { onOpenDisplay(vm.id) },
                                colors = ButtonDefaults.buttonColors(containerColor = LocalVmColors.VioletAccent)
                            ) {
                                Text("Display")
                            }
                            OutlinedButton(onClick = { viewModel.pauseVm(vm.id) }) {
                                Text("Pause")
                            }
                        }
                        if (isPaused) {
                            Button(onClick = { viewModel.resumeVm(vm.id) }) {
                                Text("Resume")
                            }
                        }
                        if (isRunning || isPaused) {
                            OutlinedButton(onClick = { viewModel.stopVm(vm.id) }) {
                                Text("Stop")
                            }
                        }
                        if (isError) {
                            OutlinedButton(onClick = { viewModel.recoverVm(vm.id) }) {
                                Text("Recover")
                            }
                        }
                        if (!isRunning && !isPaused) {
                            OutlinedButton(onClick = { viewModel.createSnapshot(vm.id, "${vm.displayName} Snap") }) {
                                Text("Snapshot")
                            }
                            OutlinedButton(onClick = { viewModel.cloneVm(vm.id, "${vm.displayName} Copy") }) {
                                Text("Clone")
                            }
                        }
                        OutlinedButton(onClick = { viewModel.deleteVm(vm.id) }) {
                            Text("Delete")
                        }
                    }
                }
            }
        }
    }
}
