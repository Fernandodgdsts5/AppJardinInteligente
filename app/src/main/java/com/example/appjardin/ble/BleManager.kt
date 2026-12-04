package com.example.appjardin.ble

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.appjardin.BuildConfig
import com.example.appjardin.model.ActionCommand
import com.example.appjardin.model.Config
import com.example.appjardin.model.Telemetry
import com.example.appjardin.model.HumidifierOperation
import com.example.appjardin.model.ReceivedTelemetry
import com.example.appjardin.model.TelemetryPosition
import com.google.gson.Gson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import java.util.UUID

class BleManager(private val context: Context) {
    private val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager?
    val bluetoothAdapter: BluetoothAdapter? get() = bluetoothManager?.adapter
    private val bleScanner: BluetoothLeScanner? get() = bluetoothAdapter?.bluetoothLeScanner
    
    @Volatile private var bluetoothGatt: BluetoothGatt? = null
    private val sessionLock = Any()
    private var session = 0L
    private var sequence = 0L
    private var publishedSequence = 0L
    private val bleScope = CoroutineScope(Dispatchers.IO)

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning

    private val _discoveredDevices = MutableStateFlow<List<BluetoothDevice>>(emptyList())
    val discoveredDevices: StateFlow<List<BluetoothDevice>> = _discoveredDevices

    private val _telemetry = MutableSharedFlow<ReceivedTelemetry?>(
        replay = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    internal val telemetry: SharedFlow<ReceivedTelemetry?> = _telemetry.asSharedFlow()

    private val _connectionState = MutableStateFlow(BluetoothProfile.STATE_DISCONNECTED)
    val connectionState: StateFlow<Int> = _connectionState
    private val _configurationSession = MutableStateFlow<Long?>(null)
    internal val configurationSession: StateFlow<Long?> = _configurationSession
    private val _negotiatedMtu = MutableStateFlow(23)
    val negotiatedMtu: StateFlow<Int> = _negotiatedMtu

    companion object {
        val SERVICE_UUID: UUID = UUID.fromString("4fafc201-1fb5-459e-8fcc-c5c9c331914b")
        val CHAR_TELEMETRY_UUID: UUID = UUID.fromString("beb5483e-36e1-4688-b7f5-ea07361b26a8")
        val CHAR_CONFIG_UUID: UUID = UUID.fromString("0a3f7d22-8f4a-4a9b-9a8b-1a2b3c4d5e6f")
        val CLIENT_CHARACTERISTIC_CONFIG_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }

    fun isBluetoothEnabled(): Boolean {
        return bluetoothAdapter?.isEnabled == true
    }

    fun hasBlePermissions(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        }
    }

    private val scanCallback = object : ScanCallback() {
        @SuppressLint("MissingPermission")
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            if (!hasBlePermissions()) return
            val device = result.device ?: return
            try {
                val current = _discoveredDevices.value
                if (current.none { it.address == device.address }) {
                    _discoveredDevices.value = current + device
                }
            } catch (e: SecurityException) {
                Log.e("BleManager", "SecurityException during scan result processing", e)
            }
        }

