package com.itantra.transceiver

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.AdvertisingSet
import android.bluetooth.le.AdvertisingSetCallback
import android.bluetooth.le.AdvertisingSetParameters
import android.bluetooth.le.BluetoothLeAdvertiser
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

data class BleDiscoveredDevice(
    val device: BluetoothDevice,
    val name: String,
    val address: String,
    val rssi: Int
)

/**
 * Splits newline-delimited UTF-8 messages into ATT-sized chunks so 100-byte frames transmit
 * cleanly even when BLE MTU stays at its 23-byte default (20-byte payload).
 */
object BleFramer {

    const val DEFAULT_MTU = 23
    const val ATT_HEADER_BYTES = 3
    const val MIN_CHUNK_PAYLOAD_BYTES = DEFAULT_MTU - ATT_HEADER_BYTES

    fun maxPayloadBytesForMtu(mtu: Int): Int {
        return (mtu - ATT_HEADER_BYTES).coerceAtLeast(MIN_CHUNK_PAYLOAD_BYTES)
    }

    fun chunkLine(line: String, maxChunkBytes: Int): List<ByteArray> {
        val safeMax = maxChunkBytes.coerceAtLeast(1)
        val payload = (line + "\n").toByteArray(StandardCharsets.UTF_8)
        val chunks = ArrayList<ByteArray>((payload.size + safeMax - 1) / safeMax)
        var offset = 0
        while (offset < payload.size) {
            val end = (offset + safeMax).coerceAtMost(payload.size)
            chunks.add(payload.copyOfRange(offset, end))
            offset = end
        }
        return chunks
    }
}

/**
 * Reassembles incoming raw BLE byte chunks into complete UTF-8 lines delimited by '\n'.
 * Accumulates raw bytes before UTF-8 decoding so multi-byte characters split across chunks stay valid.
 */
class BleReassembler(
    private val maxBufferBytes: Int = 65_536
) {
    private val lock = Any()
    private val buffer = ByteArrayOutputStream()

    fun appendChunk(chunk: ByteArray): List<String> {
        if (chunk.isEmpty()) return emptyList()
        val lines = mutableListOf<String>()

        synchronized(lock) {
            if (buffer.size() + chunk.size > maxBufferBytes) {
                buffer.reset()
            }
            buffer.write(chunk)
            val bytes = buffer.toByteArray()
            var start = 0
            for (i in bytes.indices) {
                if (bytes[i] == '\n'.code.toByte()) {
                    var end = i
                    if (end > start && bytes[end - 1] == '\r'.code.toByte()) {
                        end--
                    }
                    if (end > start) {
                        lines.add(String(bytes, start, end - start, StandardCharsets.UTF_8))
                    }
                    start = i + 1
                }
            }
            if (start > 0) {
                buffer.reset()
                if (start < bytes.size) {
                    buffer.write(bytes, start, bytes.size - start)
                }
            }
        }
        return lines
    }

    fun clear() {
        synchronized(lock) {
            buffer.reset()
        }
    }
}

/**
 * Manages BLE Peripheral (GATT Server + Advertising) and Central (Scanner + GATT Client)
 * sessions with serialized chunked writes/notifications and API 33+ GATT compatibility.
 */
class BleManager(context: Context) : BluetoothTransport {

    override val mode: TransportMode = TransportMode.BLE

    companion object {
        // Dedicated BLE UUIDs kept separate from RFCOMM BluetoothManager.SERVICE_UUID.
        val BLE_SERVICE_UUID: UUID = UUID.fromString("b7e60001-4a7d-4e20-9a11-8ce255c00001")
        val RX_CHAR_UUID: UUID = UUID.fromString("b7e60001-4a7d-4e20-9a11-8ce255c00002")
        val TX_CHAR_UUID: UUID = UUID.fromString("b7e60001-4a7d-4e20-9a11-8ce255c00003")
        val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        private const val TAG = "iTantraBLE"
        private const val REQUESTED_MTU = 512
        private const val SCAN_TIMEOUT_MS = 12_000L
        private const val WRITE_CALLBACK_TIMEOUT_MS = 5_000L
        private const val RSSI_POLL_INTERVAL_MS = 2_000L
    }

    private enum class Role {
        NONE,
        SERVER,
        CLIENT
    }

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor: ExecutorService = Executors.newCachedThreadPool()
    private val writeExecutor: ExecutorService = Executors.newSingleThreadExecutor()

    private val systemBtManager: android.bluetooth.BluetoothManager? by lazy {
        appContext.getSystemService(android.bluetooth.BluetoothManager::class.java)
    }

    private val adapter: BluetoothAdapter?
        get() = systemBtManager?.adapter

    private val sessionLock = Any()
    private val writeLock = Any()
    private val operationSignalLock = Any()

    private var sessionGeneration: Long = 0L
    private var activeRole: Role = Role.NONE
    private var currentState: TransportConnectionState = TransportConnectionState.DISCONNECTED
    private var connectedPeerName: String? = null
    private var negotiatedMtu: Int = BleFramer.DEFAULT_MTU
    private var lastRssiDbm: Int? = null

    // Client state
    private var activeGatt: BluetoothGatt? = null
    private var clientRxChar: BluetoothGattCharacteristic? = null
    private var clientTxChar: BluetoothGattCharacteristic? = null
    private var rssiPollRunnable: Runnable? = null

    // Server state
    private var gattServer: BluetoothGattServer? = null
    private var serverTxChar: BluetoothGattCharacteristic? = null
    private var advertiser: BluetoothLeAdvertiser? = null
    private var advertiseCallback: AdvertiseCallback? = null
    private var advertisingSetCallback: AdvertisingSetCallback? = null
    private var subscribedClientDevice: BluetoothDevice? = null
    private var notificationsSubscribed: Boolean = false

