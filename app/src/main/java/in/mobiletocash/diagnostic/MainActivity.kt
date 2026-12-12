package `in`.mobiletocash.diagnostic

import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.hardware.Sensor
import android.hardware.SensorManager
import android.hardware.camera2.CameraManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.StatFs
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.MediaStore
import android.telephony.TelephonyManager
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.biometric.BiometricManager
import androidx.core.app.ActivityCompat
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private val FIRESTORE_URL = "https://firestore.googleapis.com/v1/projects/mobiletocash-3b1fc/databases/(default)/documents/mcm_qc_reports"

    private val testResults = linkedMapOf(
        "Touch Screen" to "PENDING",
        "Display Colors" to "PENDING",
        "Speaker & Earpiece" to "PENDING",
        "Microphone" to "PENDING",
        "Vibration Motor" to "PENDING",
        "Flashlight (Torch)" to "PENDING",
        "Back & Front Camera" to "PENDING",
        "Wi-Fi / BT / SIM" to "PENDING",
        "Volume Buttons" to "PENDING",
        "Sensors & Biometric" to "PENDING",
        "Heavy Stress Test" to "PENDING"
    )

    private val badgeViews = mutableMapOf<String, TextView>()
    private var stressDetails = "Not Tested"
    private var restartedDuringStress = false

    private lateinit var etOrderId: EditText
    private lateinit var etImei: EditText
    private lateinit var tvSpecs: TextView
    private lateinit var tvStressSummary: TextView
    private lateinit var crashAlertCard: LinearLayout

    private var waitingForButtons = false
    private var volUpPressed = false
    private var volDownPressed = false
    private var buttonDialog: AlertDialog? = null

    private val touchLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        updateTestStatus("Touch Screen", if (res.resultCode == Activity.RESULT_OK) "PASS" else "FAIL")
    }

    private val displayLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        updateTestStatus("Display Colors", if (res.resultCode == Activity.RESULT_OK) "PASS" else "FAIL")
    }

    private val stressLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode == Activity.RESULT_OK && res.data != null) {
            val passed = res.data!!.getBooleanExtra("stress_passed", false)
            stressDetails = res.data!!.getStringExtra("stress_summary") ?: "Completed"
            val prefix = if (passed) "PASS: " else "CHECK: "
            tvStressSummary.text = prefix + stressDetails
            updateTestStatus("Heavy Stress Test", if (passed) "PASS" else "FAIL")
        }
    }

    private val cameraLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        AlertDialog.Builder(this)
            .setTitle("Camera Check")
            .setMessage("Did both Back & Front cameras focus and preview clearly?")
            .setPositiveButton("Pass") { _, _ -> updateTestStatus("Back & Front Camera", "PASS") }
            .setNegativeButton("Fail") { _, _ -> updateTestStatus("Back & Front Camera", "FAIL") }
            .show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        etOrderId = findViewById(R.id.etOrderId)
        etImei = findViewById(R.id.etImei)
        tvSpecs = findViewById(R.id.tvDeviceSpecs)
        tvStressSummary = findViewById(R.id.tvStressSummary)
        crashAlertCard = findViewById(R.id.crashAlertCard)

        requestBasicPermissions()
        checkPreviousStressCrash()
        loadDeviceSpecs()
        buildTestsList()

        findViewById<Button>(R.id.btnDialImei).setOnClickListener {
            val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode("*#06#")))
            startActivity(intent)
        }

        findViewById<Button>(R.id.btnClearCrashFlag).setOnClickListener {
            getSharedPreferences("mcm_qc_prefs", Context.MODE_PRIVATE).edit().putBoolean("stress_in_progress", false).apply()
            crashAlertCard.visibility = View.GONE
        }

        findViewById<Button>(R.id.btnOpenStressTest).setOnClickListener {
            stressLauncher.launch(Intent(this, StressTestActivity::class.java))
        }

        findViewById<Button>(R.id.btnSyncFirebase).setOnClickListener {
            pushReportToFirebase()
        }
    }

    private fun requestBasicPermissions() {
        val perms = mutableListOf(
            Manifest.permission.CAMERA,
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.READ_PHONE_STATE
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            perms.add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        ActivityCompat.requestPermissions(this, perms.toTypedArray(), 101)
    }

    private fun checkPreviousStressCrash() {
        val prefs = getSharedPreferences("mcm_qc_prefs", Context.MODE_PRIVATE)
        if (prefs.getBoolean("stress_in_progress", false)) {
            restartedDuringStress = true
            crashAlertCard.visibility = View.VISIBLE
            stressDetails = "RESTARTED / CRASHED DURING STRESS TEST"
            tvStressSummary.text = "FAILED: Phone restarted during stress test!"
            testResults["Heavy Stress Test"] = "FAIL"
        }
    }

    private fun loadDeviceSpecs() {
        val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        val totalRamGb = String.format(Locale.US, "%.1f", mi.totalMem / (1024.0 * 1024.0 * 1024.0))

        val stat = StatFs(Environment.getDataDirectory().path)
        val totalStorageGb = String.format(Locale.US, "%.1f", (stat.blockCountLong * stat.blockSizeLong) / (1024.0 * 1024.0 * 1024.0))
        val freeStorageGb = String.format(Locale.US, "%.1f", (stat.availableBlocksLong * stat.blockSizeLong) / (1024.0 * 1024.0 * 1024.0))

        val batIntent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val batPct = if (level >= 0 && scale > 0) (level * 100) / scale else 0
        val tempC = (batIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10.0
        val voltageMv = batIntent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) ?: 0
        val healthInt = batIntent?.getIntExtra(BatteryManager.EXTRA_HEALTH, BatteryManager.BATTERY_HEALTH_UNKNOWN)
        val healthStr = when (healthInt) {
            BatteryManager.BATTERY_HEALTH_GOOD -> "Good"
            BatteryManager.BATTERY_HEALTH_OVERHEAT -> "Overheat"
            BatteryManager.BATTERY_HEALTH_DEAD -> "Dead"
            else -> "Normal"
        }
        val statusInt = batIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val isCharging = statusInt == BatteryManager.BATTERY_STATUS_CHARGING || statusInt == BatteryManager.BATTERY_STATUS_FULL
        val cores = Runtime.getRuntime().availableProcessors()

        val line1 = "Model: " + Build.MANUFACTURER.uppercase(Locale.US) + " " + Build.MODEL
        val line2 = "Android: " + Build.VERSION.RELEASE + " (SDK " + Build.VERSION.SDK_INT + ") | CPU: " + cores + " Cores"
        val line3 = "RAM: " + totalRamGb + " GB | Storage: " + freeStorageGb + " GB Free / " + totalStorageGb + " GB Total"
        val line4 = "Battery: " + batPct + "% (" + healthStr + ") | Temp: " + tempC + " C | " + voltageMv + "mV | Charging: " + (if (isCharging) "YES" else "NO")

        tvSpecs.text = line1 + "\n" + line2 + "\n" + line3 + "\n" + line4
    }

    private fun buildTestsList() {
        val container = findViewById<LinearLayout>(R.id.testsListContainer)
        container.removeAllViews()

        for ((name, status) in testResults) {
            if (name == "Heavy Stress Test") continue
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(16, 18, 16, 18)
                setBackgroundColor(Color.parseColor("#0F172A"))
                val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                lp.bottomMargin = 10
                layoutParams = lp
            }

            val title = TextView(this).apply {
                text = name
                setTextColor(Color.WHITE)
                textSize = 14f
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }

            val badge = TextView(this).apply {
                text = status
                textSize = 11f
                setPadding(18, 8, 18, 8)
                setTextColor(Color.WHITE)
                setBackgroundColor(Color.parseColor("#475569"))
            }
            badgeViews[name] = badge

            val btn = Button(this).apply {
                text = "Test"
                textSize = 12f
                setBackgroundColor(Color.parseColor("#059669"))
                setTextColor(Color.WHITE)
                val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, 96)
                lp.marginStart = 12
                layoutParams = lp
                setOnClickListener { runDiagnosticTest(name) }
            }

            row.addView(title)
            row.addView(badge)
            row.addView(btn)
            container.addView(row)
        }
    }

    private fun updateTestStatus(name: String, status: String) {
        testResults[name] = status
        badgeViews[name]?.let { badge ->
            badge.text = status
            badge.setBackgroundColor(
                when (status) {
                    "PASS" -> Color.parseColor("#059669")
                    "FAIL" -> Color.parseColor("#DC2626")
                    else -> Color.parseColor("#475569")
                }
            )
        }
    }

    private fun runDiagnosticTest(name: String) {
        when (name) {
            "Touch Screen" -> touchLauncher.launch(Intent(this, TouchTestActivity::class.java))
            "Display Colors" -> displayLauncher.launch(Intent(this, DisplayTestActivity::class.java))
            "Speaker & Earpiece" -> runSpeakerTest()
            "Microphone" -> runMicTest()
            "Vibration Motor" -> runVibrationTest()
            "Flashlight (Torch)" -> runFlashlightTest()
            "Back & Front Camera" -> {
                try {
                    cameraLauncher.launch(Intent(MediaStore.ACTION_IMAGE_CAPTURE))
                } catch (_: Exception) {
                    Toast.makeText(this, "Camera app not available", Toast.LENGTH_SHORT).show()
                }
            }
            "Wi-Fi / BT / SIM" -> runConnectivityTest()
            "Volume Buttons" -> runButtonsTest()
            "Sensors & Biometric" -> runSensorsTest()
        }
    }

    private fun runSpeakerTest() {
        try {
            val tg = ToneGenerator(AudioManager.STREAM_MUSIC, 90)
            tg.startTone(ToneGenerator.TONE_DTMF_5, 800)
        } catch (_: Exception) {}
        AlertDialog.Builder(this)
            .setTitle("Speaker & Earpiece Test")
            .setMessage("Did you hear a clear beep tone from the speaker?")
            .setPositiveButton("Yes (Pass)") { _, _ -> updateTestStatus("Speaker & Earpiece", "PASS") }
            .setNegativeButton("No (Fail)") { _, _ -> updateTestStatus("Speaker & Earpiece", "FAIL") }
            .show()
    }

    private fun runMicTest() {
        if (ActivityCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "Please grant Microphone permission", Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(this, "Say 'Hello' now (Recording 2.5s)...", Toast.LENGTH_SHORT).show()
        Thread {
            var maxAmp = 0
            try {
                val minBuf = AudioRecord.getMinBufferSize(8000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                val rec = AudioRecord(MediaRecorder.AudioSource.MIC, 8000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf)
                val buf = ShortArray(minBuf)
                rec.startRecording()
                val end = System.currentTimeMillis() + 2500
                while (System.currentTimeMillis() < end) {
                    val read = rec.read(buf, 0, buf.size)
                    for (i in 0 until read) {
                        val v = kotlin.math.abs(buf[i].toInt())
                        if (v > maxAmp) maxAmp = v
                    }
                }
                rec.stop()
                rec.release()
            } catch (_: Exception) {}
            runOnUiThread {
                val pass = maxAmp > 1200
                updateTestStatus("Microphone", if (pass) "PASS" else "FAIL")
                Toast.makeText(this, "Mic Peak: " + maxAmp, Toast.LENGTH_SHORT).show()
            }
        }.start()
    }

    private fun runVibrationTest() {
        val vib = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vib.vibrate(VibrationEffect.createOneShot(500, VibrationEffect.DEFAULT_AMPLITUDE))
        } else {
            @Suppress("DEPRECATION")
            vib.vibrate(500)
        }
        AlertDialog.Builder(this)
            .setTitle("Vibration Test")
            .setMessage("Did the phone vibrate?")
            .setPositiveButton("Yes (Pass)") { _, _ -> updateTestStatus("Vibration Motor", "PASS") }
            .setNegativeButton("No (Fail)") { _, _ -> updateTestStatus("Vibration Motor", "FAIL") }
            .show()
    }

    private fun runFlashlightTest() {
        val cm = getSystemService(Context.CAMERA_SERVICE) as CameraManager
        var camId: String? = null
        try {
            camId = cm.cameraIdList.firstOrNull()
            if (camId != null) cm.setTorchMode(camId, true)
        } catch (_: Exception) {}

        AlertDialog.Builder(this)
            .setTitle("Flashlight Test")
            .setMessage("Did the back LED flashlight turn ON?")
            .setPositiveButton("Yes (Pass)") { _, _ ->
                try { if (camId != null) cm.setTorchMode(camId, false) } catch (_: Exception) {}
                updateTestStatus("Flashlight (Torch)", "PASS")
            }
            .setNegativeButton("No (Fail)") { _, _ ->
                try { if (camId != null) cm.setTorchMode(camId, false) } catch (_: Exception) {}
                updateTestStatus("Flashlight (Torch)", "FAIL")
            }
            .setCancelable(false)
            .show()
    }

    private fun runConnectivityTest() {
        val wifiMgr = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val wifiOk = wifiMgr.isWifiEnabled
        val btMgr = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        val btOk = btMgr.adapter != null
        val telMgr = getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
        val simOk = telMgr.simState == TelephonyManager.SIM_STATE_READY

        val wText = "Wi-Fi Enabled: " + (if (wifiOk) "YES" else "OFF")
        val bText = "Bluetooth Chip: " + (if (btOk) "OK" else "FAIL")
        val sText = "SIM Card Ready: " + (if (simOk) "YES" else "NO SIM")

        AlertDialog.Builder(this)
            .setTitle("Connectivity Check")
            .setMessage(wText + "\n" + bText + "\n" + sText)
            .setPositiveButton("Pass") { _, _ -> updateTestStatus("Wi-Fi / BT / SIM", "PASS") }
            .setNegativeButton("Fail") { _, _ -> updateTestStatus("Wi-Fi / BT / SIM", "FAIL") }
            .show()
    }

    private fun runButtonsTest() {
        volUpPressed = false
        volDownPressed = false
        waitingForButtons = true
        buttonDialog = AlertDialog.Builder(this)
            .setTitle("Hardware Buttons Test")
            .setMessage("Press VOLUME UP and VOLUME DOWN buttons now...")
            .setNegativeButton("Fail / Skip") { _, _ ->
                waitingForButtons = false
                updateTestStatus("Volume Buttons", "FAIL")
            }
            .setCancelable(false)
            .show()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (waitingForButtons) {
            if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
                volUpPressed = true
                Toast.makeText(this, "Volume UP Detected", Toast.LENGTH_SHORT).show()
            } else if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
                volDownPressed = true
                Toast.makeText(this, "Volume DOWN Detected", Toast.LENGTH_SHORT).show()
            }
            if (volUpPressed && volDownPressed) {
                waitingForButtons = false
                buttonDialog?.dismiss()
                updateTestStatus("Volume Buttons", "PASS")
                Toast.makeText(this, "Both Volume Buttons Passed!", Toast.LENGTH_SHORT).show()
            }
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun runSensorsTest() {
        val sm = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val hasProx = sm.getDefaultSensor(Sensor.TYPE_PROXIMITY) != null
        val hasAccel = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) != null
        val hasGyro = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null
        val bioStatus = BiometricManager.from(this).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK)
        val hasBio = bioStatus != BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE

        val pText = "Proximity: " + (if (hasProx) "OK" else "Missing")
        val aText = "Accelerometer: " + (if (hasAccel) "OK" else "Missing")
        val gText = "Gyroscope: " + (if (hasGyro) "OK" else "Missing")
        val fText = "Fingerprint/Biometric Hardware: " + (if (hasBio) "OK" else "Missing")

        AlertDialog.Builder(this)
            .setTitle("Sensors & Biometric")
            .setMessage(pText + "\n" + aText + "\n" + gText + "\n" + fText)
            .setPositiveButton("Pass") { _, _ -> updateTestStatus("Sensors & Biometric", "PASS") }
            .setNegativeButton("Fail") { _, _ -> updateTestStatus("Sensors & Biometric", "FAIL") }
            .show()
    }

    private fun pushReportToFirebase() {
        val orderId = etOrderId.text.toString().trim().ifEmpty { "QC-" + System.currentTimeMillis() }
        val imei = etImei.text.toString().trim().ifEmpty { "Not Entered" }
        val summary = testResults.entries.joinToString(" | ") { it.key + ": " + it.value }
        val passedCount = testResults.values.count { it == "PASS" }
        val failedCount = testResults.values.count { it == "FAIL" }

        Toast.makeText(this, "Uploading QC Report to Firebase...", Toast.LENGTH_SHORT).show()

        Thread {
            try {
                val fields = JSONObject().apply {
                    put("orderId", JSONObject().put("stringValue", orderId))
                    put("imei", JSONObject().put("stringValue", imei))
                    put("deviceModel", JSONObject().put("stringValue", Build.MANUFACTURER + " " + Build.MODEL))
                    put("androidVersion", JSONObject().put("stringValue", Build.VERSION.RELEASE))
                    put("specs", JSONObject().put("stringValue", tvSpecs.text.toString()))
                    put("qcSummary", JSONObject().put("stringValue", summary))
                    put("stressDetails", JSONObject().put("stringValue", stressDetails))
                    put("restartedDuringStress", JSONObject().put("booleanValue", restartedDuringStress))
                    put("passedCount", JSONObject().put("integerValue", passedCount.toString()))
                    put("failedCount", JSONObject().put("integerValue", failedCount.toString()))
                    put("timestamp", JSONObject().put("integerValue", System.currentTimeMillis().toString()))
                }
                val body = JSONObject().put("fields", fields).toString()

                val url = URL(FIRESTORE_URL + "?documentId=" + orderId)
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    setRequestProperty("Content-Type", "application/json")
                    doOutput = true
                    connectTimeout = 10000
                    readTimeout = 10000
                }
                OutputStreamWriter(conn.outputStream).use { it.write(body) }
                val code = conn.responseCode
                conn.disconnect()

                runOnUiThread {
                    if (code in 200..299) {
                        Toast.makeText(this, "QC Report (" + orderId + ") Synced to Firebase!", Toast.LENGTH_LONG).show()
                    } else {
                        Toast.makeText(this, "Sync Error (HTTP " + code + "). Check Firestore Rules.", Toast.LENGTH_LONG).show()
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(this, "Network Error: " + e.message, Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }
}
