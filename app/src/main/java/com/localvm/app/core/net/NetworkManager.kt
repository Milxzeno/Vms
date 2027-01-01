package com.localvm.app.core.net

import com.localvm.app.core.model.NetworkIsolationMode
import java.util.zip.CRC32

data class VmNetworkPolicy(
    val vmId: String,
    val mode: NetworkIsolationMode,
    val guestMacAddress: String,
    val guestSubnetCidr: String,
    val hostExposePortsAllowed: Boolean = false
)

/**
 * Isolated Networking Manager (Section 8).
 * Ensures Guest interfaces use NAT / restricted user-mode networking or airgapped isolation,
 * never exposing Guest ports publicly or forwarding Host credentials.
 */
class NetworkManager {

    fun buildPolicyForVm(vmId: String, mode: NetworkIsolationMode): VmNetworkPolicy {
        val mac = deterministicLocalMac(vmId)
        val subnet = when (mode) {
            NetworkIsolationMode.ISOLATED_NAT -> "10.0.2.0/24 (NAT)"
            NetworkIsolationMode.HOST_ONLY_RESTRICTED -> "10.0.2.0/24 (Restricted, no WAN)"
            NetworkIsolationMode.AIRGAPPED -> "Disabled (Airgapped)"
        }
        return VmNetworkPolicy(
            vmId = vmId,
            mode = mode,
            guestMacAddress = mac,
            guestSubnetCidr = subnet,
            hostExposePortsAllowed = false
        )
    }

    fun buildQemuNetworkArgs(policy: VmNetworkPolicy): List<String> {
        return when (policy.mode) {
            NetworkIsolationMode.ISOLATED_NAT -> listOf(
                "-netdev", "user,id=net0,restrict=off",
                "-device", "virtio-net-pci,netdev=net0,mac=${policy.guestMacAddress}"
            )
            NetworkIsolationMode.HOST_ONLY_RESTRICTED -> listOf(
                "-netdev", "user,id=net0,restrict=on",
                "-device", "virtio-net-pci,netdev=net0,mac=${policy.guestMacAddress}"
            )
            NetworkIsolationMode.AIRGAPPED -> listOf("-nic", "none")
        }
    }

    private fun deterministicLocalMac(vmId: String): String {
        val crc = CRC32().apply { update(vmId.toByteArray()) }.value
        val b3 = ((crc shr 16) and 0xFF).toInt()
        val b4 = ((crc shr 8) and 0xFF).toInt()
        val b5 = (crc and 0xFF).toInt()
        // Locally administered unicast MAC prefix 52:54:00 (QEMU/KVM standard)
        return String.format("52:54:00:%02x:%02x:%02x", b3, b4, b5)
    }
}
