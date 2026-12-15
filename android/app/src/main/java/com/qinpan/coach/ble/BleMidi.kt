package com.qinpan.coach.ble

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import java.util.UUID

data class BleDeviceItem(val name: String, val address: String, val rssi: Int)

data class MidiNoteEvent(val isOn: Boolean, val midi: Int, val velocity: Int, val timeMs: Double)

/**
 * BLE-MIDI（Roland FP-30 / FP-30X 等）连接与解析。
 * FP-30 是 BLE 外设，平板作为 central，不要先在系统蓝牙里配对。
 */
class BleMidiManager(context: Context) {
    companion object {
        val SERVICE_UUID: UUID = UUID.fromString("03B80E5A-EDE8-4B33-A751-6CE34EC4C700")
        val CHAR_UUID: UUID = UUID.fromString("7772E5DB-3868-4112-A1A9-F2669D106BF3")
        val CCC_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private const val PREFS = "ble_midi"
        private const val KEY_ADDR = "addr"
        private const val KEY_NAME = "name"
    }

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private val btManager = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val adapter: BluetoothAdapter? get() = btManager?.adapter

    private var scanner: android.bluetooth.le.BluetoothLeScanner? = null
    private var scanCallback: ScanCallback? = null
    private var scanStopRunnable: Runnable? = null
    private var gatt: BluetoothGatt? = null
    private var connected = false
    private var connecting = false
    private var connectingName: String = ""
    private val found = LinkedHashMap<String, BleDeviceItem>()

    private var runningStatus = 0
    private var lastTs13 = 0
    private var lastLocalMs = 0.0
    private var haveTs = false

    var onNote: ((MidiNoteEvent) -> Unit)? = null
    var onStatus: ((String, Int) -> Unit)? = null   // 文案, 0=灭 1=绿 2=红
    var onDevices: ((List<BleDeviceItem>) -> Unit)? = null
    var onScanning: ((Boolean) -> Unit)? = null
    var onConnectionChanged: ((Boolean, String) -> Unit)? = null
    var onMessage: ((String) -> Unit)? = null

    private fun post(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }

    fun hasPermissions(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED &&
                ContextCompat.checkSelfPermission(appContext, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        }
    }

    @SuppressLint("MissingPermission")
    fun isBluetoothOn(): Boolean {
        if (!hasPermissions()) return false
        return try { adapter?.isEnabled == true } catch (_: Exception) { false }
    }

    @SuppressLint("MissingPermission")
    fun lastDeviceName(): String? {
        if (!hasPermissions()) return prefs.getString(KEY_NAME, null)
        val addr = prefs.getString(KEY_ADDR, null) ?: return null
        return try { adapter?.getRemoteDevice(addr)?.name ?: prefs.getString(KEY_NAME, null) } catch (_: Exception) {
            prefs.getString(KEY_NAME, null)
        }
    }

    fun hasLastDevice(): Boolean = prefs.getString(KEY_ADDR, null) != null

    /* ------------------------------ 扫描 ------------------------------ */

