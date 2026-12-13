package com.itantra.transceiver

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Manages Bluetooth Classic RFCOMM server (receiver) and client (sender) sessions
 * using the fixed service UUID. All blocking I/O and adapter queries execute off the main thread.
 */
class BluetoothManager(context: Context) : BluetoothTransport {

    override val mode: TransportMode = TransportMode.RFCOMM

    companion object {
        private const val SERVICE_NAME = "iTantra"
        val SERVICE_UUID: UUID = UUID.fromString("8ce255c0-200a-11e0-ac64-0800200c9a66")
    }

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor: ExecutorService = Executors.newCachedThreadPool()
    // Single-threaded writer preserves outgoing chat message order.
    private val writeExecutor: ExecutorService = Executors.newSingleThreadExecutor()

    private val adapter: BluetoothAdapter? by lazy {
        val systemManager =
            appContext.getSystemService(android.bluetooth.BluetoothManager::class.java)
        systemManager?.adapter
    }

    private val sessionLock = Any()
    private val streamWriteLock = Any()
    private var sessionGeneration: Long = 0L
    private var activeSocket: BluetoothSocket? = null
    private var serverSocket: BluetoothServerSocket? = null
    private var outputStream: OutputStream? = null
    private var currentState: TransportConnectionState = TransportConnectionState.DISCONNECTED
    private var connectedPeerName: String? = null

    @Volatile
    private var listener: BluetoothTransport.Listener? = null

    @Volatile
    private var ackListener: BluetoothTransport.AckListener? = null

    override fun setListener(listener: BluetoothTransport.Listener?) {
        this.listener = listener
    }

    override fun setAckListener(listener: BluetoothTransport.AckListener?) {
        this.ackListener = listener
    }

    @SuppressLint("MissingPermission")
    override fun getLocalDeviceName(): String {
        if (!hasConnectPermission()) return "This Phone"
        return try {
            adapter?.name?.takeIf { it.isNotBlank() } ?: "This Phone"
        } catch (_: SecurityException) {
            "This Phone"
        }
    }

    override fun getConnectedPeerName(): String? = synchronized(sessionLock) { connectedPeerName }

    override fun getConnectionState(): TransportConnectionState = synchronized(sessionLock) { currentState }

    override fun isSupported(): Boolean = isBluetoothSupported()

    override fun isEnabled(): Boolean = isBluetoothEnabled()

    fun isBluetoothSupported(): Boolean = adapter != null

    fun isBluetoothEnabled(): Boolean = adapter?.isEnabled == true

