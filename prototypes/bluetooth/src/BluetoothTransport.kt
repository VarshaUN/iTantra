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

    fun interface ChunkAckListener {
        fun onChunkAckReceived(ack: TestProtocol.ChunkAck)
    }

    val mode: TransportMode

    fun setListener(listener: Listener?)

    fun setAckListener(listener: AckListener?)

    fun setChunkAckListener(listener: ChunkAckListener?)

    fun isSupported(): Boolean

    fun isEnabled(): Boolean

    fun getLocalDeviceName(): String

    fun getConnectedPeerName(): String?

    fun getConnectionState(): TransportConnectionState

    fun getNegotiatedMtu(): Int?

    fun getLastRssiDbm(): Int?

    fun startServer()

    fun connectToDevice(device: BluetoothDevice)

    fun sendMessage(message: String)

    fun sendProtocolLineSync(wireLine: String): Boolean

    fun disconnect(statusMessage: String = "Disconnected")

    fun shutdown()
}

/**
 * Shared receiver-side dispatcher for Test Lab protocol frames (chunked C|/K| and legacy T|/A|)
 * across RFCOMM and BLE, ensuring identical reassembly, CRC32 verification, and ACK replies.
 */
class ProtocolReceiverHandler(
    nanoTimeProvider: () -> Long,
    private val dispatchWriteLine: (String) -> Unit,
    private val legacyAckListenerProvider: () -> BluetoothTransport.AckListener?,
    private val chunkAckListenerProvider: () -> BluetoothTransport.ChunkAckListener?
) {
    private val chunkEngine = ChunkReassemblerEngine(nanoTimeProvider = nanoTimeProvider)

    fun handleProtocolLine(line: String) {
        val chunkFrame = TestProtocol.parseChunkFrame(line)
        if (chunkFrame != null) {
            val result = chunkEngine.onChunkReceived(chunkFrame)
            if (result is ChunkReassemblerEngine.ProcessResult.Completed) {
                dispatchWriteLine(TestProtocol.encodeChunkAck(result.ack))
            }
            return
        }

        val chunkAck = TestProtocol.parseChunkAck(line)
        if (chunkAck != null) {
            chunkAckListenerProvider()?.onChunkAckReceived(chunkAck)
            return
        }

        val testMsg = TestProtocol.parseTestMessage(line)
        if (testMsg != null) {
            val ackLine = TestProtocol.encodeAck(
                sessionId = testMsg.sessionId,
                sequenceNumber = testMsg.sequenceNumber,
                messageId = testMsg.messageId
            )
            dispatchWriteLine(ackLine)
            return
        }

        val ack = TestProtocol.parseAck(line)
        if (ack != null) {
            legacyAckListenerProvider()?.onAckReceived(ack)
        }
    }

    fun clear() {
        chunkEngine.clear()
    }
}
