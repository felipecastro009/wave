package com.wave.music

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * "Lossless only on Wi-Fi" used to read the active network's transports only. A VPN's active
 * network reports TRANSPORT_VPN and never TRANSPORT_WIFI, so a user on Wi-Fi behind a VPN was told
 * lossless was network-restricted. The transports are decoupled from the platform here so the
 * policy — including the VPN case — is testable on the JVM.
 */
class WifiConnectionPolicyTest {

    @Test
    fun wifiAndEthernetAllowLossless() {
        assertTrue(isWifiOrEthernet(setOf(ConnectionTransport.Wifi), emptyList()))
        assertTrue(isWifiOrEthernet(setOf(ConnectionTransport.Ethernet), emptyList()))
    }

    @Test
    fun cellularAndUnknownDoNot() {
        assertFalse(isWifiOrEthernet(setOf(ConnectionTransport.Cellular), emptyList()))
        assertFalse(isWifiOrEthernet(emptySet(), emptyList()))
    }

    @Test
    fun aVpnOverWifiIsStillWifi() {
        // The defect: TRANSPORT_VPN alone, with the Wi-Fi carrying it still connected.
        assertTrue(
            isWifiOrEthernet(
                setOf(ConnectionTransport.Vpn),
                listOf(setOf(ConnectionTransport.Vpn), setOf(ConnectionTransport.Wifi))
            )
        )
    }

    @Test
    fun aVpnOverEthernetIsStillEthernet() {
        assertTrue(
            isWifiOrEthernet(
                setOf(ConnectionTransport.Vpn),
                listOf(setOf(ConnectionTransport.Vpn), setOf(ConnectionTransport.Ethernet))
            )
        )
    }

    @Test
    fun aVpnOverMobileDataStaysRestricted() {
        // The tunnel carries the only connection: nothing local is available, so the restriction
        // the user configured still applies.
        assertFalse(
            isWifiOrEthernet(
                setOf(ConnectionTransport.Vpn),
                listOf(setOf(ConnectionTransport.Vpn), setOf(ConnectionTransport.Cellular))
            )
        )
    }

    @Test
    fun aVpnWithNoConnectedNetworkFailsClosed() {
        assertFalse(isWifiOrEthernet(setOf(ConnectionTransport.Vpn), emptyList()))
        assertFalse(isWifiOrEthernet(setOf(ConnectionTransport.Vpn), listOf(setOf(ConnectionTransport.Vpn))))
    }
}
