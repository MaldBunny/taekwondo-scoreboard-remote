package com.scoreboard.remote

import android.Manifest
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
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import java.util.UUID
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Bluetooth LE peripheral that the Windows scoreboard connects to.
 * Contract with the Windows app (do not change): service 6e400001-…, characteristic 6e400002-…
 * (read + notify), value = UTF-8 text "red,blue".
 */
@SuppressLint("MissingPermission")
object BleServer {
    enum class Status { UNAVAILABLE, OFF, NO_PERMISSION, FAILED, WAITING, CONNECTING, LIVE }

    val SERVICE_UUID: UUID = UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9e")
    val SCORE_UUID: UUID = UUID.fromString("6e400002-b5a3-f393-e0a9-e50e24dcca9e")
    val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    @Volatile var status = Status.WAITING
        private set
    var payload: () -> ByteArray = { "0,0".toByteArray() }

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<(Status) -> Unit>()
    private var ctx: Context? = null
    private var manager: BluetoothManager? = null
    private var server: BluetoothGattServer? = null
    private var characteristic: BluetoothGattCharacteristic? = null
    private var advertiser: BluetoothLeAdvertiser? = null
    private var advertising = false
    private var includeName = true
    private val connected = CopyOnWriteArraySet<BluetoothDevice>()
    private val subscribed = CopyOnWriteArraySet<BluetoothDevice>()

