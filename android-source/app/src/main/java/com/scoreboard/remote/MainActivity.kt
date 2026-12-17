package com.scoreboard.remote

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.nio.charset.Charset
import java.util.UUID

class MainActivity : Activity() {

    private lateinit var bluetoothManager: BluetoothManager
    private lateinit var bluetoothAdapter: BluetoothAdapter
    private var gattServer: BluetoothGattServer? = null
    private var advertiser: BluetoothLeAdvertiser? = null

    private var redScore = 0
    private var blueScore = 0

    private lateinit var redScoreText: TextView
    private lateinit var blueScoreText: TextView
    private lateinit var statusText: TextView

    companion object {
        val SERVICE_UUID: UUID = UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9e")
        val SCORE_CHAR_UUID: UUID = UUID.fromString("6e400002-b5a3-f393-e0a9-e50e24dcca9e")
        private const val PERMISSION_REQUEST_CODE = 1001
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        redScoreText = findViewById(R.id.redScore)
        blueScoreText = findViewById(R.id.blueScore)
        statusText = findViewById(R.id.statusText)

        findViewById<Button>(R.id.redPlus).setOnClickListener { changeScore(true, 1) }
        findViewById<Button>(R.id.redMinus).setOnClickListener { changeScore(true, -1) }
        findViewById<Button>(R.id.bluePlus).setOnClickListener { changeScore(false, 1) }
        findViewById<Button>(R.id.blueMinus).setOnClickListener { changeScore(false, -1) }
        findViewById<Button>(R.id.reset).setOnClickListener { resetScores() }

        bluetoothManager = getSystemService(BLUETOOTH_SERVICE) as BluetoothManager
        bluetoothAdapter = bluetoothManager.adapter

        if (!bluetoothAdapter.isEnabled) {
            Toast.makeText(this, "Please enable Bluetooth", Toast.LENGTH_LONG).show()
        }

        checkPermissionsAndStart()
        updateDisplay()
    }

    private fun checkPermissionsAndStart() {
        val permissions = mutableListOf(
            Manifest.permission.BLUETOOTH,
            Manifest.permission.BLUETOOTH_ADMIN
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            permissions.add(Manifest.permission.BLUETOOTH_ADVERTISE)
            permissions.add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            permissions.add(Manifest.permission.ACCESS_FINE_LOCATION)
        }

        val needed = permissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }

        if (needed.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, needed.toTypedArray(), PERMISSION_REQUEST_CODE)
        } else {
            startBleServer()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == PERMISSION_REQUEST_CODE) {
            if (grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
                startBleServer()
            } else {
                statusText.text = "Bluetooth permissions required"
            }
        }
    }

    private fun startBleServer() {
        val service = BluetoothGattService(SERVICE_UUID, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        val characteristic = BluetoothGattCharacteristic(
            SCORE_CHAR_UUID,
            BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_READ
        )
        service.addCharacteristic(characteristic)

        gattServer = bluetoothManager.openGattServer(this, gattServerCallback)
        gattServer?.addService(service)

        advertiser = bluetoothAdapter.bluetoothLeAdvertiser
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .setConnectable(true)
            .build()

        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(true)
            .addServiceUuid(android.os.ParcelUuid(SERVICE_UUID))
            .build()

        advertiser?.startAdvertising(settings, data, advertiseCallback)
        statusText.text = "Advertising... Open Windows scoreboard"
    }

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
            runOnUiThread { statusText.text = "Ready — waiting for Windows app" }
        }

        override fun onStartFailure(errorCode: Int) {
            runOnUiThread { statusText.text = "Advertise failed: $errorCode" }
        }
    }

    private val connectedDevices = mutableSetOf<android.bluetooth.BluetoothDevice>()

    private val gattServerCallback = object : BluetoothGattServerCallback() {
        override fun onConnectionStateChange(device: android.bluetooth.BluetoothDevice, status: Int, newState: Int) {
            runOnUiThread {
                if (newState == BluetoothGatt.STATE_CONNECTED) {
                    connectedDevices.add(device)
                    statusText.text = "Connected to display"
                } else if (newState == BluetoothGatt.STATE_DISCONNECTED) {
                    connectedDevices.remove(device)
                    statusText.text = "Disconnected"
                }
            }
        }

        override fun onCharacteristicReadRequest(
            device: android.bluetooth.BluetoothDevice,
            requestId: Int,
            offset: Int,
            characteristic: BluetoothGattCharacteristic
        ) {
            if (characteristic.uuid == SCORE_CHAR_UUID) {
                val value = getScoreBytes()
                gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value)
            }
        }
    }

    private fun changeScore(isRed: Boolean, delta: Int) {
        if (isRed) {
            redScore = (redScore + delta).coerceAtLeast(0)
        } else {
            blueScore = (blueScore + delta).coerceAtLeast(0)
        }
        updateDisplay()
        notifyScoreChange()
    }

    private fun resetScores() {
        redScore = 0
        blueScore = 0
        updateDisplay()
        notifyScoreChange()
    }

    private fun updateDisplay() {
        redScoreText.text = redScore.toString()
        blueScoreText.text = blueScore.toString()
    }

    private fun getScoreBytes(): ByteArray {
        val text = "$redScore,$blueScore"
        return text.toByteArray(Charset.forName("UTF-8"))
    }

    private fun notifyScoreChange() {
        val characteristic = gattServer?.getService(SERVICE_UUID)?.getCharacteristic(SCORE_CHAR_UUID)
        val value = getScoreBytes()
        characteristic?.value = value
        connectedDevices.forEach { device ->
            gattServer?.notifyCharacteristicChanged(device, characteristic, false)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        advertiser?.stopAdvertising(advertiseCallback)
        gattServer?.close()
    }
}
