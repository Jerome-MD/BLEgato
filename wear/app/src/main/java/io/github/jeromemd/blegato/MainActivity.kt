package io.github.jeromemd.blegato

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
/**
 * BLEgato — Wear OS : v0.4, déclenchement par seuil unique + sensibilité réglable.
 *
 * Une seule référence de calibration est enregistrée. Si la distance entre le quaternion
 * mesuré et la référence est inférieure au seuil (réglable), le programme MIDI courant
 * est envoyé. Le geste : paume vers le BAS (repos piano) -> déclenchement au retour vers
 * la position calibrée. Seuil réglable par l'utilisateur. Temps mort de 2s après calibration
 * pour éviter les faux déclenchements.
 *
 * La montre est un SERVEUR GATT BLE MIDI ; le Pi (central) reçoit les notifications.
 */
class MainActivity : Activity(), SensorEventListener {

    companion object {
        // Canal MIDI (0 = canal 1) et numéros de Program Change des instruments : à adapter
        const val MIDI_CHANNEL = 0
        // Liste d'instruments MIDI (numéros et emojis à adapter sur le terrain)
        val INSTRUMENTS = intArrayOf(40, 66, 10)
        val INSTRUMENT_LABELS = arrayOf("🎻 Violon (40)", "🎷 Sax (66)", "🔔 Bells (10)")
        const val DEBOUNCE_MS = 800L // anti-rebond entre deux mouvements
        const val CALIB_GRACE_MS = 2000L // temps mort après calibration (aucun déclenchement)
        const val SEUIL_MIN = 0.05f
        const val SEUIL_MAX = 0.50f
        const val SEUIL_STEP = 0.05f
        const val VERSION = "0.4"
    }

    // --- Capteur de rotation (montre) ---
    private lateinit var sensorManager: SensorManager
    private lateinit var rotationSensor: Sensor

    // --- Serveur GATT BLE MIDI (la montre émet, le Pi reçoit) ---
    private var server: BleMidiServer? = null

    // --- Référence de calibration (quaternion absolu) ---
    private var ref: FloatArray? = null      // référence unique (quaternion absolu)

    // --- Détection à seuil unique (v0.4) ---
    private var dernierEnvoiMs: Long = 0
    private var dernierProgramme: Int = 0 // 0 = piano, alterne avec instrument en cours
    private var indexInstrument: Int = 0
    private var seuil: Float = 0.15f // distance quaternion max pour déclencher (réglable)
    private var estArme: Boolean = true // vrai = prêt à détecter ; faux = faut sortir de la zone

    // --- Calibration en cours ---
    private enum class ModeCalib { AUCUN, ATTENTE_REF }
    private var modeCalib: ModeCalib = ModeCalib.AUCUN
    private var calibGraceUntilMs: Long = 0 // jusqu'à quand aucun déclenchement après calibration

    // --- UI ---
    private lateinit var statusView: TextView
    private lateinit var btnInstrument: Button
    private lateinit var btnSensibility: Button
    private val lines = ArrayDeque<String>()