    // Scan state
    private var activeScanner: BluetoothLeScanner? = null
    private var activeScanCallback: ScanCallback? = null
    private var scanStopRunnable: Runnable? = null
    private val discoveredMap = LinkedHashMap<String, BleDiscoveredDevice>()
    private var scanResultsListener: ((List<BleDiscoveredDevice>) -> Unit)? = null
    private var scanStateListener: ((Boolean) -> Unit)? = null

    // Serialized GATT write/notify completion signal
    private var pendingOpLatch: CountDownLatch? = null
    private var pendingOpSuccess: Boolean = false

    private val reassembler = BleReassembler()

    @Volatile
    private var listener: BluetoothTransport.Listener? = null

    @Volatile
    private var ackListener: BluetoothTransport.AckListener? = null

    @Volatile
    private var chunkAckListener: BluetoothTransport.ChunkAckListener? = null

    private val protocolReceiver = ProtocolReceiverHandler(
        nanoTimeProvider = SystemClock::elapsedRealtimeNanos,
        dispatchWriteLine = { line ->
            val gen = synchronized(sessionLock) { sessionGeneration }
            writeExecutor.execute {
                if (isSessionActive(gen)) {
                    sendFramedLineInternal(line)
                }
            }
        },
        legacyAckListenerProvider = { ackListener },
        chunkAckListenerProvider = { chunkAckListener }
    )

    override fun setListener(listener: BluetoothTransport.Listener?) {
        this.listener = listener
    }

    override fun setAckListener(listener: BluetoothTransport.AckListener?) {
        this.ackListener = listener
    }

    override fun setChunkAckListener(listener: BluetoothTransport.ChunkAckListener?) {
        this.chunkAckListener = listener
    }

