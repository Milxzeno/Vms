package com.localvm.app

import android.app.Application
import com.localvm.app.core.compat.HardwareCompatibilityChecker
import com.localvm.app.core.display.GuestDisplayClient
import com.localvm.app.core.net.NetworkManager
import com.localvm.app.core.root.RootPrivilegeService
import com.localvm.app.core.storage.SnapshotManager
import com.localvm.app.core.storage.StorageManager
import com.localvm.app.core.virt.CrosvmBackend
import com.localvm.app.core.virt.KvmBackend
import com.localvm.app.core.virt.NativeVirtBridge
import com.localvm.app.core.virt.QemuBackend
import com.localvm.app.core.virt.VmmBinaryManager
import com.localvm.app.core.vm.GuestManager
import com.localvm.app.core.vm.PocCoordinator
import com.localvm.app.core.vm.PocGuestManager
import com.localvm.app.core.vm.PreferencesStore
import com.localvm.app.core.vm.ResourceScheduler
import com.localvm.app.core.vm.VmManager
import com.localvm.app.data.db.LocalVmDatabase

class LocalVmApp : Application() {

    lateinit var database: LocalVmDatabase
        private set

    lateinit var rootService: RootPrivilegeService
        private set

    lateinit var compatibilityChecker: HardwareCompatibilityChecker
        private set

    lateinit var storageManager: StorageManager
        private set

    lateinit var snapshotManager: SnapshotManager
        private set

    lateinit var guestManager: GuestManager
        private set

    lateinit var guestDisplayClient: GuestDisplayClient
        private set

    lateinit var preferencesStore: PreferencesStore
        private set

    lateinit var resourceScheduler: ResourceScheduler
        private set

    lateinit var vmmBinaryManager: VmmBinaryManager
        private set

    lateinit var pocGuestManager: PocGuestManager
        private set

    lateinit var pocCoordinator: PocCoordinator
        private set

    lateinit var vmManager: VmManager
        private set

    override fun onCreate() {
        super.onCreate()
        database = LocalVmDatabase.getInstance(this)
        rootService = RootPrivilegeService(database.vmEventDao())
        storageManager = StorageManager(this, database.guestImageDao(), database.snapshotDao())
        preferencesStore = PreferencesStore(this)
        guestDisplayClient = GuestDisplayClient()

        val nativeBridge = NativeVirtBridge()
        val networkManager = NetworkManager()
        val kvmBackend = KvmBackend(nativeBridge)
        val crosvmBackend = CrosvmBackend(nativeBridge, rootService, storageManager.vmInstancesDir)
        val qemuBackend = QemuBackend(nativeBridge, rootService, storageManager.vmInstancesDir, networkManager)

        vmmBinaryManager = VmmBinaryManager(this, nativeBridge, rootService)
        pocGuestManager = PocGuestManager(this, nativeBridge)
        guestManager = GuestManager(this, storageManager, nativeBridge, database.guestImageDao())
        snapshotManager = SnapshotManager(
            storageManager = storageManager,
            vmDao = database.virtualMachineDao(),
            snapshotDao = database.snapshotDao(),
            eventDao = database.vmEventDao()
        )

        compatibilityChecker = HardwareCompatibilityChecker(
            context = this,
            rootService = rootService,
            nativeBridge = nativeBridge,
            kvmBackend = kvmBackend
        )

        resourceScheduler = ResourceScheduler(this, storageManager)

        pocCoordinator = PocCoordinator(
            compatibilityChecker = compatibilityChecker,
            pocGuestManager = pocGuestManager,
            storageManager = storageManager,
            rootService = rootService,
            nativeBridge = nativeBridge,
            crosvmBackend = crosvmBackend,
            qemuBackend = qemuBackend,
            eventDao = database.vmEventDao()
        )

        vmManager = VmManager(
            vmDao = database.virtualMachineDao(),
            imageDao = database.guestImageDao(),
            resourceDao = database.vmResourceDao(),
            eventDao = database.vmEventDao(),
            storageManager = storageManager,
            resourceScheduler = resourceScheduler,
            compatibilityChecker = compatibilityChecker,
            nativeBridge = nativeBridge,
            crosvmBackend = crosvmBackend,
            qemuBackend = qemuBackend
        )
    }
}
