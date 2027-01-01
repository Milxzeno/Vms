package com.localvm.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.localvm.app.data.db.GuestImageEntity
import com.localvm.app.ui.theme.LocalVmColors
import com.localvm.app.ui.viewmodel.LocalVmViewModel

/**
 * 8-Step Create Virtual Phone Configuration Wizard (Section 12).
 */
@Composable
fun CreateVmWizardScreen(
    viewModel: LocalVmViewModel,
    onCancel: () -> Unit,
    onDone: () -> Unit
) {
    val images by viewModel.images.collectAsStateWithLifecycle()
    val prefs by viewModel.preferences.collectAsStateWithLifecycle()
    var step by remember { mutableIntStateOf(1) }
    var selectedImage by remember { mutableStateOf<GuestImageEntity?>(images.firstOrNull()) }
    var vmName by remember { mutableStateOf("Android Virtual Phone 01") }
    var cpuCores by remember { mutableIntStateOf(prefs.defaultCpuCores) }
    var ramMb by remember { mutableIntStateOf(prefs.defaultRamMb) }
    var storageGb by remember { mutableIntStateOf(prefs.defaultStorageGb) }
    var displayRes by remember { mutableStateOf(prefs.defaultDisplayWidth to prefs.defaultDisplayHeight) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(
            text = "Create Virtual Phone · Step $step of 8",
            style = MaterialTheme.typography.headlineSmall,
            color = LocalVmColors.TextPrimary
        )

        SurfaceCard(title = stepTitle(step)) {
            when (step) {
                1 -> {
                    if (images.isEmpty()) {
                        Text(
                            text = "No verified AOSP ARM64 Guest Images registered. Register a local image under Images before creating a VM.",
                            color = LocalVmColors.TextSecondary
                        )
                    } else {
                        images.forEach { img ->
                            OutlinedButton(
                                onClick = { selectedImage = img },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("${img.name} (${img.androidVersion} · ${img.architecture})")
                            }
                        }
                    }
                }
                2 -> {
                    OutlinedTextField(
                        value = vmName,
                        onValueChange = { vmName = it },
                        label = { Text("Virtual Phone Name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                3 -> {
                    Text("Assigned vCPUs: $cpuCores", color = LocalVmColors.TextPrimary)
                    Slider(
                        value = cpuCores.toFloat(),
                        onValueChange = { cpuCores = it.toInt().coerceAtLeast(1) },
                        valueRange = 1f..4f,
                        steps = 2
                    )
                }
                4 -> {
                    Text("Assigned RAM: $ramMb MB", color = LocalVmColors.TextPrimary)
                    Slider(
                        value = ramMb.toFloat(),
                        onValueChange = { ramMb = (it.toInt() / 256) * 256 },
                        valueRange = 1024f..4096f
                    )
                }
                5 -> {
                    Text("Overlay Storage Quota: $storageGb GB", color = LocalVmColors.TextPrimary)
                    Slider(
                        value = storageGb.toFloat(),
                        onValueChange = { storageGb = it.toInt() },
                        valueRange = 4f..32f
                    )
                }
                6 -> {
                    listOf(720 to 1280, 1080 to 1920, 1080 to 2400).forEach { (w, h) ->
                        OutlinedButton(
                            onClick = { displayRes = w to h },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("${w}x${h}${if (displayRes == w to h) " (Selected)" else ""}")
                        }
                    }
                }
                7, 8 -> {
                    MetricRow("Name", vmName)
                    MetricRow("Image", selectedImage?.name ?: "None")
                    MetricRow("CPU / RAM", "$cpuCores vCPU · $ramMb MB")
                    MetricRow("Storage / Display", "$storageGb GB · ${displayRes.first}x${displayRes.second}")
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            OutlinedButton(onClick = { if (step > 1) step-- else onCancel() }) {
                Text(if (step > 1) "Previous" else "Cancel")
            }
            if (step < 8) {
                Button(
                    onClick = { step++ },
                    enabled = !(step == 1 && selectedImage == null)
                ) {
                    Text("Next")
                }
            } else {
                Button(
                    onClick = {
                        selectedImage?.let { img ->
                            viewModel.createVm(
                                name = vmName,
                                image = img,
                                cpuCores = cpuCores,
                                ramMb = ramMb,
                                storageGb = storageGb,
                                displayWidth = displayRes.first,
                                displayHeight = displayRes.second,
                                onCreated = onDone
                            )
                        }
                    },
                    enabled = selectedImage != null && vmName.isNotBlank()
                ) {
                    Text("Create Instance")
                }
            }
        }
    }
}

private fun stepTitle(step: Int): String = when (step) {
    1 -> "1. Select Android Guest Image"
    2 -> "2. Enter Virtual Phone Name"
    3 -> "3. Configure CPU Cores"
    4 -> "4. Configure RAM Allocation"
    5 -> "5. Configure CoW Storage"
    6 -> "6. Configure Virtual Display"
    7 -> "7. Review Configuration"
    else -> "8. Create Instance"
}