        override fun onScanFailed(errorCode: Int) {
            Log.e("BleManager", "Scan failed with error code: $errorCode")
            _isScanning.value = false
        }
    }

    @SuppressLint("MissingPermission")
    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            bleScope.launch {
                synchronized(sessionLock) {
                    if (gatt !== bluetoothGatt) return@launch
                    if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                        _telemetry.tryEmit(null)
                        _negotiatedMtu.value = 23
                        closeGatt()
                        return@launch
                    }
                    _connectionState.value = newState
                }
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    try {
                        if (hasBlePermissions()) {
                            // Request a larger MTU (256 bytes) to prevent JSON truncation (Bug 1 fix)
                            val mtuRequested = gatt.requestMtu(256)
                            if (!mtuRequested) {
                                // Fallback if device doesn't support manual MTU request
                                gatt.discoverServices()
                            }
                        }
                    } catch (e: SecurityException) {
                        Log.e("BleManager", "SecurityException discovering services", e)
                    }
                }
            }
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            _negotiatedMtu.value = if (status == BluetoothGatt.GATT_SUCCESS) mtu else 23
            Log.d("BleManager", "MTU changed to $mtu (status: $status)")
            try {
                if (hasBlePermissions()) {
                    gatt.discoverServices()
                }
            } catch (e: SecurityException) {
                Log.e("BleManager", "SecurityException discovering services after MTU change", e)
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                bleScope.launch {
                    try {
                        val service = gatt.getService(SERVICE_UUID) ?: return@launch
                        val telemetryChar = service.getCharacteristic(CHAR_TELEMETRY_UUID) ?: return@launch
                        
                        if (hasBlePermissions()) {
                            gatt.setCharacteristicNotification(telemetryChar, true)
                            val descriptor = telemetryChar.getDescriptor(CLIENT_CHARACTERISTIC_CONFIG_UUID)
                            if (descriptor != null) {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    gatt.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                                } else {
                                    @Suppress("DEPRECATION")
                                    descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                                    @Suppress("DEPRECATION")
                                    gatt.writeDescriptor(descriptor)
                                }
                            }
                        }
                    } catch (e: Exception) {
                        Log.e("BleManager", "Error enabling notifications", e)
                    }
                }
            }
        }

        override fun onDescriptorWrite(
            gatt: BluetoothGatt?,
            descriptor: BluetoothGattDescriptor?,
            status: Int
        ) {
            if (status == BluetoothGatt.GATT_SUCCESS && descriptor?.uuid == CLIENT_CHARACTERISTIC_CONFIG_UUID) {
                synchronized(sessionLock) {
                    if (gatt == null || gatt !== bluetoothGatt ||
                        _connectionState.value != BluetoothProfile.STATE_CONNECTED) return
                    _configurationSession.value = session
                }
                Log.d("BleManager", "CCCD Subscription successful! Receiving telemetry now.")
            } else {
                Log.e("BleManager", "CCCD Subscription failed with status $status")
            }
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt?,
            characteristic: BluetoothGattCharacteristic?,
            status: Int
        ) {
            super.onCharacteristicWrite(gatt, characteristic, status)
            Log.d("BleManager", "onCharacteristicWrite completed with status: $status for ${characteristic?.uuid}")
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            if (characteristic.uuid == CHAR_TELEMETRY_UUID) {
                parseAndEmitTelemetry(gatt, value)
            }
        }

        @Suppress("DEPRECATION")
        @Deprecated("Deprecated in Java")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (characteristic.uuid == CHAR_TELEMETRY_UUID) {
                val bytes = characteristic.value ?: ByteArray(0)
                parseAndEmitTelemetry(gatt, bytes)
            }
        }
    }

    private fun parseAndEmitTelemetry(gatt: BluetoothGatt, bytes: ByteArray) {
        val position = synchronized(sessionLock) {
            if (gatt !== bluetoothGatt || _connectionState.value != BluetoothProfile.STATE_CONNECTED) return
            TelemetryPosition(session, ++sequence)
        }
        val rawJson = String(bytes, Charsets.UTF_8)
        if (BuildConfig.DEBUG) {
            Log.d("BleManager", "Telemetry notification: bytes=${bytes.size}, MTU=${negotiatedMtu.value}")
        }
        if (rawJson.isBlank()) return
        
        // Remove trailing null-terminators (\u0000) or weird characters sometimes appended by C++ over BLE
        val json = rawJson.trim().trimEnd('\u0000')
        if (BuildConfig.DEBUG) Log.d("BleManager", "Raw telemetry received: '$json'")
        
        try {
            val data = Gson().fromJson(json, Telemetry::class.java)
            if (BuildConfig.DEBUG) Log.d("BleManager", "Telemetry deserialized: ${data != null}")
            if (data != null) {
                synchronized(sessionLock) {
                    if (isCurrentSession(position) && position.sequence > publishedSequence) {
                        _configurationSession.value = position.session
                        publishedSequence = position.sequence
                        _telemetry.tryEmit(ReceivedTelemetry(position, data))
                    }
                }
            }
        } catch (e: Exception) {
            Log.e("BleManager", "Invalid or incomplete telemetry JSON discarded", e)
        }
    }

    @SuppressLint("MissingPermission")
    fun startScan() {
        try {
            if (!hasBlePermissions() || !isBluetoothEnabled()) {
                Log.w("BleManager", "Cannot scan: permissions missing or Bluetooth disabled")
                return
            }
            if (!_isScanning.value) {
                _discoveredDevices.value = emptyList()
                _isScanning.value = true

                val settings = ScanSettings.Builder()
                    .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                    .build()

                val filter = ScanFilter.Builder()
                    .setServiceUuid(ParcelUuid(SERVICE_UUID))
                    .build()

                try {
                    bleScanner?.startScan(listOf(filter), settings, scanCallback)
                } catch (e: Exception) {
                    Log.w("BleManager", "Filtered scan exception, falling back to unfiltered scan", e)
                    bleScanner?.startScan(null, settings, scanCallback)
                }
            }
        } catch (e: Exception) {
            Log.e("BleManager", "Failed to start scan", e)
            _isScanning.value = false
        }
    }

    @SuppressLint("MissingPermission")
    fun stopScan() {
        try {
            if (_isScanning.value && hasBlePermissions()) {
                bleScanner?.stopScan(scanCallback)
            }
        } catch (e: Exception) {
            Log.e("BleManager", "Failed to stop scan", e)
        } finally {
            _isScanning.value = false
        }
    }

    @SuppressLint("MissingPermission")
    fun connectToDevice(device: BluetoothDevice) {
        try {
            stopScan()
            synchronized(sessionLock) {
                _configurationSession.value = null
                _connectionState.value = BluetoothProfile.STATE_CONNECTING
            }
            if (hasBlePermissions()) {
                synchronized(sessionLock) {
                    bluetoothGatt?.close()
                    _telemetry.tryEmit(null)
                    session++
                    sequence = 0
                    publishedSequence = 0
                    bluetoothGatt = device.connectGatt(context, false, gattCallback)
                }
            } else {
                Log.w("BleManager", "Cannot connect: BLE permissions missing")
                _connectionState.value = BluetoothProfile.STATE_DISCONNECTED
            }
        } catch (e: Exception) {
            Log.e("BleManager", "Failed to connect to device", e)
            _connectionState.value = BluetoothProfile.STATE_DISCONNECTED
        }
    }

    private fun determineWriteType(char: BluetoothGattCharacteristic): Int {
        return if ((char.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0) {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        }
    }

    internal fun writeConfig(expectedSession: Long, config: Config): Boolean = synchronized(sessionLock) {
        if (_configurationSession.value != expectedSession ||
            _connectionState.value != BluetoothProfile.STATE_CONNECTED) return false
        val json = Gson().toJson(config)
        val accepted = writeActuatorJson(bluetoothGatt, json)
        if (BuildConfig.DEBUG) Log.d("BleManager", "Irrigation config GATT write initiated=$accepted: $json")
        accepted
    }

    internal fun sendPumpCommand(turnOn: Boolean, observed: TelemetryPosition): Boolean = synchronized(sessionLock) {
        if (!isCurrentSession(observed)) return false
        val action = if (turnOn) "regar" else "detener"
        writeActuatorJson(bluetoothGatt, Gson().toJson(mapOf("accion" to action)))
    }

    internal fun isCurrentSession(position: TelemetryPosition): Boolean = synchronized(sessionLock) {
        position.session == session && bluetoothGatt != null &&
            _connectionState.value == BluetoothProfile.STATE_CONNECTED
    }

    // GATT initiates the write without waiting for an acknowledgment.
    // Capture the last received sequence under the same lock as the notification callback.
    internal fun sendHumidifierCommand(
        operation: HumidifierOperation,
        observed: TelemetryPosition
    ): TelemetryPosition? = synchronized(sessionLock) {
        if (!isCurrentSession(observed) || observed.sequence != publishedSequence) return null
        val position = TelemetryPosition(session, sequence)
        position.takeIf { writeActuatorJson(bluetoothGatt, operation.json) }
    }

    @SuppressLint("MissingPermission")
    private fun writeActuatorJson(gatt: BluetoothGatt?, json: String): Boolean {
        return try {
            if (gatt == null || !hasBlePermissions()) return false
            val characteristic = gatt.getService(SERVICE_UUID)?.getCharacteristic(CHAR_CONFIG_UUID)
                ?: return false
            val bytes = json.toByteArray(Charsets.UTF_8)
            val type = determineWriteType(characteristic)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                gatt.writeCharacteristic(characteristic, bytes, type) == android.bluetooth.BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                characteristic.value = bytes
                @Suppress("DEPRECATION")
                characteristic.writeType = type
                @Suppress("DEPRECATION")
                gatt.writeCharacteristic(characteristic)
            }
        } catch (e: Exception) {
            Log.e("BleManager", "Failed to send actuator command", e)
            false
        }
    }

    @SuppressLint("MissingPermission")
    fun disconnect() {
        try {
            if (hasBlePermissions()) {
                bluetoothGatt?.disconnect()
            }
        } catch (e: Exception) {
            Log.e("BleManager", "Failed to disconnect", e)
        }
    }

    @SuppressLint("MissingPermission")
    fun closeGatt() = synchronized(sessionLock) {
        try {
            if (hasBlePermissions()) {
                bluetoothGatt?.close()
            }
        } catch (e: Exception) {
            Log.e("BleManager", "Failed to close GATT", e)
        } finally {
            bluetoothGatt = null
            _configurationSession.value = null
            _telemetry.tryEmit(null)
            _connectionState.value = BluetoothProfile.STATE_DISCONNECTED
        }
    }
}
