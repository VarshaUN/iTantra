package com.itantra.transceiver

import android.bluetooth.BluetoothDevice

enum class TransportMode(val displayName: String) {
    RFCOMM("Classic RFCOMM"),
    BLE("BLE")
}

enum class TransportConnectionState {
    DISCONNECTED,
    LISTENING,
    CONNECTING,
    CONNECTED
}

/**
 * Shared transport contract implemented by both Classic RFCOMM (BluetoothManager)
 * and BLE GATT (BleManager) so chat messaging and Bluetooth Test Lab work identically.
 */
interface BluetoothTransport {

    interface Listener {
        fun onStateChanged(state: TransportConnectionState, statusMessage: String)
        fun onMessageReceived(message: String)
        fun onMessageSent(message: String)
        fun onError(message: String)
    }

    fun interface AckListener {
        fun onAckReceived(ack: TestProtocol.ParsedAck)
    }

    val mode: TransportMode

    fun setListener(listener: Listener?)

    fun setAckListener(listener: AckListener?)

    fun isSupported(): Boolean

    fun isEnabled(): Boolean

    fun getLocalDeviceName(): String

    fun getConnectedPeerName(): String?

    fun getConnectionState(): TransportConnectionState

    fun startServer()

    fun connectToDevice(device: BluetoothDevice)

    fun sendMessage(message: String)

    fun sendProtocolLineSync(wireLine: String): Boolean

    fun disconnect(statusMessage: String = "Disconnected")

    fun shutdown()
}