    fun hasConnectPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.BLUETOOTH
            ) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun hasScanPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.BLUETOOTH_SCAN
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.BLUETOOTH_ADMIN
            ) == PackageManager.PERMISSION_GRANTED
        }
    }

    @SuppressLint("MissingPermission")
    fun loadPairedDevices(onResult: (List<BluetoothDevice>) -> Unit) {
        ioExecutor.execute {
            val devices = if (hasConnectPermission() && isBluetoothEnabled()) {
                try {
                    adapter?.bondedDevices
                        ?.sortedBy { it.name ?: it.address }
                        ?: emptyList()
                } catch (_: SecurityException) {
                    emptyList()
                }
            } else {
                emptyList()
            }
            onMain { onResult(devices) }
        }
    }

    @SuppressLint("MissingPermission")
    fun getDeviceLabel(device: BluetoothDevice): String {
        if (!hasConnectPermission()) return "Unknown device"
        return try {
            device.name?.takeIf { it.isNotBlank() } ?: device.address
        } catch (_: SecurityException) {
            "Unknown device"
        }
    }

    @SuppressLint("MissingPermission")
    override fun startServer() {
        val bluetoothAdapter = adapter
        if (bluetoothAdapter == null) {
            notifyError("Bluetooth is not supported on this device")
            return
        }
        if (!hasConnectPermission()) {
            notifyError("Bluetooth permission is required")
            return
        }
        if (!bluetoothAdapter.isEnabled) {
            notifyError("Please turn on Bluetooth first")
            return
        }

        ioExecutor.execute {
            val myGen = resetSessionAndAdvanceGeneration()
            var localServerSocket: BluetoothServerSocket? = null

            try {
                localServerSocket = bluetoothAdapter.listenUsingRfcommWithServiceRecord(
                    SERVICE_NAME,
                    SERVICE_UUID
                )

                val registered = synchronized(sessionLock) {
                    if (myGen != sessionGeneration) {
                        false
                    } else {
                        serverSocket = localServerSocket
                        true
                    }
                }
                if (!registered) {
                    closeQuietly(localServerSocket)
                    return@execute
                }

                updateState(myGen, TransportConnectionState.LISTENING, "Waiting for connection...")

                while (isSessionActive(myGen)) {
                    val accepted = localServerSocket.accept() ?: break
                    if (!isSessionActive(myGen)) {
                        closeQuietly(accepted)
                        break
                    }

                    val peerName = getDeviceLabel(accepted.remoteDevice)
                    synchronized(sessionLock) {
                        if (myGen != sessionGeneration) {
                            closeQuietly(accepted)
                            return@execute
                        }
                        activeSocket = accepted
                        outputStream = accepted.outputStream
                        connectedPeerName = peerName
                    }

                    updateState(myGen, TransportConnectionState.CONNECTED, "Connected to $peerName")

                    readLoop(accepted, myGen)

                    synchronized(sessionLock) {
                        if (activeSocket === accepted) {
                            activeSocket = null
                            outputStream = null
                            connectedPeerName = null
                        }
                    }
                    closeQuietly(accepted)

                    if (isSessionActive(myGen)) {
                        updateState(
                            myGen,
                            TransportConnectionState.LISTENING,
                            "$peerName disconnected. Waiting for connection..."
                        )
                    }
                }
            } catch (e: IOException) {
                if (isSessionActive(myGen)) {
                    notifyError(e.message ?: "Receiver error")
                    transitionToDisconnectedIfActive(myGen, "Receiver stopped")
                }
            } catch (e: SecurityException) {
                if (isSessionActive(myGen)) {
                    notifyError("Missing Bluetooth permission: ${e.message}")
                    transitionToDisconnectedIfActive(myGen, "Disconnected")
                }
            } finally {
                synchronized(sessionLock) {
                    if (serverSocket === localServerSocket) {
                        serverSocket = null
                    }
                }
                closeQuietly(localServerSocket)
            }
        }
    }

    @SuppressLint("MissingPermission")
    override fun connectToDevice(device: BluetoothDevice) {
        val bluetoothAdapter = adapter
        if (bluetoothAdapter == null) {
            notifyError("Bluetooth is not supported on this device")
            return
        }
        if (!hasConnectPermission()) {
            notifyError("Bluetooth permission is required")
            return
        }
        if (!bluetoothAdapter.isEnabled) {
            notifyError("Please turn on Bluetooth first")
            return
        }

        val deviceName = getDeviceLabel(device)

        ioExecutor.execute {
            val myGen = resetSessionAndAdvanceGeneration()
            var clientSocket: BluetoothSocket? = null

            try {
                updateState(myGen, TransportConnectionState.CONNECTING, "Connecting to $deviceName...")

                if (hasScanPermission()) {
                    try {
                        if (bluetoothAdapter.isDiscovering) {
                            bluetoothAdapter.cancelDiscovery()
                        }
                    } catch (_: SecurityException) {
                        // Safe to continue connecting to already-paired device.
                    }
                }

                clientSocket = device.createRfcommSocketToServiceRecord(SERVICE_UUID)

                val registered = synchronized(sessionLock) {
                    if (myGen != sessionGeneration) {
                        false
                    } else {
                        activeSocket = clientSocket
                        true
                    }
                }
                if (!registered) {
                    closeQuietly(clientSocket)
                    return@execute
                }

                clientSocket.connect()

                if (!isSessionActive(myGen)) {
                    closeQuietly(clientSocket)
                    return@execute
                }

                synchronized(sessionLock) {
                    if (myGen != sessionGeneration) {
                        closeQuietly(clientSocket)
                        return@execute
                    }
                    outputStream = clientSocket.outputStream
                    connectedPeerName = deviceName
                }

                updateState(myGen, TransportConnectionState.CONNECTED, "Connected to $deviceName")

                val closedCleanly = readLoop(clientSocket, myGen)
                if (isSessionActive(myGen)) {
                    val status = if (closedCleanly) {
                        "Disconnected from $deviceName"
                    } else {
                        "Connection lost with $deviceName"
                    }
                    transitionToDisconnectedIfActive(myGen, status)
                }
            } catch (e: IOException) {
                if (isSessionActive(myGen)) {
                    val msg = e.message ?: "Connection failed"
                    notifyError("Connection failed: $msg")
                    transitionToDisconnectedIfActive(myGen, "Connection failed")
                }
            } catch (e: SecurityException) {
                if (isSessionActive(myGen)) {
                    notifyError("Missing Bluetooth permission: ${e.message}")
                    transitionToDisconnectedIfActive(myGen, "Disconnected")
                }
            } finally {
                synchronized(sessionLock) {
                    if (activeSocket === clientSocket) {
                        activeSocket = null
                        outputStream = null
                        connectedPeerName = null
                    }
                }
                closeQuietly(clientSocket)
            }
        }
    }

    override fun sendMessage(message: String) {
        val sanitized = message.trim().replace("\r\n", " ").replace("\n", " ")
        if (sanitized.isEmpty()) return

        writeExecutor.execute {
            val stream: OutputStream?
            val gen: Long
            synchronized(sessionLock) {
                stream = outputStream
                gen = sessionGeneration
            }

            if (stream == null) {
                notifyError("Not connected to another phone")
                return@execute
            }

            try {
                writeLineToStream(stream, sanitized)
                onMain { listener?.onMessageSent(sanitized) }
            } catch (e: IOException) {
                if (isSessionActive(gen)) {
                    notifyError("Send failed: ${e.message ?: "connection lost"}")
                    handleWriteFailure(gen)
                }
            }
        }
    }

    /**
     * Synchronously writes a TestProtocol frame on the caller's background thread.
     * Must never be called on the Android main thread.
     */
    override fun sendProtocolLineSync(wireLine: String): Boolean {
        val stream: OutputStream?
        val gen: Long
        synchronized(sessionLock) {
            stream = outputStream
            gen = sessionGeneration
        }
        if (stream == null) return false

        return try {
            writeLineToStream(stream, wireLine)
            true
        } catch (_: IOException) {
            if (isSessionActive(gen)) {
                handleWriteFailure(gen)
            }
            false
        }
    }

    @Throws(IOException::class)
    private fun writeLineToStream(stream: OutputStream, line: String) {
        val payload = (line + "\n").toByteArray(StandardCharsets.UTF_8)
        synchronized(streamWriteLock) {
            stream.write(payload)
            stream.flush()
        }
    }

    override fun disconnect(statusMessage: String) {
        val socketsToClose = detachCurrentSessionAndAdvanceGeneration()
        ioExecutor.execute {
            closeQuietly(socketsToClose.first)
            closeQuietly(socketsToClose.second)
            onMain {
                listener?.onStateChanged(TransportConnectionState.DISCONNECTED, statusMessage)
            }
        }
    }

    override fun shutdown() {
        val socketsToClose = detachCurrentSessionAndAdvanceGeneration()
        ioExecutor.execute {
            closeQuietly(socketsToClose.first)
            closeQuietly(socketsToClose.second)
        }
        ioExecutor.shutdown()
        writeExecutor.shutdown()
    }

    /**
     * Reads UTF-8 newline-delimited messages until EOF or socket error.
     * Returns true if the stream reached EOF cleanly, false if it terminated with IOException.
     */
    private fun readLoop(socket: BluetoothSocket, generation: Long): Boolean {
        return try {
            val reader = BufferedReader(
                InputStreamReader(socket.inputStream, StandardCharsets.UTF_8)
            )
            while (isSessionActive(generation)) {
                val line = reader.readLine() ?: return true
                if (line.isEmpty()) continue

                if (TestProtocol.isProtocolFrame(line)) {
                    handleProtocolFrame(line, generation)
                } else {
                    onMain { listener?.onMessageReceived(line) }
                }
            }
            true
        } catch (_: IOException) {
            false
        }
    }

    private fun handleProtocolFrame(line: String, generation: Long) {
        val testMsg = TestProtocol.parseTestMessage(line)
        if (testMsg != null) {
            val ackLine = TestProtocol.encodeAck(
                sessionId = testMsg.sessionId,
                sequenceNumber = testMsg.sequenceNumber,
                messageId = testMsg.messageId
            )
            writeExecutor.execute {
                val stream = synchronized(sessionLock) {
                    if (generation == sessionGeneration) outputStream else null
                } ?: return@execute
                try {
                    writeLineToStream(stream, ackLine)
                } catch (_: IOException) {
                    if (isSessionActive(generation)) {
                        handleWriteFailure(generation)
                    }
                }
            }
            return
        }

        val ack = TestProtocol.parseAck(line)
        if (ack != null) {
            // Invoke directly on reader thread so RTT excludes main-thread Handler jitter.
            ackListener?.onAckReceived(ack)
        }
    }

    private fun handleWriteFailure(failedGeneration: Long) {
        val socketToClose: BluetoothSocket?
        val nextState: TransportConnectionState
        synchronized(sessionLock) {
            if (failedGeneration != sessionGeneration) return
            socketToClose = activeSocket
            activeSocket = null
            outputStream = null
            connectedPeerName = null
            // Keep serverSocket open in receiver mode so it can accept reconnection.
            if (serverSocket == null) {
                sessionGeneration++
                currentState = TransportConnectionState.DISCONNECTED
            } else {
                currentState = TransportConnectionState.LISTENING
            }
            nextState = currentState
        }
        ioExecutor.execute {
            closeQuietly(socketToClose)
            onMain {
                val msg = if (nextState == TransportConnectionState.LISTENING) {
                    "Connection lost. Waiting for connection..."
                } else {
                    "Disconnected"
                }
                listener?.onStateChanged(nextState, msg)
            }
        }
    }

    private fun resetSessionAndAdvanceGeneration(): Long {
        val (oldSocket, oldServer) = detachCurrentSessionAndAdvanceGeneration()
        closeQuietly(oldSocket)
        closeQuietly(oldServer)
        return synchronized(sessionLock) { sessionGeneration }
    }

    private fun detachCurrentSessionAndAdvanceGeneration(): Pair<BluetoothSocket?, BluetoothServerSocket?> {
        synchronized(sessionLock) {
            sessionGeneration++
            currentState = TransportConnectionState.DISCONNECTED
            connectedPeerName = null
            val oldSocket = activeSocket
            val oldServer = serverSocket
            activeSocket = null
            serverSocket = null
            outputStream = null
            return Pair(oldSocket, oldServer)
        }
    }

    private fun isSessionActive(generation: Long): Boolean {
        synchronized(sessionLock) {
            return generation == sessionGeneration
        }
    }

    private fun updateState(generation: Long, state: TransportConnectionState, statusMessage: String) {
        synchronized(sessionLock) {
            if (generation != sessionGeneration) return
            currentState = state
        }
        onMain {
            if (isSessionActive(generation)) {
                listener?.onStateChanged(state, statusMessage)
            }
        }
    }

    private fun transitionToDisconnectedIfActive(generation: Long, statusMessage: String) {
        synchronized(sessionLock) {
            if (generation != sessionGeneration) return
            sessionGeneration++
            currentState = TransportConnectionState.DISCONNECTED
            connectedPeerName = null
        }
        onMain {
            listener?.onStateChanged(TransportConnectionState.DISCONNECTED, statusMessage)
        }
    }

    private fun notifyError(message: String) {
        onMain { listener?.onError(message) }
    }

    private fun onMain(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action()
        } else {
            mainHandler.post(action)
        }
    }

    private fun closeQuietly(socket: BluetoothSocket?) {
        try {
            socket?.close()
        } catch (_: IOException) {
        }
    }

    private fun closeQuietly(server: BluetoothServerSocket?) {
        try {
            server?.close()
        } catch (_: IOException) {
        }
    }
}
