package com.localvm.app.ui.viewmodel

import android.app.Application
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.localvm.app.core.compat.HardwareCompatibilityChecker
import com.localvm.app.core.display.GuestDisplayClient
import com.localvm.app.core.display.GuestDisplayState
import com.localvm.app.core.model.CompatibilityReport
import com.localvm.app.core.model.HostTelemetrySnapshot
import com.localvm.app.core.model.SnapshotKind
import com.localvm.app.core.root.RootPrivilegeService
import com.localvm.app.core.root.RootStatus
import com.localvm.app.core.storage.SnapshotManager
import com.localvm.app.core.storage.StorageManager
import com.localvm.app.core.virt.ProvisionedVmmBinary
import com.localvm.app.core.virt.SupportedVmmBinary
import com.localvm.app.core.virt.VmmBinaryManager
import com.localvm.app.core.vm.AospGuestBundleSpec
import com.localvm.app.core.vm.DefaultVmPreferences
import com.localvm.app.core.vm.GuestManager
import com.localvm.app.core.vm.PocCoordinator
import com.localvm.app.core.vm.PocGuestArtifacts
import com.localvm.app.core.vm.PocGuestManager
import com.localvm.app.core.vm.PocSessionState
import com.localvm.app.core.vm.PreferencesStore
import com.localvm.app.core.vm.ResourceScheduler
import com.localvm.app.core.vm.VmManager
import com.localvm.app.data.db.GuestImageDao
import com.localvm.app.data.db.GuestImageEntity
import com.localvm.app.data.db.SnapshotDao
import com.localvm.app.data.db.SnapshotEntity
import com.localvm.app.data.db.VMEventDao
import com.localvm.app.data.db.VMEventEntity
import com.localvm.app.data.db.VMResourceEntity
import com.localvm.app.data.db.VirtualMachineDao
import com.localvm.app.data.db.VmWithConfig
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

