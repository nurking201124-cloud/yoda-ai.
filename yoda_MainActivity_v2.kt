package uz.yoda.assistant

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class MainActivity : Activity() {

    private lateinit var keyField: EditText
    private lateinit var statusView: TextView
    private lateinit var logView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(40, 80, 40, 40)

        val title = TextView(this)
        title.text = "YODA"
        title.textSize = 34f
        title.gravity = Gravity.CENTER
        root.addView(title)

        statusView = TextView(this)
        statusView.textSize = 16f
        statusView.gravity = Gravity.CENTER
        statusView.setPadding(0, 16, 0, 16)
        root.addView(statusView)

        keyField = EditText(this)
        keyField.hint = "Aisha API kaliti (space.aisha.group)"
        keyField.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        keyField.setText(getSharedPreferences("yoda", MODE_PRIVATE).getString("aikey", ""))
        root.addView(keyField)

        val startBtn = Button(this)
        startBtn.text = "Ishga tushirish"
        startBtn.setOnClickListener { startYoda() }
        root.addView(startBtn)

        val stopBtn = Button(this)
        stopBtn.text = "To'xtatish"
        stopBtn.setOnClickListener {
            stopService(Intent(this, YodaService::class.java))
            updateStatus()
        }
        root.addView(stopBtn)

        val testBtn = Button(this)
        testBtn.text = "Ovozni sinash"
        testBtn.setOnClickListener {
            getSharedPreferences("yoda", MODE_PRIVATE).edit()
                .putString("aikey", keyField.text.toString().trim())
                .apply()
            val i = Intent(this, YodaService::class.java)
            i.putExtra("say", "Assalomu alaykum, bu Gulnoza ovozi")
            startForegroundService(i)
        }
        root.addView(testBtn)

        val permBtn = Button(this)
        permBtn.text = "Ruxsatlarni berish"
        permBtn.setOnClickListener { askPermissions() }
        root.addView(permBtn)

        val overlayBtn = Button(this)
        overlayBtn.text = "Boshqa ilovalar ustida ko'rsatish (ilova ochish uchun)"
        overlayBtn.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            }
        }
        root.addView(overlayBtn)

        val batBtn = Button(this)
        batBtn.text = "Batareya tejashni o'chirish (fonda ishlashi uchun)"
        batBtn.setOnClickListener { askBattery() }
        root.addView(batBtn)

        logView = TextView(this)
        logView.textSize = 14f
        logView.setTextColor(Color.DKGRAY)
        val scroll = ScrollView(this)
        scroll.setPadding(0, 24, 0, 0)
        scroll.addView(logView)
        root.addView(scroll)

        setContentView(root)
        askPermissions()
    }

    override fun onResume() {
        super.onResume()
        updateStatus()
        synchronized(YodaService.logs) {
            logView.text = YodaService.logs.joinToString("\n")
        }
        YodaService.logCallback = { s ->
            runOnUiThread { logView.text = s + "\n" + logView.text }
        }
    }

    override fun onPause() {
        YodaService.logCallback = null
        super.onPause()
    }

    private fun updateStatus() {
        statusView.text = if (YodaService.running) "Ishlayapti: 'Salom Yoda' deng" else "To'xtatilgan"
    }

    private fun askPermissions() {
        val perms = ArrayList<String>()
        perms.add(Manifest.permission.RECORD_AUDIO)
        perms.add(Manifest.permission.CALL_PHONE)
        perms.add(Manifest.permission.READ_CONTACTS)
        if (Build.VERSION.SDK_INT >= 33) perms.add(Manifest.permission.POST_NOTIFICATIONS)
        val missing = perms.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 1)
    }

    private fun askBattery() {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        if (!pm.isIgnoringBatteryOptimizations(packageName)) {
            try {
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
            } catch (e: Exception) {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }
    }

    private fun startYoda() {
        getSharedPreferences("yoda", MODE_PRIVATE).edit()
            .putString("aikey", keyField.text.toString().trim())
            .apply()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            askPermissions()
            return
        }
        startForegroundService(Intent(this, YodaService::class.java))
        statusView.text = "Ishga tushmoqda..."
        statusView.postDelayed({ updateStatus() }, 800)
    }
}
