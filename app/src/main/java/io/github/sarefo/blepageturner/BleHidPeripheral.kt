package io.github.sarefo.blepageturner

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertisingSet
import android.bluetooth.le.AdvertisingSetCallback
import android.bluetooth.le.AdvertisingSetParameters
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelUuid
import android.util.Log
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Process-scoped BLE HID-over-GATT (HOGP, service 0x1812) Keyboard peripheral.
 *
 * Kept process-scoped so toggling the PageTurnerService / Quick Settings tile OFF
 * and back ON preserves both:
 *   1) the GATT attribute handles & reader subscription (so turning back on works
 *      instantly without forcing the e-reader to rediscover services), and
 *   2) the persistent AdvertisingSet RPA (so the reader reconnects without re-pairing).
 */
@SuppressLint("MissingPermission")
object BleHidPeripheral {
    private const val TAG = "BleHidPeripheral"

    const val KEY_RIGHT_ARROW: Byte = 0x4F
    const val KEY_LEFT_ARROW: Byte = 0x50
    const val KEY_PAGE_UP: Byte = 0x4B
    const val KEY_PAGE_DOWN: Byte = 0x4E
    const val KEY_DOWN_ARROW: Byte = 0x51
    const val KEY_UP_ARROW: Byte = 0x52

    val UUID_HID_SERVICE: UUID = UUID.fromString("00001812-0000-1000-8000-00805f9b34fb")
    val UUID_HID_INFO: UUID = UUID.fromString("00002a4a-0000-1000-8000-00805f9b34fb")
    val UUID_REPORT_MAP: UUID = UUID.fromString("00002a4b-0000-1000-8000-00805f9b34fb")
    val UUID_HID_CONTROL_POINT: UUID = UUID.fromString("00002a4c-0000-1000-8000-00805f9b34fb")
    val UUID_REPORT: UUID = UUID.fromString("00002a4d-0000-1000-8000-00805f9b34fb")
    val UUID_PROTOCOL_MODE: UUID = UUID.fromString("00002a4e-0000-1000-8000-00805f9b34fb")
    val UUID_BOOT_KEYBOARD_INPUT: UUID = UUID.fromString("00002a22-0000-1000-8000-00805f9b34fb")

    val UUID_CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    val UUID_REPORT_REFERENCE: UUID = UUID.fromString("00002908-0000-1000-8000-00805f9b34fb")

    // HID 1.11, country 0, NormallyConnectable (0x02)
    private val HID_INFO_VALUE = byteArrayOf(0x11, 0x01, 0x00, 0x02)

    // Report ID = 1, Report Type = 1 (Input)
    private val REPORT_REF_INPUT_1 = byteArrayOf(0x01, 0x01)

    // Standard 8-byte Keyboard HID Report Descriptor (Report ID 1: [mod][reserved][k0..k5]).
    private val REPORT_MAP_VALUE = byteArrayOf(
        0x05, 0x01,             // Usage Page (Generic Desktop)
        0x09, 0x06,             // Usage (Keyboard)
        0xA1.toByte(), 0x01,    // Collection (Application)
        0x85.toByte(), 0x01,    //   Report ID (1)
        0x05, 0x07,             //   Usage Page (Keyboard/Keypad)
        0x19, 0xE0.toByte(),    //   Usage Minimum (224)
        0x29, 0xE7.toByte(),    //   Usage Maximum (231)
        0x15, 0x00,             //   Logical Minimum (0)
        0x25, 0x01,             //   Logical Maximum (1)
        0x75, 0x01,             //   Report Size (1)
        0x95.toByte(), 0x08,    //   Report Count (8)
        0x81.toByte(), 0x02,    //   Input (Data, Variable, Absolute) - Modifier byte
        0x95.toByte(), 0x01,    //   Report Count (1)
        0x75, 0x08,             //   Report Size (8)
        0x81.toByte(), 0x01,    //   Input (Constant) - Reserved byte
        0x95.toByte(), 0x06,    //   Report Count (6)
        0x75, 0x08,             //   Report Size (8)
        0x15, 0x00,             //   Logical Minimum (0)
        0x25, 0x65,             //   Logical Maximum (101)
        0x05, 0x07,             //   Usage Page (Keyboard/Keypad)
        0x19, 0x00,             //   Usage Minimum (0)
        0x29, 0x65,             //   Usage Maximum (101)
        0x81.toByte(), 0x00,    //   Input (Data, Array) - 6 key slots
        0xC0.toByte(),          // End Collection
    )