class LocalVmViewModel(
    private val app: Application,
    private val compatibilityChecker: HardwareCompatibilityChecker,
    private val rootService: RootPrivilegeService,
    private val storageManager: StorageManager,
    private val snapshotManager: SnapshotManager,
    private val guestManager: GuestManager,
    private val guestDisplayClient: GuestDisplayClient,
    private val preferencesStore: PreferencesStore,
    private val resourceScheduler: ResourceScheduler,
    private val vmmBinaryManager: VmmBinaryManager,
    private val pocGuestManager: PocGuestManager,
    private val pocCoordinator: PocCoordinator,
    private val vmManager: VmManager,
    vmDao: VirtualMachineDao,
    imageDao: GuestImageDao,
    snapshotDao: SnapshotDao,
    eventDao: VMEventDao
) : ViewModel() {

    val rootStatus: StateFlow<RootStatus> = rootService.status

    val vms: StateFlow<List<VmWithConfig>> = vmDao.observeActiveVms()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val images: StateFlow<List<GuestImageEntity>> = imageDao.observeImages()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val snapshots: StateFlow<List<SnapshotEntity>> = snapshotDao.observeAllSnapshots()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val events: StateFlow<List<VMEventEntity>> = eventDao.observeRecentEvents()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val pocSession: StateFlow<PocSessionState> = pocCoordinator.session
    val guestDisplayState: StateFlow<GuestDisplayState> = guestDisplayClient.state

    private val _compatibilityReport = MutableStateFlow<CompatibilityReport?>(null)
    val compatibilityReport: StateFlow<CompatibilityReport?> = _compatibilityReport.asStateFlow()

    private val _isProbing = MutableStateFlow(false)
    val isProbing: StateFlow<Boolean> = _isProbing.asStateFlow()

    private val _vmmBinaries = MutableStateFlow<List<ProvisionedVmmBinary>>(emptyList())
    val vmmBinaries: StateFlow<List<ProvisionedVmmBinary>> = _vmmBinaries.asStateFlow()

    private val _pocArtifacts = MutableStateFlow<PocGuestArtifacts?>(null)
    val pocArtifacts: StateFlow<PocGuestArtifacts?> = _pocArtifacts.asStateFlow()

    private val _vmResourceSamples = MutableStateFlow<Map<String, VMResourceEntity>>(emptyMap())
    val vmResourceSamples: StateFlow<Map<String, VMResourceEntity>> = _vmResourceSamples.asStateFlow()

    private val _preferences = MutableStateFlow(preferencesStore.load())
    val preferences: StateFlow<DefaultVmPreferences> = _preferences.asStateFlow()

    private val _telemetry = MutableStateFlow(
        HostTelemetrySnapshot(
            timestampEpochMs = 0L,
            cpuUtilizationPercent = null,
            totalRamMb = 0L,
            availableRamMb = 0L,
            freeStorageGb = 0.0,
            totalStorageGb = 0.0,
            thermalCelsius = null,
            thermalStatusLabel = "Sampling...",
            activeVmProcessCount = 0
        )
    )
    val telemetry: StateFlow<HostTelemetrySnapshot> = _telemetry.asStateFlow()

    private val _actionBanner = MutableStateFlow<String?>(null)
    val actionBanner: StateFlow<String?> = _actionBanner.asStateFlow()

    init {
        refreshCompatibility()
        refreshPocAssets()
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            while (isActive) {
                runCatching {
                    val perVm = vmManager.sampleRunningVmsTelemetry()
                    _vmResourceSamples.value = perVm
                    val runningCount = perVm.size + if (pocSession.value.pid != null) 1 else 0
                    _telemetry.value = resourceScheduler.sampleHostTelemetry(runningCount)
                }
                delay(2_500L)
            }
        }
    }

    fun refreshCompatibility() {
        if (_isProbing.value) return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            _isProbing.value = true
            runCatching {
                _compatibilityReport.value = compatibilityChecker.runFullAssessment()
            }.onFailure { err ->
                _actionBanner.value = "Compatibility probe error: ${err.message}"
            }
            _isProbing.value = false
        }
    }

    fun refreshPocAssets() {
        viewModelScope.launch {
            _vmmBinaries.value = vmmBinaryManager.inspectAllBinaries()
            _pocArtifacts.value = pocGuestManager.inspectArtifacts()
        }
    }

    fun importVmmBinary(type: SupportedVmmBinary, uri: Uri) {
        viewModelScope.launch {
            vmmBinaryManager.importBinaryFromUri(type, uri)
                .onSuccess {
                    _actionBanner.value = "Provisioned ${type.fileName} (${it.sha256Prefix ?: "verified"})"
                    refreshPocAssets()
                    refreshCompatibility()
                }
                .onFailure {
                    _actionBanner.value = it.message ?: "Failed to import ${type.fileName}"
                }
        }
    }

    fun importPocKernel(uri: Uri) {
        viewModelScope.launch {
            pocGuestManager.importKernelFromUri(uri)
                .onSuccess {
                    _pocArtifacts.value = it
                    _actionBanner.value = "Verified ARM64 kernel Image"
                }
                .onFailure {
                    _actionBanner.value = it.message ?: "Invalid ARM64 kernel Image"
                }
        }
    }

    fun importPocInitramfs(uri: Uri) {
        viewModelScope.launch {
            pocGuestManager.importInitramfsFromUri(uri)
                .onSuccess {
                    _pocArtifacts.value = it
                    _actionBanner.value = "Imported PoC initramfs.cpio.gz"
                }
                .onFailure {
                    _actionBanner.value = it.message ?: "Failed to import initramfs"
                }
        }
    }

    fun registerAospGuestBundle(
        name: String,
        androidVersion: String,
        apiLevel: Int,
        kernelUri: Uri,
        systemUri: Uri
    ) {
        viewModelScope.launch {
            guestManager.registerAospBundle(
                AospGuestBundleSpec(
                    name = name,
                    androidVersion = androidVersion,
                    apiLevel = apiLevel,
                    kernelUri = kernelUri,
                    systemImageUri = systemUri
                )
            ).onSuccess {
                _actionBanner.value = "Registered guest image ${it.name}"
            }.onFailure {
                _actionBanner.value = it.message ?: "Failed to register AOSP image"
            }
        }
    }

    fun deleteGuestImage(imageId: String) {
        viewModelScope.launch {
            guestManager.deleteGuestImage(imageId).onSuccess {
                _actionBanner.value = "Deleted guest image"
            }
        }
    }

    fun startPocVm(preferQemu: Boolean = false) {
        viewModelScope.launch {
            pocCoordinator.startPocVm(preferQemu).onFailure {
                _actionBanner.value = it.message ?: "Phase 2 PoC VM failed to start"
            }
        }
    }

    fun stopPocVm() {
        viewModelScope.launch {
            pocCoordinator.stopPocVm()
        }
    }

    fun createVm(
        name: String,
        image: GuestImageEntity,
        cpuCores: Int,
        ramMb: Int,
        storageGb: Int,
        displayWidth: Int,
        displayHeight: Int,
        onCreated: () -> Unit
    ) {
        viewModelScope.launch {
            val result = vmManager.createVmConfiguration(
                name = name,
                guestImageId = image.id,
                androidVersion = image.androidVersion,
                kernelPath = image.kernelPath,
                systemImagePath = image.systemImagePath,
                cpuCores = cpuCores,
                ramMb = ramMb,
                storageGb = storageGb,
                displayWidth = displayWidth,
                displayHeight = displayHeight,
                networkMode = _preferences.value.defaultNetworkMode
            )
            result.onSuccess {
                _actionBanner.value = "Created VM instance $name"
                onCreated()
            }.onFailure { err ->
                _actionBanner.value = err.message ?: "Failed to create VM"
            }
        }
    }

    fun startVm(vmId: String) {
        viewModelScope.launch {
            vmManager.startVm(vmId).onFailure {
                _actionBanner.value = it.message ?: "VM failed to start"
            }
        }
    }

    fun pauseVm(vmId: String) {
        viewModelScope.launch {
            vmManager.pauseVm(vmId).onFailure {
                _actionBanner.value = it.message ?: "Failed to pause VM"
            }
        }
    }

    fun resumeVm(vmId: String) {
        viewModelScope.launch {
            vmManager.resumeVm(vmId).onFailure {
                _actionBanner.value = it.message ?: "Failed to resume VM"
            }
        }
    }

    fun stopVm(vmId: String) {
        viewModelScope.launch {
            vmManager.stopVm(vmId)
        }
    }

    fun cloneVm(vmId: String, newName: String) {
        viewModelScope.launch {
            vmManager.cloneVmConfiguration(vmId, newName)
                .onSuccess { _actionBanner.value = "Cloned VM as $newName" }
                .onFailure { _actionBanner.value = it.message ?: "Clone failed" }
        }
    }

    fun recoverVm(vmId: String) {
        viewModelScope.launch {
            vmManager.recoverVm(vmId)
                .onSuccess { _actionBanner.value = "VM recovered to STOPPED state" }
                .onFailure { _actionBanner.value = it.message ?: "Recovery failed" }
        }
    }

    fun deleteVm(vmId: String) {
        viewModelScope.launch {
            vmManager.deleteVm(vmId)
        }
    }

    fun attachGuestDisplay(vmId: String) {
        val handle = vmManager.getActiveHandle(vmId)
        val port = handle?.vncLoopbackPort
        if (port == null) {
            _actionBanner.value = "No RFB framebuffer port active for $vmId (ensure QEMU VM is RUNNING)."
            return
        }
        val renderer = if (handle.backendType.name.contains("KVM")) {
            "virtio-gpu (KVM loopback RFB)"
        } else {
            "virtio-gpu (TCG software RFB)"
        }
        guestDisplayClient.connect(vmId, port, renderer)
    }

    fun detachGuestDisplay() {
        guestDisplayClient.disconnect()
    }

    fun sendGuestPointer(x: Int, y: Int, pressed: Boolean) {
        guestDisplayClient.sendPointerEvent(x, y, pressed)
    }

    fun sendGuestKey(keyCode: Int, pressed: Boolean) {
        guestDisplayClient.sendAndroidKey(keyCode, pressed)
    }

    fun createSnapshot(vmId: String, name: String) {
        viewModelScope.launch {
            snapshotManager.createSnapshot(vmId, name, SnapshotKind.DISK_ONLY)
                .onSuccess { _actionBanner.value = "Snapshot ${it.name} created" }
                .onFailure { _actionBanner.value = it.message ?: "Snapshot failed" }
        }
    }

    fun restoreSnapshot(snapshot: SnapshotEntity) {
        viewModelScope.launch {
            snapshotManager.restoreSnapshot(snapshot)
                .onSuccess { _actionBanner.value = "Restored snapshot ${snapshot.name}" }
                .onFailure { _actionBanner.value = it.message ?: "Restore failed" }
        }
    }

    fun verifySnapshot(snapshot: SnapshotEntity) {
        viewModelScope.launch {
            val ok = snapshotManager.verifySnapshotIntegrity(snapshot)
            _actionBanner.value = if (ok) "Snapshot SHA-256 verified" else "Snapshot checksum mismatch"
        }
    }

    fun deleteSnapshot(snapshot: SnapshotEntity) {
        viewModelScope.launch {
            snapshotManager.deleteSnapshot(snapshot)
        }
    }

    fun updatePreferences(updated: DefaultVmPreferences) {
        preferencesStore.save(updated)
        _preferences.value = updated
        _actionBanner.value = "Saved default VM preferences"
    }

    fun exportBackupToAppFiles(): String {
        val outFile = File(app.filesDir, "localvm_backup_manifest.json")
        val summary = mapOf(
            "exportedAt" to System.currentTimeMillis().toString(),
            "vmCount" to vms.value.size.toString(),
            "imageCount" to images.value.size.toString(),
            "snapshotCount" to snapshots.value.size.toString()
        )
        outFile.writeText(Json.encodeToString(summary))
        _actionBanner.value = "Exported metadata summary to ${outFile.absolutePath}"
        return outFile.absolutePath
    }

    fun dismissBanner() {
        _actionBanner.value = null
    }

    fun getStorageDirectoryPath(): String = storageManager.vmInstancesDir.absolutePath
}

class LocalVmViewModelFactory(
    private val app: Application,
    private val compatibilityChecker: HardwareCompatibilityChecker,
    private val rootService: RootPrivilegeService,
    private val storageManager: StorageManager,
    private val snapshotManager: SnapshotManager,
    private val guestManager: GuestManager,
    private val guestDisplayClient: GuestDisplayClient,
    private val preferencesStore: PreferencesStore,
    private val resourceScheduler: ResourceScheduler,
    private val vmmBinaryManager: VmmBinaryManager,
    private val pocGuestManager: PocGuestManager,
    private val pocCoordinator: PocCoordinator,
    private val vmManager: VmManager,
    private val vmDao: VirtualMachineDao,
    private val imageDao: GuestImageDao,
    private val snapshotDao: SnapshotDao,
    private val eventDao: VMEventDao
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        return LocalVmViewModel(
            app,
            compatibilityChecker,
            rootService,
            storageManager,
            snapshotManager,
            guestManager,
            guestDisplayClient,
            preferencesStore,
            resourceScheduler,
            vmmBinaryManager,
            pocGuestManager,
            pocCoordinator,
            vmManager,
            vmDao,
            imageDao,
            snapshotDao,
            eventDao
        ) as T
    }
}
