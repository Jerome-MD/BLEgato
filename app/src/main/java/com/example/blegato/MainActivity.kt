package com.example.blegato

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

// Services et caractéristiques MIDI over Bluetooth LE (spécification Bluetooth SIG)
private const val UUID_SERVICE_MIDI = "03b80e5a-ede8-4b33-a751-6ce34ec4c700"
private const val UUID_CHAR_MIDI = "7772e5db-3868-4112-a1a9-f2669d106bf3"

private val PROGRAM_PIANO = 0
private val PROGRAM_VIOLON = 40
private val CANAL_MIDI = 0 // canal 1 (0-indexé)
private val DEBOUNCE_MS = 800L // anti-rebond entre deux mouvements

enum class ModeCalib { AUCUN, ATTENTE_HAUT, ATTENTE_BAS }
enum class Cote { HAUT, BAS, INDETERMINE }

class MainActivity : AppCompatActivity(), SensorEventListener {

    private lateinit var sensorManager: SensorManager
    private lateinit var rotationSensor: Sensor
    private lateinit var bluetoothAdapter: BluetoothAdapter
    private lateinit var scanner: BluetoothLeScanner
    private val handler = Handler(Looper.getMainLooper())

    private var gatt: BluetoothGatt? = null
    private var caracteristiqueMidi: BluetoothGattCharacteristic? = null

    private var refHaut: FloatArray? = null // quaternion de référence (paume haut)
    private var refBas: FloatArray? = null // quaternion de référence (paume bas)
    private var modeCalib: ModeCalib = ModeCalib.AUCUN
    private var coteDernier: Cote? = null
    private var dernierEnvoiMs: Long = 0
    private var dernierProgramme: Int = PROGRAM_PIANO

