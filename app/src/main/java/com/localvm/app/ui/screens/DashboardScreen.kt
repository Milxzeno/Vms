package com.localvm.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.localvm.app.core.model.CompatibilityStatus
import com.localvm.app.ui.theme.LocalVmColors
import com.localvm.app.ui.viewmodel.LocalVmViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun DashboardScreen(
    viewModel: LocalVmViewModel,
    onOpenCompatibility: () -> Unit,
    onOpenPocRunner: () -> Unit,
    onOpenCreateVm: () -> Unit
) {
    val report by viewModel.compatibilityReport.collectAsStateWithLifecycle()
    val rootStatus by viewModel.rootStatus.collectAsStateWithLifecycle()
    val telemetry by viewModel.telemetry.collectAsStateWithLifecycle()
    val vms by viewModel.vms.collectAsStateWithLifecycle()
    val events by viewModel.events.collectAsStateWithLifecycle()

    val runningCount = vms.count { it.vm.status == "RUNNING" }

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
                Column {
                    Text(
                        text = "LocalVM",
                        style = MaterialTheme.typography.headlineSmall,
                        color = LocalVmColors.TextPrimary
                    )
                    Text(
                        text = "Local Android Virtualization Host",
                        style = MaterialTheme.typography.bodyMedium,
                        color = LocalVmColors.TextSecondary
                    )
                }
                Button(
                    onClick = onOpenCreateVm,
                    enabled = report?.canCreateHardwareVm == true || report?.canRunSoftwareFallback == true,
                    colors = ButtonDefaults.buttonColors(containerColor = LocalVmColors.BlueAccent)
                ) {
                    Text("New VM")
                }
            }
        }

        item {
            SurfaceCard(title = "Host & Virtualization Status") {
                MetricRow("Root Permission", if (rootStatus.isRootGranted) "Authorized (uid=0)" else "Denied / Unavailable")
                MetricRow("Virtualization", report?.overallStatus?.name ?: "Probing...")
                MetricRow("Selected VMM", report?.selectedBackend?.name ?: "NONE")
                MetricRow("EL2 / KVM", if (report?.kvmDevicePresent == true) "/dev/kvm present" else "KVM unavailable")
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onOpenCompatibility,
                        border = BorderStroke(1.dp, LocalVmColors.BorderSubtle),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Compatibility")
                    }
                    OutlinedButton(
                        onClick = onOpenPocRunner,
                        border = BorderStroke(1.dp, LocalVmColors.BorderSubtle),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Phase 2 PoC")
                    }
                }
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                CompactStatCard(
                    label = "Registered VMs",
                    value = vms.size.toString(),
                    modifier = Modifier.weight(1f)
                )
                CompactStatCard(
                    label = "Running VMs",
                    value = runningCount.toString(),
                    modifier = Modifier.weight(1f)
                )
            }
        }

        item {
            SurfaceCard(title = "Host Resources") {
                MetricRow("Available RAM", "${telemetry.availableRamMb} MB / ${telemetry.totalRamMb} MB")
                MetricRow("Free Storage", "${String.format(Locale.US, "%.2f", telemetry.freeStorageGb)} GB")
                MetricRow("Thermal Status", "${telemetry.thermalStatusLabel}${telemetry.thermalCelsius?.let { " (${String.format(Locale.US, "%.1f", it)} °C)" } ?: ""}")
                MetricRow("CPU Load", telemetry.cpuUtilizationPercent?.let { "${String.format(Locale.US, "%.1f", it)}%" } ?: "Unavailable")
            }
        }

        item {
            Text(
                text = "Recent VM Activity",
                style = MaterialTheme.typography.titleMedium,
                color = LocalVmColors.TextPrimary,
                modifier = Modifier.padding(top = 4.dp)
            )
        }

        if (events.isEmpty()) {
            item {
                SurfaceCard(title = null) {
                    Text(
                        text = "No VM lifecycle or audit events recorded yet.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = LocalVmColors.TextSecondary
                    )
                }
            }
        } else {
            items(events.take(8), key = { it.id }) { event ->
                SurfaceCard(title = null) {
                    Text(
                        text = event.summary,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = LocalVmColors.TextPrimary
                    )
                    Text(
                        text = "${event.eventType} · ${formatTimestamp(event.createdAtEpochMs)}",
                        style = MaterialTheme.typography.labelMedium,
                        color = LocalVmColors.TextSecondary
                    )
                    if (event.detail.isNotBlank()) {
                        Text(
                            text = event.detail,
                            style = MaterialTheme.typography.bodyMedium,
                            color = LocalVmColors.TextSecondary
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun SurfaceCard(
    title: String?,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = LocalVmColors.Surface),
        border = BorderStroke(1.dp, LocalVmColors.BorderSubtle)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (title != null) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = LocalVmColors.TextPrimary
                )
            }
            content()
        }
    }
}

@Composable
fun CompactStatCard(label: String, value: String, modifier: Modifier = Modifier) {
    SurfaceCard(title = null, modifier = modifier) {
        Text(text = label, style = MaterialTheme.typography.bodyMedium, color = LocalVmColors.TextSecondary)
        Text(text = value, style = MaterialTheme.typography.headlineSmall, color = LocalVmColors.TextPrimary)
    }
}

@Composable
fun MetricRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(text = label, style = MaterialTheme.typography.bodyMedium, color = LocalVmColors.TextSecondary)
        Text(text = value, style = MaterialTheme.typography.labelMedium, color = LocalVmColors.TextPrimary)
    }
}

fun compatibilityColor(status: CompatibilityStatus) = when (status) {
    CompatibilityStatus.SUPPORTED -> LocalVmColors.StatusGreen
    CompatibilityStatus.PARTIALLY_SUPPORTED,
    CompatibilityStatus.REQUIRES_CONFIGURATION -> LocalVmColors.StatusAmber
    CompatibilityStatus.UNSUPPORTED -> LocalVmColors.StatusRed
    CompatibilityStatus.UNKNOWN -> LocalVmColors.TextSecondary
}

private fun formatTimestamp(epochMs: Long): String {
    val sdf = SimpleDateFormat("HH:mm:ss", Locale.US)
    return sdf.format(Date(epochMs))
}