    private val requiredPermissions = arrayOf(
        Manifest.permission.BLUETOOTH_ADVERTISE,
        Manifest.permission.BLUETOOTH_CONNECT,
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        sensorManager = getSystemService(SENSOR_SERVICE) as SensorManager
        rotationSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
            ?: throw RuntimeException("Capteur TYPE_ROTATION_VECTOR indisponible")

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(30), dp(34), dp(30), dp(34))
        }
        val params = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )

        val btnCalib = Button(this).apply {
            text = "Calibrer"
            setOnClickListener { demandeCalib() }
        }
        this.btnInstrument = Button(this).apply {
            text = INSTRUMENT_LABELS[0]
            setOnClickListener { prochainInstrument() }
        }
        this.btnSensibility = Button(this).apply {
            text = "Seuil: ${"%.2f".format(seuil)}"
            setOnClickListener { ajusterSeuil() }
        }

        statusView = TextView(this).apply {
            textSize = 11f
            gravity = Gravity.CENTER
            text = "BLEgato v$VERSION — Mode 2 (pronosupination)"
        }

        layout.addView(btnCalib, params)
        layout.addView(btnInstrument, params)
        layout.addView(btnSensibility, params)
        layout.addView(statusView, params)
        setContentView(ScrollView(this).apply { addView(layout) })

        demanderPermissions()
    }

    private fun demandeCalib() {
        modeCalib = ModeCalib.ATTENTE_REF
        runOnUiThread { appendLog("Position : paume vers le BAS, avant-bras horizontal…") }
    }

    private fun ajusterSeuil() {
        seuil = (seuil + SEUIL_STEP).coerceIn(SEUIL_MIN, SEUIL_MAX)
        if (seuil >= SEUIL_MAX) seuil = SEUIL_MIN // boucle
        runOnUiThread {
            btnSensibility.text = "Seuil: ${"%.2f".format(seuil)}"
            appendLog("Seuil → ${"%.2f".format(seuil)}")
        }
    }

    private fun demanderPermissions() {
        val perms = arrayOf(
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.BLUETOOTH_ADVERTISE,
        )
        requestPermissions(perms, 1)
        if (hasPermissions()) startServer()
    }

    private fun hasPermissions(): Boolean =
        Build.VERSION.SDK_INT < 31 ||
            requiredPermissions.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    private fun startServer() {
        if (server != null) return
        server = BleMidiServer(applicationContext) { msg -> runOnUiThread { appendLog(msg) } }
        server?.start()
    }

    override fun onStart() {
        super.onStart()
        if (hasPermissions()) startServer()
    }

    override fun onStop() {
        server?.stop()
        server = null
        super.onStop()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (hasPermissions()) startServer() else appendLog("Permissions Bluetooth refusées")
    }

    override fun onResume() {
        super.onResume()
        sensorManager.registerListener(this, rotationSensor, SensorManager.SENSOR_DELAY_GAME)
    }

    override fun onPause() {
        super.onPause()
        sensorManager.unregisterListener(this)
    }

    override fun onDestroy() {
        super.onDestroy()
        server?.stop()
        server = null
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_ROTATION_VECTOR) return
        val q = event.values // x, y, z, w (quaternion d'orientation absolue)

        // --- Calibration de la référence unique ---
        when (modeCalib) {
            ModeCalib.ATTENTE_REF -> {
                ref = q.copyOf()
                modeCalib = ModeCalib.AUCUN
                calibGraceUntilMs = System.currentTimeMillis() + CALIB_GRACE_MS
                runOnUiThread { appendLog("Réf enregistrée — ${CALIB_GRACE_MS/1000}s de repos…") }
            }
            ModeCalib.AUCUN -> {
                if (ref == null) return

                // Temps mort après calibration : aucun déclenchement
                val maintenant = System.currentTimeMillis()
                if (maintenant < calibGraceUntilMs) return

                val d = distanceQuaternion(q, ref!!)

                // Réarmer quand on sort de la zone de détection
                if (!estArme && d >= seuil) {
                    estArme = true
                    runOnUiThread { appendLog("Réarmé") }
                    return
                }

                // Déclencher uniquement si armé et proche de la référence
                if (estArme && d < seuil) {
                    if (maintenant - dernierEnvoiMs >= DEBOUNCE_MS) {
                        envoyerProgrammeActuel()
                        dernierEnvoiMs = maintenant
                        estArme = false // désarmé : faut sortir de la zone pour réarmer
                    }
                    runOnUiThread { appendLog("Déclenchement (d=%.2f)".format(d)) }
                }
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {}

    private fun distanceQuaternion(a: FloatArray, b: FloatArray): Float {
        val produit = a[0] * b[0] + a[1] * b[1] + a[2] * b[2] + a[3] * b[3]
        return 1f - Math.abs(produit)
    }

    private fun envoyerProgrammeActuel() {
        // Alterne piano (0) ↔ instrument en cours
        val programme = if (dernierProgramme == 0) {
            INSTRUMENTS[indexInstrument]
        } else {
            0
        }
        val ok = server?.sendProgramChange(MIDI_CHANNEL, programme) ?: false
        dernierProgramme = programme
        runOnUiThread {
            appendLog(
                if (ok) "MIDI : PC $programme"
                else "MIDI non envoyé (aucun abonné)"
            )
        }
    }

    private fun prochainInstrument() {
        indexInstrument = (indexInstrument + 1) % INSTRUMENTS.size
        runOnUiThread {
            btnInstrument.text = INSTRUMENT_LABELS[indexInstrument]
            appendLog("Instrument : ${INSTRUMENT_LABELS[indexInstrument]}")
        }
    }

    private fun appendLog(message: String) {
        lines.addLast(message)
        while (lines.size > 6) lines.removeFirst()
        statusView.text = lines.joinToString("\n")
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