    override fun isSupported(): Boolean {
        return adapter != null &&
            appContext.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)
    }

    override fun isEnabled(): Boolean = adapter?.isEnabled == true

    fun hasScanPermissions(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.BLUETOOTH_SCAN
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.BLUETOOTH
            ) == PackageManager.PERMISSION_GRANTED &&
                ContextCompat.checkSelfPermission(
                    appContext,
                    Manifest.permission.BLUETOOTH_ADMIN
                ) == PackageManager.PERMISSION_GRANTED &&
                ContextCompat.checkSelfPermission(
                    appContext,
                    Manifest.permission.ACCESS_FINE_LOCATION
                ) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun hasConnectPermissions(): Boolean {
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

    fun hasAdvertisePermissions(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.BLUETOOTH_ADVERTISE
            ) == PackageManager.PERMISSION_GRANTED &&
                hasConnectPermissions()
        } else {
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.BLUETOOTH
            ) == PackageManager.PERMISSION_GRANTED &&
                ContextCompat.checkSelfPermission(
                    appContext,
                    Manifest.permission.BLUETOOTH_ADMIN
                ) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun isLocationEnabledForScan(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) return true
        val lm = appContext.getSystemService(LocationManager::class.java) ?: return false
        return LocationManagerCompat.isLocationEnabled(lm)
    }

    @SuppressLint("MissingPermission")
    override fun getLocalDeviceName(): String {
        if (!hasConnectPermissions()) return "This Phone"
        return try {
            adapter?.name?.takeIf { it.isNotBlank() } ?: "This Phone"
        } catch (_: SecurityException) {
            "This Phone"
        }
    }

    override fun getConnectedPeerName(): String? = synchronized(sessionLock) { connectedPeerName }

    override fun getConnectionState(): TransportConnectionState =
        synchronized(sessionLock) { currentState }

    override fun getNegotiatedMtu(): Int? = synchronized(sessionLock) {
        if (currentState == TransportConnectionState.CONNECTED) negotiatedMtu else null
    }

    override fun getLastRssiDbm(): Int? = synchronized(sessionLock) { lastRssiDbm }

    fun setDiscoveredRssi(rssi: Int) {
        synchronized(sessionLock) {
            lastRssiDbm = rssi
        }
    }

    @SuppressLint("MissingPermission")
    fun getDeviceLabel(device: BluetoothDevice): String {
        if (!hasConnectPermissions()) return "Unknown BLE device"
        return try {
            device.name?.takeIf { it.isNotBlank() } ?: device.address
        } catch (_: SecurityException) {
            "Unknown BLE device"
        }
    }

    @SuppressLint("MissingPermission")
    fun startScan(
        onDevicesUpdated: (List<BleDiscoveredDevice>) -> Unit,
        onScanningChanged: (Boolean) -> Unit
    ) {
        val btAdapter = adapter
        if (btAdapter == null || !isSupported()) {
            notifyError("BLE is not supported on this device")
            onScanningChanged(false)
            return
        }
        if (!btAdapter.isEnabled) {
            notifyError("Please turn on Bluetooth first")
            onScanningChanged(false)
            return
        }
        if (!hasScanPermissions()) {
            notifyError("Bluetooth scan permission is required")
            onScanningChanged(false)
            return
        }
        if (!isLocationEnabledForScan()) {
            notifyError("Turn on Location services for BLE scanning on Android 11 and below")
            onScanningChanged(false)
            return
        }

        val scanner = btAdapter.bluetoothLeScanner
        if (scanner == null) {
            notifyError("BLE scanner unavailable")
            onScanningChanged(false)
            return
        }

        stopScan()

        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val device = result.device ?: return
                val scanName = try {
                    result.scanRecord?.deviceName ?: device.name
                } catch (_: SecurityException) {
                    null
                }
                val label = scanName?.takeIf { it.isNotBlank() } ?: device.address
                val item = BleDiscoveredDevice(
                    device = device,
                    name = label,
                    address = device.address,
                    rssi = result.rssi
                )
                val snapshot = synchronized(discoveredMap) {
                    discoveredMap[device.address] = item
                    discoveredMap.values.sortedByDescending { it.rssi }
                }
                onMain { scanResultsListener?.invoke(snapshot) }
            }

            override fun onScanFailed(errorCode: Int) {
                notifyError("BLE scan failed (code $errorCode)")
                stopScan()
            }
        }

        synchronized(discoveredMap) {
            discoveredMap.clear()
        }

        scanResultsListener = onDevicesUpdated
        scanStateListener = onScanningChanged
        activeScanner = scanner
        activeScanCallback = callback

        val filter = ScanFilter.Builder()
            .setServiceUuid(ParcelUuid(BLE_SERVICE_UUID))
            .build()
        val settingsBuilder = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && btAdapter.isLeCodedPhySupported) {
            // Discover both legacy LE 1M and Bluetooth 5 LE Coded (Long Range) advertisements.
            settingsBuilder
                .setLegacy(false)
                .setPhy(ScanSettings.PHY_LE_ALL_SUPPORTED)
            Log.i(TAG, "Starting BLE scan (legacy + LE Coded PHY)")
        } else {
            Log.i(TAG, "Starting BLE scan (LE 1M legacy)")
        }
        val settings = settingsBuilder.build()

        try {
            scanner.startScan(listOf(filter), settings, callback)
            onMain {
                onDevicesUpdated(emptyList())
                onScanningChanged(true)
            }
            val stopRunnable = Runnable { stopScan() }
            scanStopRunnable = stopRunnable
            mainHandler.postDelayed(stopRunnable, SCAN_TIMEOUT_MS)
        } catch (e: SecurityException) {
            activeScanner = null
            activeScanCallback = null
            notifyError("Missing BLE scan permission: ${e.message}")
            onMain { onScanningChanged(false) }
        }
    }

    @SuppressLint("MissingPermission")
    fun stopScan() {
        scanStopRunnable?.let { mainHandler.removeCallbacks(it) }
        scanStopRunnable = null
        val scanner = activeScanner
        val callback = activeScanCallback
        activeScanner = null
        activeScanCallback = null
        if (scanner != null && callback != null && hasScanPermissions()) {
            try {
                scanner.stopScan(callback)
            } catch (_: Exception) {
            }
        }
        val stateCb = scanStateListener
        onMain { stateCb?.invoke(false) }
    }

    @SuppressLint("MissingPermission")
    override fun startServer() {
        val btAdapter = adapter
        if (btAdapter == null || !isSupported()) {
            notifyError("BLE is not supported on this device")
            return
        }
        if (!btAdapter.isEnabled) {
            notifyError("Please turn on Bluetooth first")
            return
        }
        if (!hasAdvertisePermissions()) {
            notifyError("BLE advertise and connect permissions are required")
            return
        }
        val btAdvertiser = btAdapter.bluetoothLeAdvertiser
        if (btAdvertiser == null) {
            notifyError("BLE peripheral advertising is not supported on this device")
            return
        }

        stopScan()

        ioExecutor.execute {
            val myGen = resetSessionAndAdvanceGeneration(Role.SERVER)
            val btManager = systemBtManager
            if (btManager == null) {
                transitionToDisconnectedIfActive(myGen, "BLE manager unavailable")
                return@execute
            }

            val serverCb = createGattServerCallback(myGen)
            val server = try {
                btManager.openGattServer(appContext, serverCb)
            } catch (e: SecurityException) {
                notifyError("Missing BLE permission: ${e.message}")
                transitionToDisconnectedIfActive(myGen, "Disconnected")
                return@execute
            }

            if (server == null) {
                notifyError("Unable to open BLE GATT server")
                transitionToDisconnectedIfActive(myGen, "Disconnected")
                return@execute
            }

            val rxChar = BluetoothGattCharacteristic(
                RX_CHAR_UUID,
                BluetoothGattCharacteristic.PROPERTY_WRITE or
                    BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
                BluetoothGattCharacteristic.PERMISSION_WRITE
            )
            val txChar = BluetoothGattCharacteristic(
                TX_CHAR_UUID,
                BluetoothGattCharacteristic.PROPERTY_NOTIFY,
                BluetoothGattCharacteristic.PERMISSION_READ
            )
            val cccd = BluetoothGattDescriptor(
                CCCD_UUID,
                BluetoothGattDescriptor.PERMISSION_READ or
                    BluetoothGattDescriptor.PERMISSION_WRITE
            )
            txChar.addDescriptor(cccd)

            val service = BluetoothGattService(
                BLE_SERVICE_UUID,
                BluetoothGattService.SERVICE_TYPE_PRIMARY
            )
            service.addCharacteristic(rxChar)
            service.addCharacteristic(txChar)

            val registered = synchronized(sessionLock) {
                if (myGen != sessionGeneration) {
                    false
                } else {
                    gattServer = server
                    serverTxChar = txChar
                    advertiser = btAdvertiser
                    true
                }
            }
            if (!registered) {
                closeServerQuietly(server)
                return@execute
            }

            if (!server.addService(service)) {
                notifyError("Failed to register BLE GATT service")
                disconnect("BLE server failed")
                return@execute
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                btAdapter.isLeExtendedAdvertisingSupported &&
                btAdapter.isLeCodedPhySupported
            ) {
                startExtendedCodedAdvertising(btAdvertiser, myGen, server)
            } else {
                startLegacyAdvertising(btAdvertiser, myGen, server)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun startExtendedCodedAdvertising(
        btAdvertiser: BluetoothLeAdvertiser,
        myGen: Long,
        server: BluetoothGattServer
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            startLegacyAdvertising(btAdvertiser, myGen, server)
            return
        }
        val setCallback = object : AdvertisingSetCallback() {
            override fun onAdvertisingSetStarted(
                advertisingSet: AdvertisingSet?,
                txPower: Int,
                status: Int
            ) {
                if (!isSessionActive(myGen)) return
                if (status == ADVERTISE_SUCCESS) {
                    Log.i(TAG, "Extended LE Coded advertising started (txPower=$txPower dBm)")
                    updateState(myGen, TransportConnectionState.LISTENING, "Advertising BLE service (Long Range)...")
                } else {
                    Log.w(TAG, "Extended LE Coded advertising failed (status=$status), falling back to legacy")
                    synchronized(sessionLock) {
                        if (advertisingSetCallback === this) advertisingSetCallback = null
                    }
                    startLegacyAdvertising(btAdvertiser, myGen, server)
                }
            }
        }

        synchronized(sessionLock) {
            if (myGen != sessionGeneration) {
                closeServerQuietly(server)
                return
            }
            advertisingSetCallback = setCallback
        }

        val params = AdvertisingSetParameters.Builder()
            .setLegacyMode(false)
            .setConnectable(true)
            .setInterval(AdvertisingSetParameters.INTERVAL_LOW)
            .setTxPowerLevel(AdvertisingSetParameters.TX_POWER_MAX)
            .setPrimaryPhy(BluetoothDevice.PHY_LE_CODED)
            .setSecondaryPhy(BluetoothDevice.PHY_LE_CODED)
            .build()

        // Connectable extended advertising supports larger payloads, so UUID + name fit in one packet.
        val advData = AdvertiseData.Builder()
            .setIncludeDeviceName(true)
            .addServiceUuid(ParcelUuid(BLE_SERVICE_UUID))
            .build()

        try {
            updateState(myGen, TransportConnectionState.LISTENING, "Starting BLE server (Long Range)...")
            btAdvertiser.startAdvertisingSet(params, advData, null, null, null, setCallback)
        } catch (e: Exception) {
            Log.w(TAG, "startAdvertisingSet threw ${e.message}, falling back to legacy")
            synchronized(sessionLock) {
                if (advertisingSetCallback === setCallback) advertisingSetCallback = null
            }
            startLegacyAdvertising(btAdvertiser, myGen, server)
        }
    }

    @SuppressLint("MissingPermission")
    private fun startLegacyAdvertising(
        btAdvertiser: BluetoothLeAdvertiser,
        myGen: Long,
        server: BluetoothGattServer
    ) {
        val advCallback = object : AdvertiseCallback() {
            override fun onStartSuccess(settingsInEffect: AdvertiseSettings) {
                Log.i(TAG, "Legacy BLE advertising started (TX_POWER_HIGH)")
                updateState(myGen, TransportConnectionState.LISTENING, "Advertising BLE service...")
            }

            override fun onStartFailure(errorCode: Int) {
                Log.e(TAG, "Legacy BLE advertising failed (code=$errorCode)")
                if (isSessionActive(myGen)) {
                    notifyError("BLE advertising failed (code $errorCode)")
                    transitionToDisconnectedIfActive(myGen, "BLE advertising failed")
                }
            }
        }

        synchronized(sessionLock) {
            if (myGen != sessionGeneration) {
                closeServerQuietly(server)
                return
            }
            advertiseCallback = advCallback
        }

        val advSettings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .setConnectable(true)
            .build()

        // Keep Service UUID in primary packet and device name in scan response to stay under 31 bytes.
        val advData = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .addServiceUuid(ParcelUuid(BLE_SERVICE_UUID))
            .build()

        val scanResponse = AdvertiseData.Builder()
            .setIncludeDeviceName(true)
            .build()

        try {
            updateState(myGen, TransportConnectionState.LISTENING, "Starting BLE server...")
            btAdvertiser.startAdvertising(advSettings, advData, scanResponse, advCallback)
        } catch (e: SecurityException) {
            notifyError("Missing BLE advertise permission: ${e.message}")
            disconnect("Disconnected")
        }
    }

    @SuppressLint("MissingPermission")
    override fun connectToDevice(device: BluetoothDevice) {
        val btAdapter = adapter
        if (btAdapter == null || !isSupported()) {
            notifyError("BLE is not supported on this device")
            return
        }
        if (!btAdapter.isEnabled) {
            notifyError("Please turn on Bluetooth first")
            return
        }
        if (!hasConnectPermissions()) {
            notifyError("Bluetooth connect permission is required")
            return
        }

        stopScan()
        val deviceName = getDeviceLabel(device)

        ioExecutor.execute {
            val myGen = resetSessionAndAdvanceGeneration(Role.CLIENT)
            updateState(myGen, TransportConnectionState.CONNECTING, "Connecting via BLE to $deviceName...")

            val gattCb = createGattClientCallback(myGen, deviceName)
            val gatt = try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && btAdapter.isLeCodedPhySupported) {
                    Log.i(TAG, "Connecting GATT to $deviceName with LE 1M + Coded PHY mask")
                    device.connectGatt(
                        appContext,
                        false,
                        gattCb,
                        BluetoothDevice.TRANSPORT_LE,
                        BluetoothDevice.PHY_LE_1M_MASK or BluetoothDevice.PHY_LE_CODED_MASK
                    )
                } else {
                    Log.i(TAG, "Connecting GATT to $deviceName (LE 1M)")
                    device.connectGatt(appContext, false, gattCb, BluetoothDevice.TRANSPORT_LE)
                }
            } catch (e: SecurityException) {
                notifyError("Missing BLE connect permission: ${e.message}")
                transitionToDisconnectedIfActive(myGen, "Disconnected")
                return@execute
            }

            if (gatt == null) {
                notifyError("Failed to create BLE GATT connection")
                transitionToDisconnectedIfActive(myGen, "Connection failed")
                return@execute
            }

            val registered = synchronized(sessionLock) {
                if (myGen != sessionGeneration) {
                    false
                } else {
                    activeGatt = gatt
                    true
                }
            }
            if (!registered) {
                closeGattQuietly(gatt)
            }
        }
    }

    override fun sendMessage(message: String) {
        val sanitized = message.trim().replace("\r\n", " ").replace("\n", " ")
        if (sanitized.isEmpty()) return

        writeExecutor.execute {
            if (getConnectionState() != TransportConnectionState.CONNECTED) {
                notifyError("Not connected to another phone")
                return@execute
            }
            if (sendFramedLineInternal(sanitized)) {
                onMain { listener?.onMessageSent(sanitized) }
            } else {
                notifyError("BLE send failed")
            }
        }
    }

    override fun sendProtocolLineSync(wireLine: String): Boolean {
        if (getConnectionState() != TransportConnectionState.CONNECTED) return false
        return sendFramedLineInternal(wireLine)
    }

    override fun disconnect(statusMessage: String) {
        stopScan()
        val cleanup = detachCurrentSessionAndAdvanceGeneration()
        failPendingOperationSignal()
        ioExecutor.execute {
            performCleanup(cleanup)
            onMain {
                listener?.onStateChanged(TransportConnectionState.DISCONNECTED, statusMessage)
            }
        }
    }

    override fun shutdown() {
        stopScan()
        val cleanup = detachCurrentSessionAndAdvanceGeneration()
        failPendingOperationSignal()
        ioExecutor.execute {
            performCleanup(cleanup)
        }
        ioExecutor.shutdown()
        writeExecutor.shutdown()
    }

    @SuppressLint("MissingPermission")
    private fun sendFramedLineInternal(line: String): Boolean {
        synchronized(writeLock) {
            val role: Role
            val mtu: Int
            val gen: Long
            synchronized(sessionLock) {
                if (currentState != TransportConnectionState.CONNECTED) return false
                role = activeRole
                mtu = negotiatedMtu
                gen = sessionGeneration
            }

            val maxChunk = BleFramer.maxPayloadBytesForMtu(mtu)
            val chunks = BleFramer.chunkLine(line, maxChunk)

            for (chunk in chunks) {
                if (!isSessionActive(gen) || getConnectionState() != TransportConnectionState.CONNECTED) {
                    return false
                }
                val sent = when (role) {
                    Role.CLIENT -> sendChunkFromClient(gen, chunk)
                    Role.SERVER -> sendChunkFromServer(gen, chunk)
                    Role.NONE -> false
                }
                if (!sent) {
                    return false
                }
            }
            return true
        }
    }

    @SuppressLint("MissingPermission")
    private fun sendChunkFromClient(generation: Long, chunk: ByteArray): Boolean {
        val gatt: BluetoothGatt
        val rxChar: BluetoothGattCharacteristic
        synchronized(sessionLock) {
            if (generation != sessionGeneration) return false
            gatt = activeGatt ?: return false
            rxChar = clientRxChar ?: return false
        }

        val latch = prepareOperationSignal()
        val initiated = try {
            writeCharacteristicCompat(gatt, rxChar, chunk)
        } catch (_: SecurityException) {
            false
        }
        if (!initiated) {
            clearOperationSignal(latch)
            return false
        }

        val completed = latch.await(WRITE_CALLBACK_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        val ok = completed && consumeOperationSuccess(latch)
        if (!ok && isSessionActive(generation)) {
            disconnect("BLE connection lost")
        }
        return ok
    }

    @SuppressLint("MissingPermission")
    private fun sendChunkFromServer(generation: Long, chunk: ByteArray): Boolean {
        val server: BluetoothGattServer
        val txChar: BluetoothGattCharacteristic
        val targetDevice: BluetoothDevice
        synchronized(sessionLock) {
            if (generation != sessionGeneration || !notificationsSubscribed) return false
            server = gattServer ?: return false
            txChar = serverTxChar ?: return false
            targetDevice = subscribedClientDevice ?: return false
        }

        val latch = prepareOperationSignal()
        val initiated = try {
            notifyCharacteristicCompat(server, targetDevice, txChar, chunk)
        } catch (_: SecurityException) {
            false
        }
        if (!initiated) {
            clearOperationSignal(latch)
            return false
        }

        val completed = latch.await(WRITE_CALLBACK_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        val ok = completed && consumeOperationSuccess(latch)
        if (!ok && isSessionActive(generation)) {
            handleServerClientDisconnected(generation, targetDevice)
        }
        return ok
    }

    @SuppressLint("MissingPermission")
    private fun writeCharacteristicCompat(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        value: ByteArray
    ): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeCharacteristic(
                characteristic,
                value,
                BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            ) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            run {
                characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                characteristic.value = value
                gatt.writeCharacteristic(characteristic)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun writeDescriptorCompat(
        gatt: BluetoothGatt,
        descriptor: BluetoothGattDescriptor,
        value: ByteArray
    ): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeDescriptor(descriptor, value) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            run {
                descriptor.value = value
                gatt.writeDescriptor(descriptor)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun notifyCharacteristicCompat(
        server: BluetoothGattServer,
        device: BluetoothDevice,
        characteristic: BluetoothGattCharacteristic,
        value: ByteArray
    ): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            server.notifyCharacteristicChanged(
                device,
                characteristic,
                false,
                value
            ) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            run {
                characteristic.value = value
                server.notifyCharacteristicChanged(device, characteristic, false)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun createGattClientCallback(
        generation: Long,
        deviceName: String
    ): BluetoothGattCallback {
        return object : BluetoothGattCallback() {
            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                Log.i(TAG, "Client onConnectionStateChange status=$status newState=$newState")
                if (!isSessionActive(generation)) {
                    closeGattQuietly(gatt)
                    return
                }
                if (status != BluetoothGatt.GATT_SUCCESS || newState == BluetoothProfile.STATE_DISCONNECTED) {
                    val wasConnecting = getConnectionState() == TransportConnectionState.CONNECTING
                    failPendingOperationSignal()
                    reassembler.clear()
                    synchronized(sessionLock) {
                        if (activeGatt === gatt) {
                            activeGatt = null
                            clientRxChar = null
                            clientTxChar = null
                        }
                    }
                    closeGattQuietly(gatt)
                    if (status != BluetoothGatt.GATT_SUCCESS) {
                        notifyError(
                            if (wasConnecting) "BLE connection failed (status $status)"
                            else "BLE link dropped (status $status)"
                        )
                    }
                    transitionToDisconnectedIfActive(
                        generation,
                        if (status != BluetoothGatt.GATT_SUCCESS) "Disconnected from $deviceName (status $status)"
                        else "Disconnected from $deviceName"
                    )
                    return
                }

                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    reassembler.clear()
                    val mtuRequested = try {
                        gatt.requestMtu(REQUESTED_MTU)
                    } catch (_: SecurityException) {
                        false
                    }
                    if (!mtuRequested) {
                        try {
                            gatt.discoverServices()
                        } catch (_: SecurityException) {
                            disconnect("Missing BLE permission")
                        }
                    }
                }
            }

            override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
                if (!isSessionActive(generation)) return
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    synchronized(sessionLock) {
                        negotiatedMtu = mtu.coerceAtLeast(BleFramer.DEFAULT_MTU)
                    }
                }
                try {
                    if (!gatt.discoverServices()) {
                        notifyError("BLE service discovery failed to start")
                        disconnect("Disconnected")
                    }
                } catch (_: SecurityException) {
                    disconnect("Missing BLE permission")
                }
            }

            override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                if (!isSessionActive(generation)) return
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    notifyError("BLE service discovery failed (status $status)")
                    disconnect("Disconnected")
                    return
                }

                val service = gatt.getService(BLE_SERVICE_UUID)
                val rx = service?.getCharacteristic(RX_CHAR_UUID)
                val tx = service?.getCharacteristic(TX_CHAR_UUID)
                val cccd = tx?.getDescriptor(CCCD_UUID)

                if (service == null || rx == null || tx == null || cccd == null) {
                    notifyError("iTantra BLE service not found on peer")
                    disconnect("Disconnected")
                    return
                }

                synchronized(sessionLock) {
                    if (generation != sessionGeneration) return
                    clientRxChar = rx
                    clientTxChar = tx
                }

                val enabledLocal = try {
                    gatt.setCharacteristicNotification(tx, true)
                } catch (_: SecurityException) {
                    false
                }
                if (!enabledLocal) {
                    notifyError("Failed to enable local BLE notifications")
                    disconnect("Disconnected")
                    return
                }

                val descriptorOk = try {
                    writeDescriptorCompat(
                        gatt,
                        cccd,
                        BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    )
                } catch (_: SecurityException) {
                    false
                }
                if (!descriptorOk) {
                    notifyError("Failed to subscribe to BLE notifications")
                    disconnect("Disconnected")
                }
            }

            override fun onDescriptorWrite(
                gatt: BluetoothGatt,
                descriptor: BluetoothGattDescriptor,
                status: Int
            ) {
                if (!isSessionActive(generation)) return
                if (descriptor.uuid == CCCD_UUID) {
                    if (status == BluetoothGatt.GATT_SUCCESS) {
                        val mtuNow: Int
                        synchronized(sessionLock) {
                            connectedPeerName = deviceName
                            mtuNow = negotiatedMtu
                        }
                        try {
                            gatt.readRemoteRssi()
                        } catch (_: SecurityException) {
                        }
                        startRssiPolling(generation, gatt)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && adapter?.isLeCodedPhySupported == true) {
                            try {
                                gatt.setPreferredPhy(
                                    BluetoothDevice.PHY_LE_CODED_MASK,
                                    BluetoothDevice.PHY_LE_CODED_MASK,
                                    BluetoothDevice.PHY_OPTION_S8
                                )
                                Log.i(TAG, "Requested LE Coded PHY (S=8) for long range")
                            } catch (e: Exception) {
                                Log.w(TAG, "setPreferredPhy failed: ${e.message}")
                            }
                        }
                        updateState(
                            generation,
                            TransportConnectionState.CONNECTED,
                            "Connected to $deviceName (BLE, MTU $mtuNow)"
                        )
                    } else {
                        notifyError("BLE CCCD subscription failed (status $status)")
                        disconnect("Disconnected")
                    }
                }
            }

            override fun onPhyUpdate(gatt: BluetoothGatt, txPhy: Int, rxPhy: Int, status: Int) {
                Log.i(TAG, "Client onPhyUpdate tx=${phyLabel(txPhy)} rx=${phyLabel(rxPhy)} status=$status")
                if (status == BluetoothGatt.GATT_SUCCESS && isSessionActive(generation)) {
                    val mtuNow = synchronized(sessionLock) { negotiatedMtu }
                    if (txPhy == BluetoothDevice.PHY_LE_CODED || rxPhy == BluetoothDevice.PHY_LE_CODED) {
                        updateState(
                            generation,
                            TransportConnectionState.CONNECTED,
                            "Connected to $deviceName (BLE Long Range, MTU $mtuNow)"
                        )
                    }
                }
            }

            override fun onReadRemoteRssi(gatt: BluetoothGatt, rssi: Int, status: Int) {
                Log.i(TAG, "Client onReadRemoteRssi rssi=$rssi dBm status=$status")
                if (status == BluetoothGatt.GATT_SUCCESS && isSessionActive(generation)) {
                    synchronized(sessionLock) {
                        lastRssiDbm = rssi
                    }
                }
            }

            override fun onCharacteristicWrite(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                status: Int
            ) {
                completeOperationSignal(status == BluetoothGatt.GATT_SUCCESS)
            }

            @Deprecated("Used on Android 12 and below")
            override fun onCharacteristicChanged(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic
            ) {
                if (!isSessionActive(generation)) return
                if (characteristic.uuid == TX_CHAR_UUID) {
                    @Suppress("DEPRECATION")
                    val bytes = characteristic.value ?: return
                    handleIncomingBytes(bytes, generation)
                }
            }

            override fun onCharacteristicChanged(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray
            ) {
                if (!isSessionActive(generation)) return
                if (characteristic.uuid == TX_CHAR_UUID) {
                    handleIncomingBytes(value, generation)
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun createGattServerCallback(generation: Long): BluetoothGattServerCallback {
        return object : BluetoothGattServerCallback() {
            override fun onConnectionStateChange(
                device: BluetoothDevice,
                status: Int,
                newState: Int
            ) {
                Log.i(TAG, "Server onConnectionStateChange device=${device.address} status=$status newState=$newState")
                if (!isSessionActive(generation)) return
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    val subscribed = synchronized(sessionLock) { subscribedClientDevice }
                    if (subscribed == null || subscribed.address == device.address) {
                        reassembler.clear()
                    }
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    handleServerClientDisconnected(generation, device)
                }
            }

            override fun onPhyUpdate(device: BluetoothDevice, txPhy: Int, rxPhy: Int, status: Int) {
                Log.i(TAG, "Server onPhyUpdate device=${device.address} tx=${phyLabel(txPhy)} rx=${phyLabel(rxPhy)} status=$status")
            }

            override fun onMtuChanged(device: BluetoothDevice, mtu: Int) {
                Log.i(TAG, "Server onMtuChanged device=${device.address} mtu=$mtu")
                if (!isSessionActive(generation)) return
                synchronized(sessionLock) {
                    negotiatedMtu = mtu.coerceAtLeast(BleFramer.DEFAULT_MTU)
                }
            }

            override fun onDescriptorWriteRequest(
                device: BluetoothDevice,
                requestId: Int,
                descriptor: BluetoothGattDescriptor,
                preparedWrite: Boolean,
                responseNeeded: Boolean,
                offset: Int,
                value: ByteArray?
            ) {
                val server = synchronized(sessionLock) {
                    if (generation == sessionGeneration) gattServer else null
                } ?: return

                if (descriptor.uuid == CCCD_UUID && descriptor.characteristic?.uuid == TX_CHAR_UUID) {
                    if (responseNeeded) {
                        try {
                            server.sendResponse(
                                device,
                                requestId,
                                BluetoothGatt.GATT_SUCCESS,
                                offset,
                                value
                            )
                        } catch (_: SecurityException) {
                        }
                    }

                    val enableNotify = value?.contentEquals(
                        BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    ) == true || value?.contentEquals(
                        BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                    ) == true

                    val peerName = getDeviceLabel(device)
                    if (enableNotify) {
                        reassembler.clear()
                        synchronized(sessionLock) {
                            if (generation != sessionGeneration) return
                            subscribedClientDevice = device
                            notificationsSubscribed = true
                            connectedPeerName = peerName
                        }
                        updateState(
                            generation,
                            TransportConnectionState.CONNECTED,
                            "Connected to $peerName (BLE)"
                        )
                    } else {
                        handleServerClientDisconnected(generation, device)
                    }
                } else if (responseNeeded) {
                    try {
                        server.sendResponse(
                            device,
                            requestId,
                            BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED,
                            0,
                            null
                        )
                    } catch (_: SecurityException) {
                    }
                }
            }

            override fun onCharacteristicWriteRequest(
                device: BluetoothDevice,
                requestId: Int,
                characteristic: BluetoothGattCharacteristic,
                preparedWrite: Boolean,
                responseNeeded: Boolean,
                offset: Int,
                value: ByteArray?
            ) {
                val server = synchronized(sessionLock) {
                    if (generation == sessionGeneration) gattServer else null
                } ?: return

                if (characteristic.uuid == RX_CHAR_UUID) {
                    if (responseNeeded) {
                        try {
                            server.sendResponse(
                                device,
                                requestId,
                                BluetoothGatt.GATT_SUCCESS,
                                offset,
                                value
                            )
                        } catch (_: SecurityException) {
                        }
                    }
                    if (value != null && value.isNotEmpty() && isSessionActive(generation)) {
                        handleIncomingBytes(value, generation)
                    }
                } else if (responseNeeded) {
                    try {
                        server.sendResponse(
                            device,
                            requestId,
                            BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED,
                            0,
                            null
                        )
                    } catch (_: SecurityException) {
                    }
                }
            }

            override fun onNotificationSent(device: BluetoothDevice, status: Int) {
                completeOperationSignal(status == BluetoothGatt.GATT_SUCCESS)
            }
        }
    }

    private fun handleServerClientDisconnected(generation: Long, device: BluetoothDevice) {
        val shouldNotifyListening: Boolean
        val peerName = getDeviceLabel(device)
        synchronized(sessionLock) {
            if (generation != sessionGeneration) return
            // Only react to the device currently subscribed to our GATT server (ignore unrelated background peers).
            val matches = subscribedClientDevice?.address == device.address
            if (!matches) return
            shouldNotifyListening = currentState == TransportConnectionState.CONNECTED
            subscribedClientDevice = null
            notificationsSubscribed = false
            connectedPeerName = null
            negotiatedMtu = BleFramer.DEFAULT_MTU
            if (gattServer != null) {
                currentState = TransportConnectionState.LISTENING
            }
        }
        failPendingOperationSignal()
        reassembler.clear()
        if (shouldNotifyListening) {
            updateState(
                generation,
                TransportConnectionState.LISTENING,
                "$peerName disconnected. Advertising BLE service..."
            )
        }
    }

    private fun handleIncomingBytes(bytes: ByteArray, generation: Long) {
        val lines = reassembler.appendChunk(bytes)
        for (line in lines) {
            if (!isSessionActive(generation)) return
            if (TestProtocol.isProtocolFrame(line)) {
                protocolReceiver.handleProtocolLine(line)
            } else {
                onMain { listener?.onMessageReceived(line) }
            }
        }
    }

    private fun prepareOperationSignal(): CountDownLatch {
        val latch = CountDownLatch(1)
        synchronized(operationSignalLock) {
            pendingOpSuccess = false
            pendingOpLatch = latch
        }
        return latch
    }

    private fun completeOperationSignal(success: Boolean) {
        synchronized(operationSignalLock) {
            pendingOpSuccess = success
            pendingOpLatch?.countDown()
        }
    }

    private fun failPendingOperationSignal() {
        completeOperationSignal(false)
    }

    private fun clearOperationSignal(latch: CountDownLatch) {
        synchronized(operationSignalLock) {
            if (pendingOpLatch === latch) {
                pendingOpLatch = null
            }
        }
    }

    private fun consumeOperationSuccess(latch: CountDownLatch): Boolean {
        synchronized(operationSignalLock) {
            if (pendingOpLatch === latch) {
                pendingOpLatch = null
            }
            return pendingOpSuccess
        }
    }

    private data class CleanupResources(
        val gatt: BluetoothGatt?,
        val server: BluetoothGattServer?,
        val advertiser: BluetoothLeAdvertiser?,
        val advertiseCallback: AdvertiseCallback?,
        val advertisingSetCallback: AdvertisingSetCallback?
    )

    private fun resetSessionAndAdvanceGeneration(newRole: Role): Long {
        val cleanup = detachCurrentSessionAndAdvanceGeneration()
        failPendingOperationSignal()
        performCleanup(cleanup)
        reassembler.clear()
        protocolReceiver.clear()
        return synchronized(sessionLock) {
            activeRole = newRole
            negotiatedMtu = BleFramer.DEFAULT_MTU
            sessionGeneration
        }
    }

    private fun detachCurrentSessionAndAdvanceGeneration(): CleanupResources {
        stopRssiPolling()
        synchronized(sessionLock) {
            sessionGeneration++
            activeRole = Role.NONE
            currentState = TransportConnectionState.DISCONNECTED
            connectedPeerName = null
            negotiatedMtu = BleFramer.DEFAULT_MTU
            lastRssiDbm = null
            subscribedClientDevice = null
            notificationsSubscribed = false
            clientRxChar = null
            clientTxChar = null
            serverTxChar = null

            val resources = CleanupResources(
                gatt = activeGatt,
                server = gattServer,
                advertiser = advertiser,
                advertiseCallback = advertiseCallback,
                advertisingSetCallback = advertisingSetCallback
            )
            activeGatt = null
            gattServer = null
            advertiser = null
            advertiseCallback = null
            advertisingSetCallback = null
            return resources
        }
    }

    @SuppressLint("MissingPermission")
    private fun performCleanup(resources: CleanupResources) {
        if (resources.advertiser != null && hasAdvertisePermissions()) {
            if (resources.advertiseCallback != null) {
                try {
                    resources.advertiser.stopAdvertising(resources.advertiseCallback)
                } catch (_: Exception) {
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && resources.advertisingSetCallback != null) {
                try {
                    resources.advertiser.stopAdvertisingSet(resources.advertisingSetCallback)
                } catch (_: Exception) {
                }
            }
        }
        closeGattQuietly(resources.gatt)
        closeServerQuietly(resources.server)
        reassembler.clear()
        protocolReceiver.clear()
    }

    private fun phyLabel(phy: Int): String = when (phy) {
        BluetoothDevice.PHY_LE_1M -> "1M"
        BluetoothDevice.PHY_LE_2M -> "2M"
        BluetoothDevice.PHY_LE_CODED -> "CODED"
        else -> phy.toString()
    }

    @SuppressLint("MissingPermission")
    private fun closeGattQuietly(gatt: BluetoothGatt?) {
        if (gatt == null) return
        try {
            gatt.disconnect()
        } catch (_: Exception) {
        }
        try {
            gatt.close()
        } catch (_: Exception) {
        }
    }

    @SuppressLint("MissingPermission")
    private fun closeServerQuietly(server: BluetoothGattServer?) {
        if (server == null) return
        try {
            server.close()
        } catch (_: Exception) {
        }
    }

    private fun isSessionActive(generation: Long): Boolean {
        synchronized(sessionLock) {
            return generation == sessionGeneration
        }
    }

    @SuppressLint("MissingPermission")
    private fun startRssiPolling(generation: Long, gatt: BluetoothGatt) {
        stopRssiPolling()
        val runnable = object : Runnable {
            override fun run() {
                val stillActive = synchronized(sessionLock) {
                    generation == sessionGeneration &&
                        activeGatt === gatt &&
                        currentState == TransportConnectionState.CONNECTED
                }
                if (!stillActive) return
                try {
                    gatt.readRemoteRssi()
                } catch (_: SecurityException) {
                    return
                } catch (_: Exception) {
                }
                mainHandler.postDelayed(this, RSSI_POLL_INTERVAL_MS)
            }
        }
        rssiPollRunnable = runnable
        mainHandler.postDelayed(runnable, RSSI_POLL_INTERVAL_MS)
    }

    private fun stopRssiPolling() {
        rssiPollRunnable?.let { mainHandler.removeCallbacks(it) }
        rssiPollRunnable = null
    }

    private fun updateState(
        generation: Long,
        state: TransportConnectionState,
        statusMessage: String
    ) {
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
            activeRole = Role.NONE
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
}