    @SuppressLint("MissingPermission")
    fun startScan() {
        if (!hasPermissions()) {
            onStatus?.invoke("需要蓝牙权限", 2)
            return
        }
        val ad = adapter
        if (ad == null) {
            onStatus?.invoke("这台设备没有蓝牙", 2)
            return
        }
        if (!ad.isEnabled) {
            onStatus?.invoke("请先打开平板蓝牙", 2)
            return
        }
        stopScan()
        found.clear()
        onDevices?.invoke(emptyList())

        val leScanner = try { ad.bluetoothLeScanner } catch (_: Exception) { null }
        if (leScanner == null) {
            onStatus?.invoke("蓝牙未就绪，请重试", 2)
            return
        }
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) = handleResult(result)
            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                for (r in results) handleResult(r)
            }
            override fun onScanFailed(errorCode: Int) {
                post {
                    scanCallback = null
                    scanner = null
                    onScanning?.invoke(false)
                    onStatus?.invoke("蓝牙搜索失败（$errorCode）", 2)
                }
            }
        }
        scanCallback = cb
        scanner = leScanner
        try {
            leScanner.startScan(null, settings, cb)
        } catch (e: Exception) {
            onStatus?.invoke("蓝牙搜索失败", 2)
            return
        }
        onScanning?.invoke(true)
        post {
            scanStopRunnable?.let { mainHandler.removeCallbacks(it) }
            val r = Runnable { stopScan() }
            scanStopRunnable = r
            mainHandler.postDelayed(r, 12000)
        }
    }

    @SuppressLint("MissingPermission")
    private fun handleResult(result: ScanResult) {
        val device: BluetoothDevice = result.device
        val addr = try { device.address } catch (_: Exception) { return } ?: return
        val scanName = try { result.scanRecord?.deviceName } catch (_: Exception) { null }
        val name = scanName?.takeIf { it.isNotBlank() }
            ?: try { device.name } catch (_: Exception) { null }
            ?: "未命名设备"
        val hasService = try {
            result.scanRecord?.serviceUuids?.any { it.uuid == SERVICE_UUID } == true
        } catch (_: Exception) { false }
        val displayName = if (name == "未命名设备" && hasService) "BLE-MIDI 设备" else name
        val item = BleDeviceItem(displayName, addr, result.rssi)
        post {
            val old = found[addr]
            if (old == null || old.rssi != item.rssi || old.name != item.name) {
                found[addr] = item
                onDevices?.invoke(sortedDevices())
            }
        }
    }

    private fun priority(d: BleDeviceItem): Int {
        val n = d.name.uppercase()
        return when {
            n.contains("FP-30") || n.contains("FP30") || n.contains("ROLAND") -> 0
            n.contains("MIDI") || n.contains("PIANO") || n.contains("DIGITAL") -> 1
            else -> 2
        }
    }

    private fun sortedDevices(): List<BleDeviceItem> =
        found.values.sortedWith(compareBy<BleDeviceItem> { priority(it) }.thenByDescending { it.rssi })

    @SuppressLint("MissingPermission")
    fun stopScan() {
        scanStopRunnable?.let { mainHandler.removeCallbacks(it) }
        scanStopRunnable = null
        val cb = scanCallback
        val sc = scanner
        scanCallback = null
        scanner = null
        if (cb != null && sc != null) {
            try { sc.stopScan(cb) } catch (_: Exception) { }
        }
        onScanning?.invoke(false)
    }

    /* ------------------------------ 连接 ------------------------------ */

    @SuppressLint("MissingPermission")
    fun connect(address: String, name: String? = null) {
        if (!hasPermissions()) {
            onStatus?.invoke("需要蓝牙权限", 2)
            return
        }
        val ad = adapter ?: return
        if (!ad.isEnabled) {
            onStatus?.invoke("请先打开平板蓝牙", 2)
            return
        }
        stopScan()
        closeGatt()
        val displayName = name ?: try { ad.getRemoteDevice(address).name } catch (_: Exception) { null } ?: "电钢琴"
        connecting = true
        connectingName = displayName
        prefs.edit().putString(KEY_ADDR, address).putString(KEY_NAME, displayName).apply()
        onStatus?.invoke("正在连接 $displayName…", 0)
        try {
            val device = ad.getRemoteDevice(address)
            gatt = device.connectGatt(appContext, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
        } catch (e: Exception) {
            connecting = false
            onStatus?.invoke("连接失败", 2)
        }
    }

    fun connectLast() {
        if (!hasPermissions()) return
        val addr = prefs.getString(KEY_ADDR, null) ?: return
        if (!isBluetoothOn()) return
        connect(addr, prefs.getString(KEY_NAME, null))
    }

    @SuppressLint("MissingPermission")
    fun disconnect() {
        stopScan()
        closeGatt()
        onStatus?.invoke("未连接电钢琴", 0)
        onConnectionChanged?.invoke(false, "")
    }

    @SuppressLint("MissingPermission")
    private fun closeGatt() {
        val g = gatt
        gatt = null
        val wasConnected = connected
        connected = false
        connecting = false
        if (g != null) {
            try { g.disconnect() } catch (_: Exception) { }
            try { g.close() } catch (_: Exception) { }
        }
        if (wasConnected) {
            onConnectionChanged?.invoke(false, "")
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            post {
                if (g !== gatt) {
                    try { g.close() } catch (_: Exception) { }
                    return@post
                }
                when (newState) {
                    BluetoothProfile.STATE_CONNECTED -> {
                        try { g.discoverServices() } catch (_: Exception) { }
                    }
                    BluetoothProfile.STATE_DISCONNECTED -> {
                        val name = connectingName
                        val wasConnected = connected
                        connected = false
                        connecting = false
                        try { g.close() } catch (_: Exception) { }
                        if (gatt === g) gatt = null
                        haveTs = false
                        runningStatus = 0
                        onStatus?.invoke("未连接电钢琴", 0)
                        if (wasConnected || name.isNotEmpty()) {
                            onConnectionChanged?.invoke(false, "")
                            onMessage?.invoke("与 ${name.ifEmpty { "电钢琴" }} 的连接已断开")
                        }
                    }
                }
            }
        }

        @SuppressLint("MissingPermission")
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            post {
                if (g !== gatt) return@post
                val service = try { g.getService(SERVICE_UUID) } catch (_: Exception) { null }
                val ch = try { service?.getCharacteristic(CHAR_UUID) } catch (_: Exception) { null }
                if (ch == null) {
                    connecting = false
                    onStatus?.invoke("这个设备不支持 BLE MIDI", 2)
                    try { g.disconnect() } catch (_: Exception) { }
                    return@post
                }
                try { g.setCharacteristicNotification(ch, true) } catch (_: Exception) { }
                val ccc = try { ch.getDescriptor(CCC_UUID) } catch (_: Exception) { null }
                if (ccc != null) {
                    try {
                        @Suppress("DEPRECATION")
                        ccc.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                        @Suppress("DEPRECATION")
                        g.writeDescriptor(ccc)
                    } catch (_: Exception) {
                        markConnected()
                    }
                } else {
                    markConnected()
                }
                try { g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH) } catch (_: Exception) { }
            }
        }

        @Suppress("DEPRECATION")
        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            post {
                if (g !== gatt) return@post
                if (descriptor.uuid == CCC_UUID) markConnected()
            }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION")
            val data = characteristic.value ?: return
            if (characteristic.uuid == CHAR_UUID) parsePacket(data)
        }
    }

    private fun markConnected() {
        if (connected) return
        connected = true
        connecting = false
        val name = connectingName.ifEmpty { "电钢琴" }
        onStatus?.invoke(name, 1)
        onConnectionChanged?.invoke(true, name)
    }

    /* ------------------------------ BLE-MIDI 解析 ------------------------------ */

    private fun parsePacket(data: ByteArray) {
        if (data.isEmpty()) return
        val arrival = SystemClock.uptimeMillis().toDouble()
        val header = data[0].toInt() and 0xff
        if (header and 0x80 == 0) return
        val tsHigh = header and 0x3f
        var i = 1
        var msgTs = 0
        var status = runningStatus
        while (i < data.size) {
            val b = data[i].toInt() and 0xff
            if (b and 0x80 != 0) {
                // 时间戳低 7 位
                msgTs = (tsHigh shl 7) or (b and 0x7f)
                i++
                if (i >= data.size) break
                val sb = data[i].toInt() and 0xff
                if (sb and 0x80 != 0) {
                    status = sb
                    runningStatus = sb
                    i++
                }
            }
            if (status == 0) {
                i++
                continue
            }
            val type = status and 0xf0
            val need = if (type == 0xc0 || type == 0xd0 || (type >= 0xf0)) 1 else 2
            if (type >= 0xf0) {
                // 系统消息（不包括 realtime 但这里也不处理），简单跳过
                if (i >= data.size) break
                i += 1
                continue
            }
            if (i + need > data.size) break
            val d1 = data[i].toInt() and 0x7f
            val d2 = if (need == 2) data[i + 1].toInt() and 0x7f else 0
            i += need
            val localMs = mapTimestamp(msgTs, arrival)
            handleMessage(status, d1, d2, localMs)
        }
    }

    private fun mapTimestamp(ts13: Int, arrival: Double): Double {
        if (!haveTs) {
            haveTs = true
            lastTs13 = ts13
            lastLocalMs = arrival
            return arrival
        }
        val delta = (ts13 - lastTs13) and 0x1fff
        if (delta > 4000) {
            // 长时间无消息或时间戳跳变，用到达时间重新锚定
            lastTs13 = ts13
            lastLocalMs = arrival
            return arrival
        }
        lastTs13 = ts13
        lastLocalMs += delta
        return lastLocalMs
    }

    private fun handleMessage(status: Int, d1: Int, d2: Int, timeMs: Double) {
        val type = status and 0xf0
        val ev: MidiNoteEvent? = when {
            type == 0x90 && d2 > 0 -> MidiNoteEvent(true, d1, d2, timeMs)
            type == 0x80 -> MidiNoteEvent(false, d1, 0, timeMs)
            type == 0x90 && d2 == 0 -> MidiNoteEvent(false, d1, 0, timeMs)
            else -> null
        }
        if (ev != null) {
            mainHandler.post { onNote?.invoke(ev) }
        }
    }
}