    private val EMPTY_REPORT = ByteArray(8)
    private const val KEY_HOLD_MS = 45L
    private const val TX_BUSY_RETRY_MS = 25L

    private var appContext: Context? = null
    private var btManager: BluetoothManager? = null
    private var adapter: BluetoothAdapter? = null
    private var advertiser: BluetoothLeAdvertiser? = null
    private var advertisingSet: AdvertisingSet? = null
    private var gattServer: BluetoothGattServer? = null
    private var serviceReady = false
    private var btStateReceiverRegistered = false

    private val subscribedReportDevices = ConcurrentHashMap.newKeySet<String>()
    private val subscribedBootDevices = ConcurrentHashMap.newKeySet<String>()

    private var reportChar: BluetoothGattCharacteristic? = null
    private var bootReportChar: BluetoothGattCharacteristic? = null

    @Volatile
    private var protocolMode: Byte = 1 // 1 = Report Protocol, 0 = Boot Protocol

    @Volatile
    private var connectedDevice: BluetoothDevice? = null

    @Volatile
    private var reportSubscribed = false

    @Volatile
    private var bootSubscribed = false

    @Volatile
    private var lastReport = EMPTY_REPORT.copyOf()

    @Volatile
    private var isAdvertising = false

    @Volatile
    private var active = false

    @Volatile
    private var onStateChanged: ((TurnerState.BlePhase, String, String) -> Unit)? = null

    private val txThread = HandlerThread("BleHidTx").apply { start() }
    private val txHandler = Handler(txThread.looper)

    fun advertisedName(ctx: Context? = appContext): String {
        val mgr = btManager ?: (ctx?.applicationContext?.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)
        return mgr?.adapter?.name ?: Build.MODEL
    }

    @Synchronized
    fun activate(
        context: Context,
        listener: (TurnerState.BlePhase, String, String) -> Unit,
    ): Boolean {
        val appCtx = context.applicationContext
        appContext = appCtx
        onStateChanged = listener

        val mgr = appCtx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        btManager = mgr
        val btAdapter = mgr.adapter
        adapter = btAdapter

        if (btAdapter == null || !btAdapter.isEnabled) {
            teardownAll()
            emitState(TurnerState.BlePhase.ERROR, "Bluetooth is off", "")
            TurnerState.log("Bluetooth adapter disabled")
            return false
        }

        val adv = btAdapter.bluetoothLeAdvertiser
        if (adv == null) {
            emitState(TurnerState.BlePhase.ERROR, "BLE advertising unsupported", "")
            TurnerState.log("BLE peripheral advertising not supported")
            return false
        }
        advertiser = adv
        active = true
        ensureBtStateReceiverRegistered(appCtx)

        if (gattServer != null && serviceReady) {
            val dev = connectedDevice
            val stillConnected = dev != null &&
                try {
                    mgr.getConnectionState(dev, BluetoothProfile.GATT_SERVER) == BluetoothProfile.STATE_CONNECTED
                } catch (_: Exception) {
                    false
                }
            if (dev != null && stillConnected) {
                val label = dev.name?.takeIf { it.isNotBlank() } ?: dev.address
                reportSubscribed = subscribedReportDevices.contains(dev.address)
                bootSubscribed = subscribedBootDevices.contains(dev.address)
                if (reportSubscribed || bootSubscribed) {
                    Log.i(TAG, "Re-activated with existing reader link ($label)")
                    TurnerState.log("Resumed — $label still connected")
                    emitState(TurnerState.BlePhase.READY, "Ready — use Volume buttons", label)
                } else {
                    emitState(TurnerState.BlePhase.CONNECTED, "Connected — awaiting HID subscribe", label)
                    ensureAdvertisingStarted()
                }
            } else {
                if (dev != null) {
                    subscribedReportDevices.remove(dev.address)
                    subscribedBootDevices.remove(dev.address)
                }
                connectedDevice = null
                reportSubscribed = false
                bootSubscribed = false
                ensureAdvertisingStarted()
            }
            return true
        }

        val server = mgr.openGattServer(appCtx, gattCallback)
        if (server == null) {
            active = false
            emitState(TurnerState.BlePhase.ERROR, "Failed to open GATT server", "")
            TurnerState.log("openGattServer returned null")
            return false
        }
        gattServer = server
        serviceReady = false
        registerHidService(server)
        return true
    }

