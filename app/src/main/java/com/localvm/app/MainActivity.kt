package com.localvm.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.viewmodel.compose.viewModel
import com.localvm.app.ui.navigation.LocalVmNavHost
import com.localvm.app.ui.theme.LocalVmTheme
import com.localvm.app.ui.viewmodel.LocalVmViewModel
import com.localvm.app.ui.viewmodel.LocalVmViewModelFactory

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as LocalVmApp

        setContent {
            val vm: LocalVmViewModel = viewModel(
                factory = LocalVmViewModelFactory(
                    app = app,
                    compatibilityChecker = app.compatibilityChecker,
                    rootService = app.rootService,
                    storageManager = app.storageManager,
                    snapshotManager = app.snapshotManager,
                    guestManager = app.guestManager,
                    guestDisplayClient = app.guestDisplayClient,
                    preferencesStore = app.preferencesStore,
                    resourceScheduler = app.resourceScheduler,
                    vmmBinaryManager = app.vmmBinaryManager,
                    pocGuestManager = app.pocGuestManager,
                    pocCoordinator = app.pocCoordinator,
                    vmManager = app.vmManager,
                    vmDao = app.database.virtualMachineDao(),
                    imageDao = app.database.guestImageDao(),
                    snapshotDao = app.database.snapshotDao(),
                    eventDao = app.database.vmEventDao()
                )
            )
            LocalVmTheme {
                LocalVmNavHost(viewModel = vm)
            }
        }
    }
}
