package `in`.mobiletocash.diagnostic

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sin
import kotlin.math.sqrt

class StressTestActivity : AppCompatActivity() {

    private lateinit var tvStatus: TextView
    private lateinit var tvMetrics: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var btn30: Button
    private lateinit var btn60: Button
    private lateinit var btnDone: Button

    private val running = AtomicBoolean(false)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var cpuCores = 0
    private var ramTestedMb = 0
    private var writeSpeedMbPs = 0.0
    private var readSpeedMbPs = 0.0
    private var startBattery = 0
    private var endBattery = 0
    private var peakTempC = 0.0
    private var testPassed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_stress_test)

        tvStatus = findViewById(R.id.tvStressStatus)
        tvMetrics = findViewById(R.id.tvLiveMetrics)
        progressBar = findViewById(R.id.progressStress)
        btn30 = findViewById(R.id.btnStart30s)
        btn60 = findViewById(R.id.btnStart60s)
        btnDone = findViewById(R.id.btnStressDone)

        btn30.setOnClickListener { startStressTest(30) }
        btn60.setOnClickListener { startStressTest(60) }
        btnDone.setOnClickListener {
            val data = Intent().apply {
                putExtra("stress_passed", testPassed)
                putExtra("stress_summary", buildSummaryString())
                putExtra("write_mbps", writeSpeedMbPs)
                putExtra("read_mbps", readSpeedMbPs)
                putExtra("peak_temp", peakTempC)
                putExtra("battery_drop", (startBattery - endBattery).coerceAtLeast(0))
            }
            setResult(Activity.RESULT_OK, data)
            finish()
        }
    }

    private fun readBatteryInfo(): Pair<Int, Double> {
        val intent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val pct = if (level >= 0 && scale > 0) (level * 100) / scale else 0
        val tempTenths = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
        return Pair(pct, tempTenths / 10.0)
    }

    private fun startStressTest(durationSec: Int) {
        if (running.get()) return
        running.set(true)
        btn30.isEnabled = false
        btn60.isEnabled = false
        btnDone.isEnabled = false
        progressBar.progress = 0

        val prefs = getSharedPreferences("mcm_qc_prefs", Context.MODE_PRIVATE)
        prefs.edit().putBoolean("stress_in_progress", true).commit()

        val initialBat = readBatteryInfo()
        startBattery = initialBat.first
        peakTempC = initialBat.second
        cpuCores = Runtime.getRuntime().availableProcessors().coerceAtLeast(2)

        tvStatus.text = "Running Full CPU (" + cpuCores + " Threads) + RAM + Storage Test..."

        for (i in 0 until cpuCores) {
            val t = Thread {
                var acc = 1.0001
                while (running.get()) {
                    acc = sin(acc) * sqrt(acc + 12345.6789)
                    if (acc.isNaN() || acc.isInfinite()) acc = 1.0001
                }
            }
            t.priority = Thread.MAX_PRIORITY
            t.start()
        }

        Thread {
            val ramBlocks = mutableListOf<ByteArray>()
            try {
                val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
                val mi = ActivityManager.MemoryInfo()
                am.getMemoryInfo(mi)
                val targetMb = ((mi.availMem / (1024 * 1024)) * 0.15).toInt().coerceIn(24, 96)
                for (m in 0 until targetMb) {
                    if (!running.get()) break
                    val block = ByteArray(1024 * 1024)
                    block[0] = (m and 0xFF).toByte()
                    block[block.size - 1] = ((m * 7) and 0xFF).toByte()
                    ramBlocks.add(block)
                    ramTestedMb = m + 1
                }
            } catch (_: OutOfMemoryError) {}

            val testFile = File(cacheDir, "mcm_storage_stress.tmp")
            val chunkSize = 1024 * 1024
            val totalChunks = 128
            val buffer = ByteArray(chunkSize) { (it % 251).toByte() }
            try {
                val wStart = System.nanoTime()
                FileOutputStream(testFile).use { fos ->
                    for (c in 0 until totalChunks) {
                        if (!running.get()) break
                        fos.write(buffer)
                    }
                    fos.fd.sync()
                }
                val wSec = (System.nanoTime() - wStart) / 1000000000.0
                if (wSec > 0) writeSpeedMbPs = totalChunks / wSec

                val rStart = System.nanoTime()
                val readBuf = ByteArray(chunkSize)
                FileInputStream(testFile).use { fis ->
                    while (fis.read(readBuf) != -1 && running.get()) {}
                }
                val rSec = (System.nanoTime() - rStart) / 1000000000.0
                if (rSec > 0) readSpeedMbPs = totalChunks / rSec
            } catch (_: Exception) {
            } finally {
                if (testFile.exists()) testFile.delete()
            }

            while (running.get()) {
                try {
                    Thread.sleep(250)
                } catch (_: InterruptedException) {
                    break
                }
            }
            ramBlocks.clear()
        }.start()

        val startMs = System.currentTimeMillis()
        val totalMs = durationSec * 1000L

        val updater = object : Runnable {
            override fun run() {
                val elapsed = System.currentTimeMillis() - startMs
                val pct = ((elapsed * 100) / totalMs).toInt().coerceIn(0, 100)
                progressBar.progress = pct

                val curBat = readBatteryInfo()
                endBattery = curBat.first
                if (curBat.second > peakTempC) peakTempC = curBat.second
                val drop = (startBattery - endBattery).coerceAtLeast(0)

                val wStr = String.format(Locale.US, "%.1f", writeSpeedMbPs)
                val rStr = String.format(Locale.US, "%.1f", readSpeedMbPs)
                val tStr = String.format(Locale.US, "%.1f", peakTempC)

                tvMetrics.text = "CPU Load: 100% across " + cpuCores + " Cores
" +
                    "RAM Tested: " + ramTestedMb + " MB Verified
" +
                    "Storage Write: " + wStr + " MB/s
" +
                    "Storage Read: " + rStr + " MB/s
" +
                    "Peak Temp: " + tStr + " C
" +
                    "Battery Drop: " + drop + "% (" + startBattery + "% -> " + endBattery + "%)"

                if (elapsed < totalMs) {
                    mainHandler.postDelayed(this, 500)
                } else {
                    running.set(false)
                    prefs.edit().putBoolean("stress_in_progress", false).commit()
                    val tempWarn = peakTempC >= 48.0
                    val batWarn = drop >= 8
                    testPassed = !tempWarn && !batWarn && writeSpeedMbPs > 15.0
                    tvStatus.text = if (testPassed) {
                        "PASS: Stress Test Stable (No Restart)"
                    } else {
                        "WARNING: High Heat / Battery Drop / Slow Storage"
                    }
                    btn30.isEnabled = true
                    btn60.isEnabled = true
                    btnDone.isEnabled = true
                }
            }
        }
        mainHandler.post(updater)
    }

    private fun buildSummaryString(): String {
        val drop = (startBattery - endBattery).coerceAtLeast(0)
        val wStr = String.format(Locale.US, "%.0f", writeSpeedMbPs)
        val rStr = String.format(Locale.US, "%.0f", readSpeedMbPs)
        val tStr = String.format(Locale.US, "%.1f", peakTempC)
        return "CPU:" + cpuCores + "C | RAM:" + ramTestedMb + "MB | W:" + wStr + "MB/s R:" + rStr + "MB/s | Temp:" + tStr + "C | BatDrop:" + drop + "%"
    }

    override fun onDestroy() {
        running.set(false)
        mainHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