    private lateinit var tvStatus: TextView
    private lateinit var btnHaut: Button
    private lateinit var btnBas: Button
    private lateinit var btnTest: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.MATCH_PARENT
            )
        }
        tvStatus = TextView(this).apply {
            text = "BLEgato — initialisation"
            textSize = 20f
            gravity = android.view.Gravity.CENTER
        }
        btnHaut = Button(this).apply { text = "1. Calibrer paume vers le HAUT" }
        btnBas = Button(this).apply { text = "2. Calibrer paume vers le BAS" }
        btnTest = Button(this).apply { text = "Test MIDI piano/violon" }

        root.addView(tvStatus)
        root.addView(btnHaut)
        root.addView(btnBas)
        root.addView(btnTest)
        setContentView(root)

        sensorManager = getSystemService(SENSOR_SERVICE) as SensorManager
        rotationSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
            ?: throw RuntimeException("Capteur TYPE_ROTATION_VECTOR indisponible")
        bluetoothAdapter = BluetoothAdapter.getDefaultAdapter()!!
        scanner = bluetoothAdapter.bluetoothLeScanner

        demanderPermissions()

        btnHaut.setOnClickListener {
            modeCalib = ModeCalib.ATTENTE_HAUT
            tvStatus.text = "Gardez la montre paume vers le HAUT, avant-bras horizontal…"
        }
        btnBas.setOnClickListener {
            modeCalib = ModeCalib.ATTENTE_BAS
            tvStatus.text = "Gardez la montre paume vers le BAS, avant-bras horizontal…"
        }
        btnTest.setOnClickListener {
            alternerInstrument()
        }
    }

    private fun demanderPermissions() {
        val perms = arrayOf(
            android.Manifest.permission.BLUETOOTH_CONNECT,
            android.Manifest.permission.BLUETOOTH_SCAN,
            android.Manifest.permission.ACCESS_FINE_LOCATION
        )
        ActivityCompat.requestPermissions(this, perms, 1)
        if (bluetoothAdapter.isEnabled) {
            demarrerScan()
        }
    }

    private fun demarrerScan() {
        val filtre = ScanFilter.Builder()
            .setServiceUuid(ParcelUuid(java.util.UUID.fromString(UUID_SERVICE_MIDI)))
            .build()
        val reglages = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        scanner.startScan(listOf(filtre), reglages, object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val appareil = result.device
                val nom = (appareil.name ?: "").lowercase()
                // Filtre large : adaptez si vous connaissez l'adresse MAC du Pi
                if (nom.contains("blegato") || nom.contains("pi") || nom.contains("raspberry")) {
                    scanner.stopScan(this)
                    connecter(appareil)
                }
            }
        })
        // Relance le scan au bout de 5 s si toujours pas connecté
        handler.postDelayed({
            if (gatt == null) demarrerScan()
        }, 5000)
    }

    private fun connecter(appareil: BluetoothDevice) {
        if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) return
        gatt = appareil.connectGatt(this, false, object : BluetoothGattCallback() {
            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    gatt.discoverServices()
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    runOnUiThread { tvStatus.text = "Déconnecté du Pi" }
                }
            }
            override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                val service = gatt.getService(java.util.UUID.fromString(UUID_SERVICE_MIDI))
                if (service != null) {
                    caracteristiqueMidi = service.getCharacteristic(java.util.UUID.fromString(UUID_CHAR_MIDI))
                    runOnUiThread { tvStatus.text = "Connecté au Pi (MIDI BLE)" }
                }
            }
        })
    }

    override fun onResume() {
        super.onResume()
        sensorManager.registerListener(this, rotationSensor, SensorManager.SENSOR_DELAY_GAME)
        if (gatt == null) demarrerScan()
    }

    override fun onPause() {
        super.onPause()
        sensorManager.unregisterListener(this)
    }

    override fun onDestroy() {
        super.onDestroy()
        gatt?.close()
        gatt = null
        handler.removeCallbacksAndMessages(null)
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_ROTATION_VECTOR) return
        val q = event.values // x, y, z, w (quaternion d'orientation absolue)

        when (modeCalib) {
            ModeCalib.ATTENTE_HAUT -> {
                refHaut = q.copyOf()
                modeCalib = ModeCalib.AUCUN
                runOnUiThread { tvStatus.text = "Référence HAUT enregistrée" }
            }
            ModeCalib.ATTENTE_BAS -> {
                refBas = q.copyOf()
                modeCalib = ModeCalib.AUCUN
                runOnUiThread { tvStatus.text = "Référence BAS enregistrée" }
            }
            ModeCalib.AUCUN -> {
                if (refHaut == null || refBas == null) return
                val dHaut = distanceQuaternion(q, refHaut!!)
                val dBas = distanceQuaternion(q, refBas!!)
                val cote = if (dHaut < dBas) Cote.HAUT else Cote.BAS

                if (coteDernier != null && cote != coteDernier!!) {
                    val maintenant = System.currentTimeMillis()
                    if (maintenant - dernierEnvoiMs >= DEBOUNCE_MS) {
                        alternerInstrument()
                        dernierEnvoiMs = maintenant
                    }
                }
                coteDernier = cote
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {}

    private fun distanceQuaternion(a: FloatArray, b: FloatArray): Float {
        val produit = a[0] * b[0] + a[1] * b[1] + a[2] * b[2] + a[3] * b[3]
        return 1f - Math.abs(produit)
    }

    private fun alternerInstrument() {
        val programme = if (dernierProgramme == PROGRAM_PIANO) PROGRAM_VIOLON else PROGRAM_PIANO
        envoyerMidi(0xC0 or CANAL_MIDI, programme, 0)
        dernierProgramme = programme
        runOnUiThread {
            tvStatus.text = "MIDI: ${if (programme == PROGRAM_PIANO) "piano" else "violon"} ($programme)"
        }
    }

    private fun envoyerMidi(status: Int, data1: Int, data2: Int) {
        val c = caracteristiqueMidi ?: return
        val paquet = byteArrayOf(
            0x00, // header MIDI BLE : timestamp immédiat
            status.toByte(),
            data1.toByte(),
            data2.toByte()
        )
        c.value = paquet
        c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) {
            gatt?.writeCharacteristic(c)
        }
    }
}
