package com.localvm.app.ui.screens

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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.localvm.app.ui.theme.LocalVmColors
import com.localvm.app.ui.viewmodel.LocalVmViewModel

@Composable
fun CompatibilityReportScreen(
    viewModel: LocalVmViewModel,
    onBack: () -> Unit
) {
    val report by viewModel.compatibilityReport.collectAsStateWithLifecycle()
    val isProbing by viewModel.isProbing.collectAsStateWithLifecycle()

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
                        text = "Compatibility Report",
                        style = MaterialTheme.typography.headlineSmall,
                        color = LocalVmColors.TextPrimary
                    )
                    Text(
                        text = "Physical device hardware, EL2, KVM, and Root audit",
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
            SurfaceCard(title = "Assessment Summary") {
                val r = report
                if (r == null || isProbing) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator(color = LocalVmColors.BlueAccent)
                        Text("Running kernel and hardware probes...", color = LocalVmColors.TextSecondary)
                    }
                } else {
                    MetricRow("Overall Verdict", r.overallStatus.name)
                    MetricRow("CPU Arch", r.cpuArchitecture)
                    MetricRow("Root Access", if (r.hasRootAccess) "Granted" else "Denied")
                    MetricRow("Hardware KVM VM", if (r.canCreateHardwareVm) "Enabled" else "Disabled")
                    MetricRow("Active Backend", r.selectedBackend.name)
                }
                Button(
                    onClick = { viewModel.refreshCompatibility() },
                    enabled = !isProbing,
                    colors = ButtonDefaults.buttonColors(containerColor = LocalVmColors.VioletAccent),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Re-run Hardware Probes")
                }
            }
        }

        report?.let { r ->
            items(r.checks, key = { it.id }) { check ->
                SurfaceCard(title = check.title) {
                    Text(
                        text = "${check.status.name} · ${check.observedValue}",
                        style = MaterialTheme.typography.labelMedium,
                        color = compatibilityColor(check.status)
                    )
                    Text(
                        text = check.detail,
                        style = MaterialTheme.typography.bodyMedium,
                        color = LocalVmColors.TextSecondary
                    )
                    check.remediation?.let { guidance ->
                        Text(
                            text = "Action: $guidance",
                            style = MaterialTheme.typography.bodyMedium,
                            color = LocalVmColors.TextPrimary
                        )
                    }
                }
            }
        }
    }
}
