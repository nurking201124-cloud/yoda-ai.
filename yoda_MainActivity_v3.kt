package uz.yoda.assistant

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class MainActivity : Activity() {

    private val BG = Color.parseColor("#0F172A")
    private val CARD = Color.parseColor("#1E293B")
    private val INPUT = Color.parseColor("#0F172A")
    private val TXT = Color.parseColor("#E2E8F0")
    private val MUTED = Color.parseColor("#94A3B8")
    private val GREEN = Color.parseColor("#22C55E")
    private val RED = Color.parseColor("#EF4444")
    private val BLUE = Color.parseColor("#38BDF8")
    private val GRAY = Color.parseColor("#334155")

    private lateinit var statusView: TextView
    private lateinit var toggleBtn: Button
    private lateinit var keyField: EditText
    private lateinit var logView: TextView
    private val permRows = ArrayList<Pair<String, TextView>>()

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun bg(color: Int, radius: Int): GradientDrawable {
        val g = GradientDrawable()
        g.setColor(color)
        g.cornerRadius = dp(radius).toFloat()
        return g
    }

    private fun lp(top: Int): LinearLayout.LayoutParams {
        val p = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        p.topMargin = dp(top)
        return p
    }

    private fun card(): LinearLayout {
        val l = LinearLayout(this)
        l.orientation = LinearLayout.VERTICAL
        l.background = bg(CARD, 18)
        l.setPadding(dp(16), dp(14), dp(16), dp(16))
        l.layoutParams = lp(14)
        return l
    }

    private fun label(text: String, size: Float, color: Int, bold: Boolean = false): TextView {
        val t = TextView(this)
        t.text = text
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        t.setTextColor(color)
        if (bold) t.setTypeface(null, Typeface.BOLD)
        return t
    }

    private fun button(text: String, color: Int, textColor: Int, onClick: () -> Unit): Button {
        val b = Button(this)
        b.text = text
        b.isAllCaps = false
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        b.setTextColor(textColor)
        b.background = bg(color, 14)
        b.setOnClickListener { onClick() }
        val p = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52))
        p.topMargin = dp(10)
        b.layoutParams = p
        return b
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val scroll = ScrollView(this)
        scroll.setBackgroundColor(BG)
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(18), dp(40), dp(18), dp(30))
        scroll.addView(root)

        // Sarlavha
        val title = label("YODA", 38f, TXT, true)
        title.gravity = Gravity.CENTER
        title.letterSpacing = 0.25f
        root.addView(title)
        val sub = label("Ovozli yordamchi", 14f, MUTED)
        sub.gravity = Gravity.CENTER
        root.addView(sub)

        // Holat va asosiy tugma
        val statusCard = card()
        statusView = label("", 18f, TXT, true)
        statusView.gravity = Gravity.CENTER
        statusCard.addView(statusView)
        toggleBtn = button("Ishga tushirish", GREEN, Color.parseColor("#06210F")) { toggle() }
        statusCard.addView(toggleBtn)
        root.addView(statusCard)

        // Ovoz
        val voiceCard = card()
        voiceCard.addView(label("Ovoz (Aisha)", 16f, TXT, true))
        keyField = EditText(this)
        keyField.hint = "Aisha API kaliti"
        keyField.setHintTextColor(MUTED)
        keyField.setTextColor(TXT)
        keyField.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        keyField.background = bg(INPUT, 12)
        keyField.setPadding(dp(14), dp(12), dp(14), dp(12))
        keyField.setText(getSharedPreferences("yoda", MODE_PRIVATE).getString("aikey", ""))
        keyField.layoutParams = lp(10)
        voiceCard.addView(keyField)
        voiceCard.addView(button("Ovozni sinash", GRAY, TXT) { testVoice() })
        root.addView(voiceCard)

        // Ruxsatlar
        val permCard = card()
        permCard.addView(label("Ruxsatlar", 16f, TXT, true))
        for (name in listOf("Mikrofon", "Qo'ng'iroq", "Kontaktlar", "Boshqa ilovalar ustida", "Batareya tejash o'chirilgan")) {
            val row = label("", 15f, MUTED)
            row.setPadding(0, dp(6), 0, 0)
            permCard.addView(row)
            permRows.add(Pair(name, row))
        }
        permCard.addView(button("Ruxsatlarni berish", BLUE, Color.parseColor("#06202F")) { askPermissions() })
        permCard.addView(button("Boshqa ilovalar ustida ko'rsatish", GRAY, TXT) { askOverlay() })
        permCard.addView(button("Batareya tejashni o'chirish", GRAY, TXT) { askBattery() })
        root.addView(permCard)

        // Suhbat
        val logCard = card()
        logCard.addView(label("Suhbat", 16f, TXT, true))
        logView = label("", 14f, MUTED)
        logView.setPadding(0, dp(8), 0, 0)
        logCard.addView(logView)
        root.addView(logCard)

        setContentView(scroll)
        askPermissions()
    }

    override fun onResume() {
        super.onResume()
        refresh()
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

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refresh()
    }

    private fun granted(p: String): Boolean = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun refresh() {
        if (YodaService.running) {
            statusView.text = "● Ishlayapti: \"Salom Yoda\" deng"
            statusView.setTextColor(GREEN)
            toggleBtn.text = "To'xtatish"
            toggleBtn.background = bg(RED, 14)
            toggleBtn.setTextColor(Color.WHITE)
        } else {
            statusView.text = "● To'xtatilgan"
            statusView.setTextColor(MUTED)
            toggleBtn.text = "Ishga tushirish"
            toggleBtn.background = bg(GREEN, 14)
            toggleBtn.setTextColor(Color.parseColor("#06210F"))
        }
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        val states = listOf(
            granted(Manifest.permission.RECORD_AUDIO),
            granted(Manifest.permission.CALL_PHONE),
            granted(Manifest.permission.READ_CONTACTS),
            Settings.canDrawOverlays(this),
            pm.isIgnoringBatteryOptimizations(packageName)
        )
        for (i in permRows.indices) {
            val ok = states[i]
            permRows[i].second.text = (if (ok) "✓  " else "✗  ") + permRows[i].first
            permRows[i].second.setTextColor(if (ok) GREEN else RED)
        }
    }

    private fun saveKey() {
        getSharedPreferences("yoda", MODE_PRIVATE).edit()
            .putString("aikey", keyField.text.toString().trim())
            .apply()
    }

    private fun toggle() {
        if (YodaService.running) {
            stopService(Intent(this, YodaService::class.java))
            toggleBtn.postDelayed({ refresh() }, 600)
        } else {
            saveKey()
            if (!granted(Manifest.permission.RECORD_AUDIO)) {
                askPermissions()
                return
            }
            startForegroundService(Intent(this, YodaService::class.java))
            toggleBtn.postDelayed({ refresh() }, 800)
        }
    }

    private fun testVoice() {
        saveKey()
        if (!granted(Manifest.permission.RECORD_AUDIO)) {
            askPermissions()
            return
        }
        val i = Intent(this, YodaService::class.java)
        i.putExtra("say", "Assalomu alaykum, bu Gulnoza ovozi")
        startForegroundService(i)
        toggleBtn.postDelayed({ refresh() }, 800)
    }

    private fun askPermissions() {
        val perms = ArrayList<String>()
        perms.add(Manifest.permission.RECORD_AUDIO)
        perms.add(Manifest.permission.CALL_PHONE)
        perms.add(Manifest.permission.READ_CONTACTS)
        if (Build.VERSION.SDK_INT >= 33) perms.add(Manifest.permission.POST_NOTIFICATIONS)
        val missing = perms.filter { !granted(it) }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 1)
    }

    private fun askOverlay() {
        if (!Settings.canDrawOverlays(this)) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }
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
}
