package io.github.jeromemd.blegato

import android.annotation.SuppressLint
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
import android.content.Context
import android.os.Build
import android.os.ParcelUuid
import java.util.UUID
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Expose la montre comme périphérique BLE MIDI (service GATT standard).
 * Le Pi (central, BlueZ) se connecte, active les notifications, puis reçoit les messages MIDI.
 * Les messages sont envoyés avec des « notify » sur la caractéristique MIDI.
 */
@SuppressLint("MissingPermission")
class BleMidiServer(
    private val context: Context,
    private val log: (String) -> Unit,
) {
    companion object {
        val MIDI_SERVICE_UUID: UUID = UUID.fromString("03B80E5A-EDE8-4B33-A751-6CE34EC4C700")
        val MIDI_CHARACTERISTIC_UUID: UUID = UUID.fromString("7772E5DB-3868-4112-A1A9-F2669D106BF3")
        val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805F9B34FB")
    }

    private val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private var gattServer: BluetoothGattServer? = null
    private var advertiser: BluetoothLeAdvertiser? = null
    private var midiCharacteristic: BluetoothGattCharacteristic? = null
    private val subscribed = CopyOnWriteArraySet<BluetoothDevice>()

    fun start() {
        val adapter = manager.adapter
        if (adapter == null || !adapter.isEnabled) {
            log("Bluetooth indisponible ou désactivé")
            return
        }
        if (!adapter.isMultipleAdvertisementSupported) {
            log("Annonce BLE non supportée")
            return
        }

        val characteristic = BluetoothGattCharacteristic(
            MIDI_CHARACTERISTIC_UUID,
            BluetoothGattCharacteristic.PROPERTY_READ or
                BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE or
                BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_READ or
                BluetoothGattCharacteristic.PERMISSION_WRITE,
        )
        characteristic.addDescriptor(
            BluetoothGattDescriptor(
                CCCD_UUID,
                BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE,
            ),
        )
        midiCharacteristic = characteristic

        val service = BluetoothGattService(MIDI_SERVICE_UUID, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        service.addCharacteristic(characteristic)

        gattServer = manager.openGattServer(context, gattCallback)
        gattServer?.addService(service)
    }

    fun stop() {
        advertiser?.stopAdvertising(advertiseCallback)
        advertiser = null
        gattServer?.close()
        gattServer = null
        midiCharacteristic = null
        subscribed.clear()
    }

    /** Envoie un Program Change (canal 0-15, programme 0-127). Retourne false si personne n'écoute. */
    @Suppress("DEPRECATION")
    fun sendProgramChange(channel: Int, program: Int): Boolean {
        val characteristic = midiCharacteristic ?: return false
        val server = gattServer ?: return false
        val targets = subscribed.toList()
        if (targets.isEmpty()) {
            log("Aucun récepteur abonné")
            return false
        }

        // Paquet BLE MIDI : en-tête + horodatage (13 bits, ms) + message MIDI
        val ts = (System.currentTimeMillis() and 0x1FFF).toInt()
        val packet = byteArrayOf(
            (0x80 or ((ts shr 7) and 0x3F)).toByte(),
            (0x80 or (ts and 0x7F)).toByte(),
            (0xC0 or (channel and 0x0F)).toByte(),
            (program and 0x7F).toByte(),
        )

        for (device in targets) {
            if (Build.VERSION.SDK_INT >= 33) {
                server.notifyCharacteristicChanged(device, characteristic, false, packet)
            } else {
                characteristic.value = packet
                server.notifyCharacteristicChanged(device, characteristic, false)
            }
        }
        return true
    }

    private fun startAdvertising() {
        advertiser = manager.adapter.bluetoothLeAdvertiser
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .setConnectable(true)
            .setTimeout(0)
            .build()
        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .addServiceUuid(ParcelUuid(MIDI_SERVICE_UUID))
            .build()
        val scanResponse = AdvertiseData.Builder()
            .setIncludeDeviceName(true)
            .build()
        advertiser?.startAdvertising(settings, data, scanResponse, advertiseCallback)
    }

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings) {
            log("Annonce BLE MIDI active")
        }

        override fun onStartFailure(errorCode: Int) {
            log("Échec annonce BLE : code $errorCode")
        }
    }

    private val gattCallback = object : BluetoothGattServerCallback() {
        override fun onServiceAdded(status: Int, service: BluetoothGattService) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                log("Service BLE MIDI prêt")
                startAdvertising()
            } else {
                log("Échec ajout service : $status")
            }
        }

        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                log("Connecté : ${device.address}")
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                subscribed.remove(device)
                log("Déconnecté : ${device.address}")
                // L'annonce peut s'arrêter à la connexion : on la relance pour la reconnexion
                advertiser?.stopAdvertising(advertiseCallback)
                startAdvertising()
            }
        }

        override fun onCharacteristicReadRequest(
            device: BluetoothDevice,
            requestId: Int,
            offset: Int,
            characteristic: BluetoothGattCharacteristic,
        ) {
            // BLE MIDI : la lecture de la caractéristique renvoie une valeur vide
            gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, ByteArray(0))
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray,
        ) {
            if (responseNeeded) {
                gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value)
            }
            log("MIDI reçu : " + value.joinToString(" ") { "%02X".format(it) })
        }

        override fun onDescriptorReadRequest(
            device: BluetoothDevice,
            requestId: Int,
            offset: Int,
            descriptor: BluetoothGattDescriptor,
        ) {
            val value = if (subscribed.contains(device)) {
                BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            } else {
                BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
            }
            gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value)
        }

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            descriptor: BluetoothGattDescriptor,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray,
        ) {
            if (descriptor.uuid == CCCD_UUID) {
                if (value.contentEquals(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)) {
                    subscribed.add(device)
                    log("Notifications activées : ${device.address}")
                } else {
                    subscribed.remove(device)
                    log("Notifications coupées : ${device.address}")
                }
            }
            if (responseNeeded) {
                gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value)
            }
        }
    }
}