    fun init(c: Context) {
        if (ctx != null) return
        val app = c.applicationContext
        ctx = app
        manager = app.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        try {
            app.registerReceiver(stateReceiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED))
        } catch (_: Exception) {
        }
    }

    fun addListener(l: (Status) -> Unit) { listeners.add(l) }
    fun removeListener(l: (Status) -> Unit) { listeners.remove(l) }

    private fun setStatus(s: Status) {
        status = s
        main.post { listeners.forEach { it(s) } }
    }

    private fun connectionStatus() = when {
        subscribed.isNotEmpty() -> Status.LIVE
        connected.isNotEmpty() -> Status.CONNECTING
        else -> Status.WAITING
    }

    fun hasPermissions(c: Context): Boolean {
        if (Build.VERSION.SDK_INT < 31) return true
        return c.checkSelfPermission(Manifest.permission.BLUETOOTH_ADVERTISE) == PackageManager.PERMISSION_GRANTED &&
            c.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
    }

    fun isAdapterOff(): Boolean = manager?.adapter?.isEnabled == false

    /** Safe to call repeatedly. */
    fun start() {
        val c = ctx ?: return
        val m = manager
        val adapter = m?.adapter
        if (m == null || adapter == null) { setStatus(Status.UNAVAILABLE); return }
        if (!hasPermissions(c)) { setStatus(Status.NO_PERMISSION); return }
        if (!adapter.isEnabled) { setStatus(Status.OFF); return }
        try {
            if (server == null) {
                val s = m.openGattServer(c, callback)
                if (s == null) { setStatus(Status.FAILED); return }
                val svc = BluetoothGattService(SERVICE_UUID, BluetoothGattService.SERVICE_TYPE_PRIMARY)
                val ch = BluetoothGattCharacteristic(
                    SCORE_UUID,
                    BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_NOTIFY,
                    BluetoothGattCharacteristic.PERMISSION_READ
                )
                val cccd = BluetoothGattDescriptor(
                    CCCD_UUID,
                    BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE
                )
                ch.addDescriptor(cccd)
                svc.addCharacteristic(ch)
                s.addService(svc)
                server = s
                characteristic = ch
            }
            setStatus(connectionStatus())
            startAdvertising()
        } catch (e: SecurityException) {
            setStatus(Status.NO_PERMISSION)
        } catch (e: Exception) {
            setStatus(Status.FAILED)
        }
    }

    private fun startAdvertising() {
        if (advertising) return
        val adapter = manager?.adapter ?: return
        val adv = adapter.bluetoothLeAdvertiser
        if (adv == null) { setStatus(Status.FAILED); return }
        advertiser = adv
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .setConnectable(true)
            .setTimeout(0)
            .build()
        // The 128-bit service UUID goes in the advert (what the Windows app looks for);
        // the phone's name goes in the scan response so the 31-byte advert never overflows.
        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .addServiceUuid(ParcelUuid(SERVICE_UUID))
            .build()
        val scanResponse = AdvertiseData.Builder().setIncludeDeviceName(includeName).build()
        try {
            advertising = true
            adv.startAdvertising(settings, data, scanResponse, advCallback)
        } catch (e: Exception) {
            advertising = false
            setStatus(Status.FAILED)
        }
    }

    private fun stopAdvertising() {
        try {
            if (advertising) advertiser?.stopAdvertising(advCallback)
        } catch (_: Exception) {
        }
        advertising = false
    }

    private val advCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
            setStatus(connectionStatus())
        }

        override fun onStartFailure(errorCode: Int) {
            if (errorCode == ADVERTISE_FAILED_ALREADY_STARTED) return
            advertising = false
            if (errorCode == ADVERTISE_FAILED_DATA_TOO_LARGE && includeName) {
                includeName = false
                main.post { startAdvertising() }
                return
            }
            if (connected.isEmpty()) setStatus(Status.FAILED)
        }
    }

    private val callback = object : BluetoothGattServerCallback() {
        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            main.post {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    connected.add(device)
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    connected.remove(device)
                    subscribed.remove(device)
                    // Some phones stop advertising once a device connects; advertise again so the scoreboard can reconnect.
                    if (server != null) { stopAdvertising(); startAdvertising() }
                }
                setStatus(connectionStatus())
            }
        }

        override fun onCharacteristicReadRequest(device: BluetoothDevice, requestId: Int, offset: Int, ch: BluetoothGattCharacteristic) {
            val s = server ?: return
            if (ch.uuid == SCORE_UUID) {
                val full = payload()
                val value = if (offset < full.size) full.copyOfRange(offset, full.size) else ByteArray(0)
                s.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value)
            } else {
                s.sendResponse(device, requestId, BluetoothGatt.GATT_FAILURE, offset, null)
            }
        }

        // The Windows app subscribes by writing to the CCCD. It must get a reply, or Windows drops the link.
        override fun onDescriptorWriteRequest(
            device: BluetoothDevice, requestId: Int, descriptor: BluetoothGattDescriptor,
            preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray?
        ) {
            if (descriptor.uuid == CCCD_UUID) {
                val on = value != null && value.isNotEmpty() && (value[0].toInt() and 0x03) != 0
                if (on) subscribed.add(device) else subscribed.remove(device)
                if (responseNeeded) server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value)
                main.post {
                    setStatus(connectionStatus())
                    if (on) main.postDelayed({ notifyScore() }, 150)
                }
            } else if (responseNeeded) {
                server?.sendResponse(device, requestId, BluetoothGatt.GATT_FAILURE, offset, null)
            }
        }

        override fun onDescriptorReadRequest(device: BluetoothDevice, requestId: Int, offset: Int, descriptor: BluetoothGattDescriptor) {
            val value = if (descriptor.uuid == CCCD_UUID) {
                if (subscribed.contains(device)) BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                else BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
            } else ByteArray(0)
            server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value)
        }
    }

    /** Push the current score to every subscribed scoreboard. */
    @Suppress("DEPRECATION")
    fun notifyScore() {
        val s = server ?: return
        val ch = characteristic ?: return
        if (subscribed.isEmpty()) return
        val value = payload()
        for (d in subscribed) {
            try {
                if (Build.VERSION.SDK_INT >= 33) {
                    s.notifyCharacteristicChanged(d, ch, false, value)
                } else {
                    ch.value = value
                    s.notifyCharacteristicChanged(d, ch, false)
                }
            } catch (_: Exception) {
            }
        }
    }

    fun stop() {
        stopAdvertising()
        try { server?.close() } catch (_: Exception) { }
        server = null
        characteristic = null
        connected.clear()
        subscribed.clear()
    }

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)) {
                BluetoothAdapter.STATE_ON -> start()
                BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> {
                    stop()
                    setStatus(Status.OFF)
                }
            }
        }
    }
}