    @Synchronized
    fun deactivate() {
        active = false
        onStateChanged = null
        txHandler.removeCallbacksAndMessages(null)
        pauseAdvertising()
    }

    @Synchronized
    private fun ensureBtStateReceiverRegistered(appCtx: Context) {
        if (btStateReceiverRegistered) return
        val filter = IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appCtx.registerReceiver(btStateReceiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                appCtx.registerReceiver(btStateReceiver, filter)
            }
            btStateReceiverRegistered = true
        } catch (e: Exception) {
            Log.w(TAG, "Failed to register Bluetooth state receiver", e)
        }
    }

    private val btStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != BluetoothAdapter.ACTION_STATE_CHANGED) return
            val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
            if (state == BluetoothAdapter.STATE_TURNING_OFF || state == BluetoothAdapter.STATE_OFF) {
                Log.i(TAG, "Bluetooth turning off (state=$state); tearing down GATT server and advertising set")
                val wasActive = active
                val listener = onStateChanged
                teardownAll()
                if (wasActive) {
                    TurnerState.log("Bluetooth turned off")
                    listener?.invoke(TurnerState.BlePhase.ERROR, "Bluetooth is off", "")
                }
            }
        }
    }

    @Synchronized
    private fun teardownAll() {
        active = false
        serviceReady = false
        txHandler.removeCallbacksAndMessages(null)
        teardownAdvertisingSet()
        try {
            gattServer?.clearServices()
            gattServer?.close()
        } catch (e: Exception) {
            Log.w(TAG, "Error closing GATT server", e)
        }
        gattServer = null
        connectedDevice = null
        reportSubscribed = false
        bootSubscribed = false
        subscribedReportDevices.clear()
        subscribedBootDevices.clear()
    }

    private fun emitState(phase: TurnerState.BlePhase, statusText: String, peerInfo: String) {
        if (!active && phase != TurnerState.BlePhase.STOPPED) return
        onStateChanged?.invoke(phase, statusText, peerInfo)
    }

    fun sendKeyTap(usage: Byte, label: String): Boolean {
        if (!active) return false
        val dev = connectedDevice ?: return false
        val server = gattServer ?: return false
        val targetChar = when {
            protocolMode.toInt() == 0 && bootSubscribed -> bootReportChar
            reportSubscribed -> reportChar
            bootSubscribed -> bootReportChar
            else -> null
        } ?: return false

        txHandler.post {
            val press = byteArrayOf(0x00, 0x00, usage, 0x00, 0x00, 0x00, 0x00, 0x00)
            lastReport = press
            sendWithBusyRetry(server, dev, targetChar, press, "press $label (0x${"%02X".format(usage)})") {
                txHandler.postDelayed({
                    val curDev = connectedDevice ?: return@postDelayed
                    val curServer = gattServer ?: return@postDelayed
                    lastReport = EMPTY_REPORT
                    sendWithBusyRetry(curServer, curDev, targetChar, EMPTY_REPORT, "release $label")
                }, KEY_HOLD_MS)
            }
        }
        return true
    }

    private fun sendWithBusyRetry(
        server: BluetoothGattServer,
        device: BluetoothDevice,
        characteristic: BluetoothGattCharacteristic,
        payload: ByteArray,
        desc: String,
        onSent: (() -> Unit)? = null,
    ) {
        val status = notifyReport(server, device, characteristic, payload)
        Log.i(TAG, "TX $desc: status=$status")
        if (status == BluetoothGatt.GATT_SUCCESS) {
            onSent?.invoke()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            status == BluetoothStatusCodes.ERROR_GATT_WRITE_REQUEST_BUSY
        ) {
            txHandler.postDelayed({
                val curDev = connectedDevice ?: return@postDelayed
                val curServer = gattServer ?: return@postDelayed
                val retryStatus = notifyReport(curServer, curDev, characteristic, payload)
                Log.i(TAG, "TX retry $desc: status=$retryStatus")
                if (retryStatus == BluetoothGatt.GATT_SUCCESS) {
                    onSent?.invoke()
                }
            }, TX_BUSY_RETRY_MS)
        }
    }

    @Suppress("DEPRECATION")
    private fun notifyReport(
        server: BluetoothGattServer,
        device: BluetoothDevice,
        characteristic: BluetoothGattCharacteristic,
        payload: ByteArray,
    ): Int {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                server.notifyCharacteristicChanged(device, characteristic, false, payload)
            } else {
                characteristic.value = payload
                if (server.notifyCharacteristicChanged(device, characteristic, false)) {
                    BluetoothGatt.GATT_SUCCESS
                } else {
                    BluetoothGatt.GATT_FAILURE
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "notifyCharacteristicChanged failed", e)
            BluetoothGatt.GATT_FAILURE
        }
    }

    private fun registerHidService(server: BluetoothGattServer) {
        val service = BluetoothGattService(UUID_HID_SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY)

        val hidInfo = BluetoothGattCharacteristic(
            UUID_HID_INFO,
            BluetoothGattCharacteristic.PROPERTY_READ,
            BluetoothGattCharacteristic.PERMISSION_READ,
        )

        val reportMap = BluetoothGattCharacteristic(
            UUID_REPORT_MAP,
            BluetoothGattCharacteristic.PROPERTY_READ,
            BluetoothGattCharacteristic.PERMISSION_READ,
        )

        val controlPoint = BluetoothGattCharacteristic(
            UUID_HID_CONTROL_POINT,
            BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
            BluetoothGattCharacteristic.PERMISSION_WRITE,
        )

        val protoMode = BluetoothGattCharacteristic(
            UUID_PROTOCOL_MODE,
            BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
            BluetoothGattCharacteristic.PERMISSION_READ or BluetoothGattCharacteristic.PERMISSION_WRITE,
        )

        val report = BluetoothGattCharacteristic(
            UUID_REPORT,
            BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_READ,
        )
        report.addDescriptor(
            BluetoothGattDescriptor(
                UUID_CCCD,
                BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE,
            ),
        )
        report.addDescriptor(
            BluetoothGattDescriptor(
                UUID_REPORT_REFERENCE,
                BluetoothGattDescriptor.PERMISSION_READ,
            ),
        )
        reportChar = report

        val bootReport = BluetoothGattCharacteristic(
            UUID_BOOT_KEYBOARD_INPUT,
            BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_READ,
        )
        bootReport.addDescriptor(
            BluetoothGattDescriptor(
                UUID_CCCD,
                BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE,
            ),
        )
        bootReportChar = bootReport

        service.addCharacteristic(hidInfo)
        service.addCharacteristic(reportMap)
        service.addCharacteristic(controlPoint)
        service.addCharacteristic(protoMode)
        service.addCharacteristic(report)
        service.addCharacteristic(bootReport)

        server.addService(service)
    }

    private fun ensureAdvertisingStarted() {
        if (!active || connectedDevice != null) return
        val existing = advertisingSet
        if (existing != null) {
            if (!isAdvertising) {
                try {
                    existing.enableAdvertising(true, 0, 0)
                    isAdvertising = true
                    val name = advertisedName()
                    Log.i(TAG, "Re-enabled persistent AdvertisingSet as '$name'")
                    TurnerState.log("Re-advertising (same address) as \"$name\"")
                    emitState(TurnerState.BlePhase.ADVERTISING, "Waiting for reader…", "")
                } catch (e: Exception) {
                    Log.e(TAG, "enableAdvertising(true) failed; recreating set", e)
                    teardownAdvertisingSet()
                    createAdvertisingSet()
                }
            } else {
                emitState(TurnerState.BlePhase.ADVERTISING, "Waiting for reader…", "")
            }
            return
        }
        createAdvertisingSet()
    }

    private fun pauseAdvertising() {
        if (!isAdvertising) return
        isAdvertising = false
        try {
            advertisingSet?.enableAdvertising(false, 0, 0)
        } catch (_: Exception) {
        }
    }

    private fun createAdvertisingSet() {
        val adv = advertiser ?: return

        val params = AdvertisingSetParameters.Builder()
            .setLegacyMode(true)
            .setConnectable(true)
            .setScannable(true)
            .setInterval(AdvertisingSetParameters.INTERVAL_LOW)
            .setTxPowerLevel(AdvertisingSetParameters.TX_POWER_HIGH)
            .build()

        val advData = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .setIncludeTxPowerLevel(false)
            .addServiceUuid(ParcelUuid(UUID_HID_SERVICE))
            .build()

        val scanResp = AdvertiseData.Builder()
            .setIncludeDeviceName(true)
            .build()

        try {
            adv.startAdvertisingSet(params, advData, scanResp, null, null, advertisingSetCallback)
        } catch (e: Exception) {
            Log.e(TAG, "startAdvertisingSet failed", e)
            emitState(TurnerState.BlePhase.ERROR, "Advertise failed: ${e.message}", "")
        }
    }

    private fun teardownAdvertisingSet() {
        isAdvertising = false
        advertisingSet = null
        try {
            advertiser?.stopAdvertisingSet(advertisingSetCallback)
        } catch (_: Exception) {
        }
    }

    private val advertisingSetCallback = object : AdvertisingSetCallback() {
        override fun onAdvertisingSetStarted(set: AdvertisingSet?, txPower: Int, status: Int) {
            if (status == ADVERTISE_SUCCESS && set != null) {
                advertisingSet = set
                isAdvertising = true
                val name = advertisedName()
                Log.i(TAG, "AdvertisingSet started (HID 0x1812) as '$name' txPower=$txPower")
                TurnerState.log("Advertising HID as \"$name\"")
                if (!active || connectedDevice != null) {
                    pauseAdvertising()
                } else {
                    emitState(
                        TurnerState.BlePhase.ADVERTISING,
                        "Advertising as \"$name\" — pair on reader",
                        "",
                    )
                }
            } else {
                isAdvertising = false
                Log.e(TAG, "AdvertisingSet start failed: status=$status")
                TurnerState.log("BLE advertise failed (status $status)")
                emitState(TurnerState.BlePhase.ERROR, "BLE advertise failed (status $status)", "")
            }
        }

        override fun onAdvertisingEnabled(set: AdvertisingSet?, enable: Boolean, status: Int) {
            Log.i(TAG, "onAdvertisingEnabled(enable=$enable, status=$status)")
            if (status != ADVERTISE_SUCCESS && enable && active && connectedDevice == null) {
                isAdvertising = false
                teardownAdvertisingSet()
                createAdvertisingSet()
            }
        }

        override fun onAdvertisingSetStopped(set: AdvertisingSet?) {
            isAdvertising = false
            if (advertisingSet === set) advertisingSet = null
        }
    }

    private val gattCallback = object : BluetoothGattServerCallback() {
        override fun onServiceAdded(status: Int, service: BluetoothGattService?) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                serviceReady = true
                Log.i(TAG, "HID service 0x1812 added")
                if (connectedDevice == null) {
                    ensureAdvertisingStarted()
                }
            } else {
                Log.e(TAG, "onServiceAdded failed: $status")
                emitState(TurnerState.BlePhase.ERROR, "GATT addService failed ($status)", "")
            }
        }

        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            val label = device.name?.takeIf { it.isNotBlank() } ?: device.address
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    // Android notifies BluetoothGattServerCallback for EVERY BLE link on the
                    // phone (watches, earbuds, trackers, etc.). Never overwrite connectedDevice
                    // or pause HID advertising until a peer actually subscribes to our HID CCCD.
                    Log.d(TAG, "GATT link up: $label (${device.address})")
                }

                BluetoothProfile.STATE_DISCONNECTED -> {
                    subscribedReportDevices.remove(device.address)
                    subscribedBootDevices.remove(device.address)
                    if (connectedDevice?.address == device.address) {
                        Log.i(TAG, "Reader disconnected: $label (status=$status)")
                        connectedDevice = null
                        reportSubscribed = false
                        bootSubscribed = false
                        TurnerState.log("Disconnected: $label")
                        if (active) {
                            ensureAdvertisingStarted()
                        }
                    } else {
                        Log.d(TAG, "Ignoring non-reader GATT disconnect: $label (status=$status)")
                    }
                }
            }
        }

        override fun onCharacteristicReadRequest(
            device: BluetoothDevice,
            requestId: Int,
            offset: Int,
            characteristic: BluetoothGattCharacteristic,
        ) {
            val fullValue = when (characteristic.uuid) {
                UUID_HID_INFO -> HID_INFO_VALUE
                UUID_REPORT_MAP -> REPORT_MAP_VALUE
                UUID_PROTOCOL_MODE -> byteArrayOf(protocolMode)
                UUID_REPORT, UUID_BOOT_KEYBOARD_INPUT -> lastReport
                else -> {
                    gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_READ_NOT_PERMITTED, offset, null)
                    return
                }
            }
            val slice = when {
                offset < 0 || offset > fullValue.size -> {
                    gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_INVALID_OFFSET, offset, null)
                    return
                }
                offset == fullValue.size -> ByteArray(0)
                else -> fullValue.copyOfRange(offset, fullValue.size)
            }
            gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, slice)
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray?,
        ) {
            when (characteristic.uuid) {
                UUID_PROTOCOL_MODE -> {
                    if (value != null && value.isNotEmpty()) {
                        protocolMode = value[0]
                        TurnerState.log("Protocol mode = ${if (protocolMode.toInt() == 1) "Report" else "Boot"}")
                    }
                }
                UUID_HID_CONTROL_POINT -> {
                    // Suspend / Exit Suspend
                }
            }
            if (responseNeeded) {
                gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value)
            }
        }

        override fun onDescriptorReadRequest(
            device: BluetoothDevice,
            requestId: Int,
            offset: Int,
            descriptor: BluetoothGattDescriptor,
        ) {
            val fullValue = when (descriptor.uuid) {
                UUID_REPORT_REFERENCE -> REPORT_REF_INPUT_1
                UUID_CCCD -> {
                    val sub = when (descriptor.characteristic?.uuid) {
                        UUID_REPORT -> subscribedReportDevices.contains(device.address)
                        UUID_BOOT_KEYBOARD_INPUT -> subscribedBootDevices.contains(device.address)
                        else -> false
                    }
                    if (sub) BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    else BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
                }
                else -> {
                    gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_READ_NOT_PERMITTED, offset, null)
                    return
                }
            }
            val slice = if (offset in 0..fullValue.size) fullValue.copyOfRange(offset, fullValue.size) else ByteArray(0)
            gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, slice)
        }

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            descriptor: BluetoothGattDescriptor,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray?,
        ) {
            if (descriptor.uuid == UUID_CCCD && value != null && value.size >= 2) {
                val enabled = value[0].toInt() and 0x01 != 0
                when (descriptor.characteristic?.uuid) {
                    UUID_REPORT -> {
                        if (enabled) subscribedReportDevices.add(device.address)
                        else subscribedReportDevices.remove(device.address)
                    }
                    UUID_BOOT_KEYBOARD_INPUT -> {
                        if (enabled) subscribedBootDevices.add(device.address)
                        else subscribedBootDevices.remove(device.address)
                    }
                }
                val label = device.name?.takeIf { it.isNotBlank() } ?: device.address
                val peerReportSub = subscribedReportDevices.contains(device.address)
                val peerBootSub = subscribedBootDevices.contains(device.address)
                if (peerReportSub || peerBootSub) {
                    connectedDevice = device
                    reportSubscribed = peerReportSub
                    bootSubscribed = peerBootSub
                    pauseAdvertising()
                    Log.i(TAG, "Reader ready: $label (${device.address})")
                    TurnerState.log("Reader ready: $label (HID subscribed)")
                    emitState(TurnerState.BlePhase.READY, "Ready — use Volume buttons", label)
                } else if (connectedDevice?.address == device.address) {
                    reportSubscribed = false
                    bootSubscribed = false
                    emitState(TurnerState.BlePhase.CONNECTED, "Connected (not subscribed)", label)
                }
            }
            if (responseNeeded) {
                gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value)
            }
        }
    }
}
