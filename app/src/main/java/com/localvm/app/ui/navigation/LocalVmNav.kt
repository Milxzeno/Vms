package com.localvm.app.ui.navigation

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.localvm.app.ui.screens.CompatibilityReportScreen
import com.localvm.app.ui.screens.CreateVmWizardScreen
import com.localvm.app.ui.screens.DashboardScreen
import com.localvm.app.ui.screens.GuestDisplayScreen
import com.localvm.app.ui.screens.ImagesScreen
import com.localvm.app.ui.screens.PocTestScreen
import com.localvm.app.ui.screens.ResourceMonitorScreen
import com.localvm.app.ui.screens.SettingsScreen
import com.localvm.app.ui.screens.SnapshotsScreen
import com.localvm.app.ui.screens.VirtualPhonesScreen
import com.localvm.app.ui.theme.LocalVmColors
import com.localvm.app.ui.viewmodel.LocalVmViewModel

enum class LocalVmDestination(val route: String, val label: String, val icon: ImageVector) {
    Dashboard("dashboard", "Dashboard", Icons.Outlined.Dashboard),
    VirtualPhones("virtual_phones", "VMs", Icons.Outlined.PhoneAndroid),
    Images("images", "Images", Icons.Outlined.Dns),
    Snapshots("snapshots", "Snapshots", Icons.Outlined.CameraAlt),
    Monitor("monitor", "Monitor", Icons.Outlined.Memory),
    Settings("settings", "Settings", Icons.Outlined.Settings)
}

const val ROUTE_COMPATIBILITY = "compatibility_report"
const val ROUTE_CREATE_VM = "create_vm_wizard"
const val ROUTE_POC_TEST = "poc_console"
const val ROUTE_GUEST_DISPLAY = "guest_display/{vmId}"

@Composable
fun LocalVmNavHost(viewModel: LocalVmViewModel) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val banner by viewModel.actionBanner.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(banner) {
        banner?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.dismissBanner()
        }
    }

    val hideBottomBar = currentRoute == ROUTE_CREATE_VM ||
        currentRoute == ROUTE_POC_TEST ||
        currentRoute?.startsWith("guest_display/") == true

    Scaffold(
        containerColor = LocalVmColors.Canvas,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        bottomBar = {
            if (!hideBottomBar) {
                NavigationBar(containerColor = LocalVmColors.Surface) {
                    LocalVmDestination.entries.forEach { dest ->
                        NavigationBarItem(
                            selected = currentRoute == dest.route,
                            onClick = {
                                navController.navigate(dest.route) {
                                    popUpTo(LocalVmDestination.Dashboard.route) { saveState = true }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            },
                            icon = { Icon(dest.icon, contentDescription = dest.label) },
                            label = {
                                Text(
                                    text = dest.label,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = LocalVmDestination.Dashboard.route,
            modifier = Modifier.padding(innerPadding)
        ) {
            composable(LocalVmDestination.Dashboard.route) {
                DashboardScreen(
                    viewModel = viewModel,
                    onOpenCompatibility = { navController.navigate(ROUTE_COMPATIBILITY) },
                    onOpenPocRunner = { navController.navigate(ROUTE_POC_TEST) },
                    onOpenCreateVm = { navController.navigate(ROUTE_CREATE_VM) }
                )
            }
            composable(ROUTE_COMPATIBILITY) {
                CompatibilityReportScreen(
                    viewModel = viewModel,
                    onBack = { navController.popBackStack() }
                )
            }
            composable(ROUTE_POC_TEST) {
                PocTestScreen(
                    viewModel = viewModel,
                    onBack = { navController.popBackStack() }
                )
            }
            composable(
                route = ROUTE_GUEST_DISPLAY,
                arguments = listOf(navArgument("vmId") { type = NavType.StringType })
            ) { entry ->
                val vmId = entry.arguments?.getString("vmId").orEmpty()
                GuestDisplayScreen(
                    vmId = vmId,
                    viewModel = viewModel,
                    onBack = { navController.popBackStack() }
                )
            }
            composable(LocalVmDestination.VirtualPhones.route) {
                VirtualPhonesScreen(
                    viewModel = viewModel,
                    onCreateVm = { navController.navigate(ROUTE_CREATE_VM) },
                    onOpenCompatibility = { navController.navigate(ROUTE_COMPATIBILITY) },
                    onOpenDisplay = { vmId -> navController.navigate("guest_display/$vmId") }
                )
            }
            composable(ROUTE_CREATE_VM) {
                CreateVmWizardScreen(
                    viewModel = viewModel,
                    onCancel = { navController.popBackStack() },
                    onDone = { navController.popBackStack() }
                )
            }
            composable(LocalVmDestination.Images.route) {
                ImagesScreen(viewModel = viewModel)
            }
            composable(LocalVmDestination.Snapshots.route) {
                SnapshotsScreen(viewModel = viewModel)
            }
            composable(LocalVmDestination.Monitor.route) {
                ResourceMonitorScreen(viewModel = viewModel)
            }
            composable(LocalVmDestination.Settings.route) {
                SettingsScreen(
                    viewModel = viewModel,
                    onOpenCompatibility = { navController.navigate(ROUTE_COMPATIBILITY) }
                )
            }
        }
    }
}
