package com.itantra.transceiver

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.itantra.transceiver.ui.theme.ITantraTheme
import com.itantra.transceiver.voice.VoiceController
import com.itantra.transceiver.voice.VoiceProtocol
import com.itantra.transceiver.voice.VoiceScreen
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executors

private enum class PendingBluetoothAction {
    REFRESH_OR_SCAN,
    START_SERVER,
    CONNECT_SELECTED
}

private data class ChatMessage(
    val isOutgoing: Boolean,
    val text: String
)

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            ITantraTheme {
                BluetoothScreen()
            }
        }
    }
}

private fun requiredBluetoothPermissions(): Array<String> {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        arrayOf(
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_ADVERTISE,
            Manifest.permission.POST_NOTIFICATIONS
        )
    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        arrayOf(
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_ADVERTISE
        )
    } else {
        arrayOf(
            Manifest.permission.BLUETOOTH,
            Manifest.permission.BLUETOOTH_ADMIN,
            Manifest.permission.ACCESS_FINE_LOCATION
        )
    }
}

@SuppressLint("MissingPermission")
@Composable
fun BluetoothScreen() {
    val context = LocalContext.current
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val exportExecutor = remember { Executors.newSingleThreadExecutor() }

    val rfcommManager = remember { BluetoothManager(context) }
    val bleManager = remember { BleManager(context) }
    val batteryMonitor = remember { BatteryMonitor(context) }
    val voiceController = remember { VoiceController(context.applicationContext) }

    var transportMode by rememberSaveable { mutableStateOf(TransportMode.RFCOMM) }
    val activeTransport: BluetoothTransport =
        if (transportMode == TransportMode.RFCOMM) rfcommManager else bleManager

    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var testLabSnapshot by remember { mutableStateOf(TestLabSnapshot()) }
    var currentBattery by remember { mutableStateOf(batteryMonitor.sample()) }
    var exportFeedback by remember { mutableStateOf<String?>(null) }
    var voiceExportFeedback by remember { mutableStateOf<String?>(null) }

    val testLabController = remember(rfcommManager, bleManager, batteryMonitor) {
        TestLabController(
            transport = object : TestLabController.Transport {
                override fun getTransportMode(): TransportMode = transportMode

                override fun isConnected(): Boolean {
                    val current = if (transportMode == TransportMode.RFCOMM) rfcommManager else bleManager
                    return current.getConnectionState() == TransportConnectionState.CONNECTED
                }

                override fun getLocalDeviceName(): String {
                    val current = if (transportMode == TransportMode.RFCOMM) rfcommManager else bleManager
                    return current.getLocalDeviceName()
                }

                override fun getRemoteDeviceName(): String {
                    val current = if (transportMode == TransportMode.RFCOMM) rfcommManager else bleManager
                    return current.getConnectedPeerName() ?: "Unknown"
                }

                override fun getNegotiatedMtu(): Int? {
                    val current = if (transportMode == TransportMode.RFCOMM) rfcommManager else bleManager
                    return current.getNegotiatedMtu()
                }

                override fun getLastRssiDbm(): Int? {
                    val current = if (transportMode == TransportMode.RFCOMM) rfcommManager else bleManager
                    return current.getLastRssiDbm()
                }

                override fun sendProtocolLineSync(wireLine: String): Boolean {
                    val current = if (transportMode == TransportMode.RFCOMM) rfcommManager else bleManager
                    return current.sendProtocolLineSync(wireLine)
                }
            },
            nanoTimeProvider = SystemClock::elapsedRealtimeNanos,
            dispatchToUi = { block -> mainHandler.post(block) },
            onSnapshotChanged = { snapshot ->
                testLabSnapshot = snapshot
                snapshot.batteryAfter?.let { currentBattery = it }
                    ?: snapshot.batteryBefore?.let { currentBattery = it }
            },
            batterySampler = { batteryMonitor.sample() },
            deviceInfoProvider = {
                val model = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
                val androidVer = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
                Pair(model, androidVer)
            },
            timestampProvider = {
                val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
                fmt.timeZone = TimeZone.getTimeZone("UTC")
                fmt.format(Date())
            }
        )
    }

    val createCsvLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/csv")
    ) { uri ->
        if (uri == null) {
            exportFeedback = "CSV export cancelled"
            return@rememberLauncherForActivityResult
        }
        val csvContent = testLabController.buildCsvExport()
        exportFeedback = "Exporting CSV..."
        exportExecutor.execute {
            val resultMessage = try {
                val stream = context.contentResolver.openOutputStream(uri)
                    ?: throw IllegalStateException("Unable to open output stream")
                stream.use { out ->
                    out.write(csvContent.toByteArray(StandardCharsets.UTF_8))
                    out.flush()
                }
                "CSV exported successfully"
            } catch (e: Exception) {
                "CSV export failed: ${e.message ?: "unknown error"}"
            }
            mainHandler.post { exportFeedback = resultMessage }
        }
    }

    val createVoiceCsvLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/csv")
    ) { uri ->
        if (uri == null) {
            voiceExportFeedback = "Voice CSV export cancelled"
            return@rememberLauncherForActivityResult
        }
        val csvContent = voiceController.buildBenchmarkCsv()
        voiceExportFeedback = "Exporting Voice CSV..."
        exportExecutor.execute {
            val resultMessage = try {
                val stream = context.contentResolver.openOutputStream(uri)
                    ?: throw IllegalStateException("Unable to open output stream")
                stream.use { out ->
                    out.write(csvContent.toByteArray(StandardCharsets.UTF_8))
                    out.flush()
                }
                "Voice CSV exported (${voiceController.benchmarkCount} rows)"
            } catch (e: Exception) {
                "Voice CSV export failed: ${e.message ?: "unknown error"}"
            }
            mainHandler.post { voiceExportFeedback = resultMessage }
        }
    }

    fun hasPermissionsFor(mode: TransportMode): Boolean {
        return when (mode) {
            TransportMode.RFCOMM -> {
                rfcommManager.hasConnectPermission() && rfcommManager.hasScanPermission()
            }
            TransportMode.BLE -> {
                bleManager.hasConnectPermissions() &&
                    bleManager.hasScanPermissions() &&
                    bleManager.hasAdvertisePermissions()
            }
        }
    }

    var permissionGranted by remember { mutableStateOf(hasPermissionsFor(transportMode)) }
    var bluetoothEnabled by remember { mutableStateOf(activeTransport.isEnabled()) }

    // RFCOMM device state
    var pairedDevices by remember { mutableStateOf<List<BluetoothDevice>>(emptyList()) }
    var selectedRfcommDevice by remember { mutableStateOf<BluetoothDevice?>(null) }
    var lastRfcommDevice by remember { mutableStateOf<BluetoothDevice?>(null) }

    // BLE device state
    var bleDevices by remember { mutableStateOf<List<BleDiscoveredDevice>>(emptyList()) }
    var selectedBleDevice by remember { mutableStateOf<BluetoothDevice?>(null) }
    var lastBleDevice by remember { mutableStateOf<BluetoothDevice?>(null) }
    var isBleScanning by remember { mutableStateOf(false) }

    var connectionState by remember { mutableStateOf(TransportConnectionState.DISCONNECTED) }
    var status by remember {
        mutableStateOf(
            if (activeTransport.isSupported()) "Disconnected"
            else "Bluetooth is not supported on this device"
        )
    }
    var message by remember { mutableStateOf("") }
    val messages = remember { mutableStateListOf<ChatMessage>() }
    val messageListState = rememberLazyListState()
    var pendingAction by remember { mutableStateOf<PendingBluetoothAction?>(null) }

    fun refreshPairedDevices() {
        bluetoothEnabled = rfcommManager.isEnabled()
        if (!bluetoothEnabled) {
            pairedDevices = emptyList()
            status = "Bluetooth is turned off"
            return
        }
        rfcommManager.loadPairedDevices { devices ->
            pairedDevices = devices
            if (selectedRfcommDevice != null && devices.none { it.address == selectedRfcommDevice?.address }) {
                selectedRfcommDevice = null
            }
        }
    }

    fun startBleScan() {
        bluetoothEnabled = bleManager.isEnabled()
        if (!bluetoothEnabled) {
            bleDevices = emptyList()
            status = "Bluetooth is turned off"
            return
        }
        status = "Scanning for BLE devices..."
        bleManager.startScan(
            onDevicesUpdated = { devices ->
                bleDevices = devices
            },
            onScanningChanged = { scanning ->
                isBleScanning = scanning
                if (!scanning && connectionState == TransportConnectionState.DISCONNECTED) {
                    status = if (bleDevices.isEmpty()) {
                        "No BLE peers found"
                    } else {
                        "Found ${bleDevices.size} BLE peer(s)"
                    }
                }
            }
        )
    }

    fun executeAction(action: PendingBluetoothAction) {
        bluetoothEnabled = activeTransport.isEnabled()
        if (!bluetoothEnabled) {
            status = "Turn on Bluetooth to continue"
            return
        }
        when (action) {
            PendingBluetoothAction.REFRESH_OR_SCAN -> {
                if (transportMode == TransportMode.RFCOMM) {
                    refreshPairedDevices()
                } else {
                    startBleScan()
                }
            }
            PendingBluetoothAction.START_SERVER -> {
                if (transportMode == TransportMode.RFCOMM) {
                    refreshPairedDevices()
                    rfcommManager.startServer()
                } else {
                    bleManager.startServer()
                }
            }
            PendingBluetoothAction.CONNECT_SELECTED -> {
                if (transportMode == TransportMode.RFCOMM) {
                    val device = selectedRfcommDevice ?: lastRfcommDevice
                    if (device == null) {
                        status = "Select a paired device first"
                    } else {
                        lastRfcommDevice = device
                        testLabController.recordConnectionAttempt()
                        rfcommManager.connectToDevice(device)
                    }
                } else {
                    val device = selectedBleDevice ?: lastBleDevice
                    if (device == null) {
                        status = "Scan and select a BLE device first"
                    } else {
                        lastBleDevice = device
                        testLabController.recordConnectionAttempt()
                        bleManager.connectToDevice(device)
                    }
                }
            }
        }
    }

    val enableBluetoothLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        bluetoothEnabled = activeTransport.isEnabled()
        if (bluetoothEnabled) {
            val action = pendingAction
            pendingAction = null
            if (action != null) {
                executeAction(action)
            } else if (transportMode == TransportMode.RFCOMM) {
                refreshPairedDevices()
                status = "Bluetooth enabled"
            } else {
                status = "Bluetooth enabled"
            }
        } else {
            pendingAction = null
            status = "Bluetooth is turned off"
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        val granted = hasPermissionsFor(transportMode)
        permissionGranted = granted

        if (granted) {
            val action = pendingAction
            if (!activeTransport.isEnabled()) {
                status = "Turn on Bluetooth to continue"
                enableBluetoothLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            } else {
                pendingAction = null
                if (action != null) {
                    executeAction(action)
                } else if (transportMode == TransportMode.RFCOMM) {
                    refreshPairedDevices()
                }
            }
        } else {
            pendingAction = null
            status = if (transportMode == TransportMode.BLE && Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                "Bluetooth and Location permissions are required for BLE"
            } else {
                "Bluetooth permission denied"
            }
        }
    }

    fun runWithPermissions(action: PendingBluetoothAction) {
        val granted = hasPermissionsFor(transportMode)
        permissionGranted = granted

        if (!granted) {
            pendingAction = action
            permissionLauncher.launch(requiredBluetoothPermissions())
            return
        }

        if (!activeTransport.isEnabled()) {
            pendingAction = action
            enableBluetoothLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            return
        }

        executeAction(action)
    }

    fun switchTransportMode(newMode: TransportMode) {
        if (newMode == transportMode || testLabSnapshot.isRunning) return
        rfcommManager.disconnect()
        bleManager.disconnect()
        isBleScanning = false
        connectionState = TransportConnectionState.DISCONNECTED
        transportMode = newMode
        permissionGranted = hasPermissionsFor(newMode)
        bluetoothEnabled = (if (newMode == TransportMode.RFCOMM) rfcommManager else bleManager).isEnabled()
        status = if (newMode == TransportMode.BLE && !bleManager.isSupported()) {
            "BLE is not supported on this device"
        } else {
            "Disconnected (${newMode.displayName})"
        }
        if (newMode == TransportMode.RFCOMM && permissionGranted && bluetoothEnabled) {
            refreshPairedDevices()
        }
    }

    DisposableEffect(transportMode, rfcommManager, bleManager, testLabController) {
        val current = if (transportMode == TransportMode.RFCOMM) rfcommManager else bleManager
        voiceController.sender = { line -> current.sendMessage(line) }
        voiceController.isConnected = { current.getConnectionState() == TransportConnectionState.CONNECTED }
        voiceController.localDeviceName = { current.getLocalDeviceName() }
        voiceController.transportLabel = { transportMode.name }
        voiceController.peerNameProvider = { current.getConnectedPeerName() ?: "" }
        voiceController.rssiProvider = { current.getLastRssiDbm() }
        current.setAckListener { ack ->
            testLabController.onAckReceived(ack)
        }
        current.setChunkAckListener { ack ->
            testLabController.onChunkAckReceived(ack)
        }
        current.setListener(object : BluetoothTransport.Listener {
            override fun onStateChanged(state: TransportConnectionState, statusMessage: String) {
                val previous = connectionState
                connectionState = state
                status = statusMessage
                if (state == TransportConnectionState.CONNECTED && previous != TransportConnectionState.CONNECTED) {
                    testLabController.recordSuccessfulConnection()
                } else if (state != TransportConnectionState.CONNECTED) {
                    testLabController.onConnectionLost()
                }
                if (state == TransportConnectionState.CONNECTED || state == TransportConnectionState.LISTENING) {
                    KeepAliveService.startOrUpdate(context.applicationContext, statusMessage)
                } else if (state == TransportConnectionState.DISCONNECTED) {
                    KeepAliveService.stop(context.applicationContext)
                }
            }

            override fun onMessageReceived(message: String) {
                // Voice Bridge messages are spoken aloud instead of shown in the chat list.
                if (voiceController.onIncoming(message)) return
                messages.add(ChatMessage(isOutgoing = false, text = message))
            }

            override fun onMessageSent(message: String) {
                if (VoiceProtocol.isVoiceLine(message)) return
                messages.add(ChatMessage(isOutgoing = true, text = message))
            }

            override fun onError(message: String) {
                status = message
            }
        })

        onDispose {
            current.setAckListener(null)
            current.setChunkAckListener(null)
            current.setListener(null)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            KeepAliveService.stop(context.applicationContext)
            testLabController.shutdown()
            voiceController.shutdown()
            rfcommManager.shutdown()
            bleManager.shutdown()
            exportExecutor.shutdown()
        }
    }

    LaunchedEffect(Unit) {
        currentBattery = batteryMonitor.sample()
        if (hasPermissionsFor(transportMode)) {
            if (transportMode == TransportMode.RFCOMM) {
                refreshPairedDevices()
            }
        } else {
            pendingAction = if (transportMode == TransportMode.RFCOMM) {
                PendingBluetoothAction.REFRESH_OR_SCAN
            } else {
                null
            }
            permissionLauncher.launch(requiredBluetoothPermissions())
        }
    }

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            messageListState.animateScrollToItem(messages.lastIndex)
        }
    }

    Scaffold { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            PrimaryTabRow(selectedTabIndex = selectedTab) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    text = { Text("Transceiver") }
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = {
                        currentBattery = batteryMonitor.sample()
                        selectedTab = 1
                    },
                    text = { Text("Bluetooth Test Lab") }
                )
                Tab(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    text = { Text("Voice") }
                )
            }

            if (selectedTab == 0) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp)
                ) {
                    Text(
                        text = "iTANTRA",
                        style = MaterialTheme.typography.headlineLarge
                    )

                    Text("Offline Semantic Transceiver")

                    Spacer(modifier = Modifier.height(8.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterChip(
                            selected = transportMode == TransportMode.RFCOMM,
                            onClick = { switchTransportMode(TransportMode.RFCOMM) },
                            enabled = !testLabSnapshot.isRunning,
                            label = { Text("Classic RFCOMM") }
                        )
                        FilterChip(
                            selected = transportMode == TransportMode.BLE,
                            onClick = { switchTransportMode(TransportMode.BLE) },
                            enabled = !testLabSnapshot.isRunning,
                            label = { Text("BLE") }
                        )
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    Text("Bluetooth (${transportMode.displayName}): $status")

                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { runWithPermissions(PendingBluetoothAction.START_SERVER) },
                            enabled = connectionState != TransportConnectionState.LISTENING,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                if (transportMode == TransportMode.RFCOMM) {
                                    "START RECEIVER"
                                } else {
                                    "START BLE SERVER"
                                }
                            )
                        }

                        OutlinedButton(
                            onClick = { activeTransport.disconnect() },
                            enabled = connectionState != TransportConnectionState.DISCONNECTED,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("DISCONNECT")
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    if (transportMode == TransportMode.RFCOMM) {
                        Button(
                            onClick = { runWithPermissions(PendingBluetoothAction.REFRESH_OR_SCAN) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("REFRESH PAIRED DEVICES")
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        Text(
                            text = "Paired devices",
                            style = MaterialTheme.typography.titleMedium
                        )

                        if (pairedDevices.isEmpty()) {
                            Text(
                                text = if (!bluetoothEnabled) {
                                    "Turn on Bluetooth and tap Refresh."
                                } else {
                                    "No paired devices found. Pair phones in Android Bluetooth settings."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(vertical = 6.dp)
                            )
                        } else {
                            LazyColumn(
                                modifier = Modifier.heightIn(max = 130.dp)
                            ) {
                                items(pairedDevices, key = { it.address }) { device ->
                                    val label = rfcommManager.getDeviceLabel(device)
                                    val isSelected = selectedRfcommDevice?.address == device.address
                                    Button(
                                        onClick = { selectedRfcommDevice = device },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 2.dp)
                                    ) {
                                        Text(if (isSelected) "Selected: $label" else label)
                                    }
                                }
                            }
                        }
                    } else {
                        Button(
                            onClick = {
                                if (isBleScanning) {
                                    bleManager.stopScan()
                                } else {
                                    runWithPermissions(PendingBluetoothAction.REFRESH_OR_SCAN)
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(if (isBleScanning) "STOP BLE SCAN" else "SCAN BLE DEVICES")
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        Text(
                            text = "Discovered BLE devices",
                            style = MaterialTheme.typography.titleMedium
                        )

                        if (bleDevices.isEmpty()) {
                            Text(
                                text = if (!bluetoothEnabled) {
                                    "Turn on Bluetooth and scan for BLE peers."
                                } else if (!bleManager.isLocationEnabledForScan()) {
                                    "Enable Location services for BLE scan on Android 11 and below."
                                } else {
                                    "Tap SCAN BLE DEVICES while the other phone runs START BLE SERVER."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(vertical = 6.dp)
                            )
                        } else {
                            LazyColumn(
                                modifier = Modifier.heightIn(max = 130.dp)
                            ) {
                                items(bleDevices, key = { it.address }) { item ->
                                    val isSelected = selectedBleDevice?.address == item.address
                                    val label = "${item.name} (${item.rssi} dBm)"
                                    Button(
                                        onClick = {
                                            selectedBleDevice = item.device
                                            bleManager.setDiscoveredRssi(item.rssi)
                                        },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 2.dp)
                                    ) {
                                        Text(if (isSelected) "Selected: $label" else label)
                                    }
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    val currentSelectedDevice = if (transportMode == TransportMode.RFCOMM) {
                        selectedRfcommDevice
                    } else {
                        selectedBleDevice
                    }
                    val currentLastDevice = if (transportMode == TransportMode.RFCOMM) {
                        lastRfcommDevice
                    } else {
                        lastBleDevice
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { runWithPermissions(PendingBluetoothAction.CONNECT_SELECTED) },
                            enabled = currentSelectedDevice != null &&
                                connectionState != TransportConnectionState.CONNECTING,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("CONNECT")
                        }

                        OutlinedButton(
                            onClick = {
                                val target = currentSelectedDevice ?: currentLastDevice
                                if (target != null) {
                                    if (transportMode == TransportMode.RFCOMM) {
                                        selectedRfcommDevice = target
                                    } else {
                                        selectedBleDevice = target
                                    }
                                    runWithPermissions(PendingBluetoothAction.CONNECT_SELECTED)
                                } else {
                                    status = "No previous device to reconnect"
                                }
                            },
                            enabled = (currentSelectedDevice != null || currentLastDevice != null) &&
                                connectionState == TransportConnectionState.DISCONNECTED,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("RECONNECT")
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    OutlinedTextField(
                        value = message,
                        onValueChange = { message = it },
                        label = { Text("Message") },
                        placeholder = { Text("Type a message...") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Spacer(modifier = Modifier.height(6.dp))

                    Button(
                        onClick = {
                            val outgoing = message
                            if (outgoing.isNotBlank()) {
                                activeTransport.sendMessage(outgoing)
                                message = ""
                            }
                        },
                        enabled = connectionState == TransportConnectionState.CONNECTED && message.isNotBlank(),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("SEND")
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Text(
                        text = "Messages",
                        style = MaterialTheme.typography.titleMedium
                    )

                    LazyColumn(
                        state = messageListState,
                        modifier = Modifier.weight(1f)
                    ) {
                        items(messages) { item ->
                            val prefix = if (item.isOutgoing) "Sent" else "Received"
                            Text(
                                text = "$prefix: ${item.text}",
                                modifier = Modifier.padding(vertical = 4.dp)
                            )
                        }
                    }
                }
            } else if (selectedTab == 2) {
                VoiceScreen(
                    controller = voiceController,
                    isConnected = connectionState == TransportConnectionState.CONNECTED,
                    connectionStatus = status,
                    exportFeedback = voiceExportFeedback,
                    onExportCsv = {
                        voiceExportFeedback = null
                        val modeTag = transportMode.name.lowercase()
                        createVoiceCsvLauncher.launch(
                            "itantra_voice_${modeTag}_${System.currentTimeMillis()}.csv"
                        )
                    }
                )
            } else {
                TestLabScreen(
                    transportMode = transportMode,
                    isConnected = connectionState == TransportConnectionState.CONNECTED,
                    connectionStatus = status,
                    negotiatedMtu = activeTransport.getNegotiatedMtu(),
                    rssiDbm = activeTransport.getLastRssiDbm(),
                    currentBattery = currentBattery,
                    snapshot = testLabSnapshot,
                    exportFeedback = exportFeedback,
                    onSelectTransport = { switchTransportMode(it) },
                    onRefreshBattery = { currentBattery = batteryMonitor.sample() },
                    onUpdateMaxVerifiedDistance = { testLabController.updateMaxVerifiedDistance(it) },
                    onStartTest = { config ->
                        exportFeedback = null
                        currentBattery = batteryMonitor.sample()
                        testLabController.startTest(config)
                    },
                    onStopTest = { testLabController.stopTest() },
                    onResetResults = {
                        exportFeedback = null
                        testLabController.resetResults()
                    },
                    onExportCsv = {
                        val sessionTag = testLabSnapshot.sessionId.ifBlank { "session" }
                        val modeTag = testLabSnapshot.transportMode.name.lowercase()
                        createCsvLauncher.launch(
                            "itantra_${modeTag}_${testLabSnapshot.configuredSizeBytes}b_${sessionTag}_${System.currentTimeMillis()}.csv"
                        )
                    }
                )
            }
        }
    }
}
