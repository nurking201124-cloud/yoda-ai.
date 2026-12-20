package uz.yoda.assistant

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.ToneGenerator
import android.media.MediaPlayer
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.ContactsContract
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.telecom.TelecomManager
import android.widget.Toast
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.Executors

class YodaService : Service() {

    companion object {
        const val NOM = "Nurfayz"
        const val CHANNEL_ID = "yoda_channel"
        val logs = ArrayList<String>()
        var logCallback: ((String) -> Unit)? = null
        @Volatile
        var running = false

        fun addLog(s: String) {
            synchronized(logs) {
                logs.add(0, s)
                if (logs.size > 40) logs.removeAt(logs.size - 1)
            }
            Handler(Looper.getMainLooper()).post { logCallback?.invoke(s) }
        }
    }

    private data class Cmd(val name: String, val text: String = "")

    private val main = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var player: MediaPlayer? = null
    private var speaking = false
    private var stopped = false
    private var activeUntil = 0L
    private var torchId: String? = null
    @Volatile
    private var lastHttp = 0
    private var ttsReady = false

    private val restartRunnable = Runnable { listen() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        tts = TextToSpeech(this, TextToSpeech.OnInitListener { status ->
            if (status == TextToSpeech.SUCCESS) {
                ttsReady = true
                var r = tts?.setLanguage(Locale("uz"))
                if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
                    addLog("Telefonda o'zbekcha ovoz yo'q, turkcha ishlatiladi")
                    r = tts?.setLanguage(Locale("tr"))
                    if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
                        addLog("Turkcha ham yo'q, standart til ishlatiladi")
                    }
                }
            } else {
                addLog("Telefonda matn o'qish (TTS) xizmati ishga tushmadi")
            }
        })
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) { main.post { speechFinished() } }
            override fun onError(utteranceId: String?) { main.post { speechFinished() } }
        })
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Yoda", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("Yoda eshityapti")
            .setContentText("\"Salom Yoda\" deng")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(1, n)
        }

        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            addLog("Telefonda ovozni tanish xizmati yo'q (Google ilovasini o'rnating)")
            stopSelf()
            return START_NOT_STICKY
        }
        stopped = false
        if (!running) addLog("Yoda ishga tushdi")
        running = true
        ensureRecognizer()
        val sayText = intent?.getStringExtra("say")
        if (sayText != null) say(sayText) else listen()
        return START_STICKY
    }

    override fun onDestroy() {
        stopped = true
        running = false
        main.removeCallbacksAndMessages(null)
        try { recognizer?.destroy() } catch (e: Exception) {}
        recognizer = null
        try { player?.release() } catch (e: Exception) {}
        player = null
        try { tts?.shutdown() } catch (e: Exception) {}
        executor.shutdownNow()
        setTorch(false)
        addLog("Yoda to'xtadi")
        super.onDestroy()
    }

    /* ---------- ESHITISH ---------- */

    private fun ensureRecognizer() {
        if (recognizer == null) {
            recognizer = SpeechRecognizer.createSpeechRecognizer(this)
            recognizer?.setRecognitionListener(listener)
        }
    }

    private fun listen() {
        if (stopped || speaking) return
        ensureRecognizer()
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "uz-UZ")
        i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
        try {
            recognizer?.startListening(i)
        } catch (e: Exception) {
            addLog("Eshitish xatosi: " + e.message)
            restart(1500)
        }
    }

    private fun restart(delay: Long) {
        main.removeCallbacks(restartRunnable)
        if (!stopped) main.postDelayed(restartRunnable, delay)
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onPartialResults(partialResults: Bundle?) {}
        override fun onEvent(eventType: Int, params: Bundle?) {}

        override fun onError(error: Int) {
            if (speaking || stopped) return
            when (error) {
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                    addLog("Mikrofon ruxsati yo'q")
                    stopSelf()
                }
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_CLIENT -> {
                    try { recognizer?.destroy() } catch (e: Exception) {}
                    recognizer = null
                    restart(1200)
                }
                else -> restart(400)
            }
        }

        override fun onResults(results: Bundle?) {
            val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            if (!list.isNullOrEmpty()) handle(list)
            if (!speaking) restart(300)
        }
    }

    /* ---------- MATNNI TUSHUNISH ---------- */

    private val CYR = mapOf(
        'а' to "a", 'б' to "b", 'в' to "v", 'г' to "g", 'д' to "d", 'е' to "e", 'ё' to "yo", 'ж' to "j",
        'з' to "z", 'и' to "i", 'й' to "y", 'к' to "k", 'л' to "l", 'м' to "m", 'н' to "n", 'о' to "o",
        'п' to "p", 'р' to "r", 'с' to "s", 'т' to "t", 'у' to "u", 'ф' to "f", 'х' to "x", 'ц' to "s",
        'ч' to "ch", 'ш' to "sh", 'щ' to "sh", 'ъ' to "", 'ь' to "", 'ы' to "i", 'э' to "e", 'ю' to "yu",
        'я' to "ya", 'ў' to "o", 'қ' to "q", 'ғ' to "g", 'ҳ' to "h"
    )

    private fun norm(s: String): String {
        val sb = StringBuilder()
        for (ch in s.lowercase(Locale.ROOT)) {
            val m = CYR[ch]
            if (m != null) sb.append(m) else sb.append(ch)
        }
        return sb.toString()
            .replace(Regex("[’ʻ‘`´ʼ']"), "")
            .replace(Regex("[^\\p{L}\\p{N}\\s-]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun lev(a: String, b: String): Int {
        val d = Array(a.length + 1) { IntArray(b.length + 1) }
        for (i in 0..a.length) d[i][0] = i
        for (j in 0..b.length) d[0][j] = j
        for (i in 1..a.length) {
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                d[i][j] = minOf(d[i - 1][j] + 1, d[i][j - 1] + 1, d[i - 1][j - 1] + cost)
            }
        }
        return d[a.length][b.length]
    }

    private fun wordMatch(w: String, s: String): Boolean {
        if (w.contains(s)) return true
        if (s.length >= 5 && w.length >= s.length - 1) {
            return lev(w.substring(0, minOf(s.length, w.length)), s) <= 1
        }
        return false
    }

    private fun has(t: String, stems: List<String>): Boolean {
        return t.split(" ").any { w -> stems.any { s -> wordMatch(w, s) } }
    }

    private fun isWake(t: String): Boolean {
        val c = t.replace(" ", "")
        return listOf("yoda", "yuda", "ioda", "yodo", "yodda").any { c.contains(it) }
    }

    private val APPS = mapOf(
        "telegram" to "org.telegram.messenger",
        "vatsap" to "com.whatsapp",
        "whatsapp" to "com.whatsapp",
        "instagram" to "com.instagram.android",
        "youtube" to "com.google.android.youtube",
        "yutub" to "com.google.android.youtube",
        "facebook" to "com.facebook.katana",
        "chrome" to "com.android.chrome"
    )

    private fun findCommand(t: String): Cmd? {
        if (has(t, listOf("chiroq", "chirog", "fonar", "svet", "lampa"))) {
            if (has(t, listOf("ochir", "uchir", "yop"))) return Cmd("torch_off")
            if (has(t, listOf("yoq", "yondir"))) return Cmd("torch_on")
            return Cmd("torch_ask")
        }
        if (has(t, listOf("xayr", "hayr", "sogbol"))) return Cmd("bye")
        if (has(t, listOf("yordam")) || t.contains("nima qila")) return Cmd("help")
        if (has(t, listOf("qongiroq", "qongirok", "kongiroq", "zvonok", "chaqir")) || t.contains("telefon qil")) return Cmd("call", t)
        if (has(t, listOf("batarey", "zaryad"))) return Cmd("battery")
        if (t.split(" ").any { it.contains("ovoz") }) {
            if (has(t, listOf("koter", "oshir", "baland", "kop"))) return Cmd("vol_up")
            if (has(t, listOf("pasay", "kamayt", "past"))) return Cmd("vol_down")
        }
        val appKey = APPS.keys.firstOrNull { t.contains(it) }
        if (appKey != null) return Cmd("app", appKey)
        if (has(t, listOf("soat", "vaqt"))) return Cmd("time")
        if (has(t, listOf("sana", "nechanchi", "bugun"))) return Cmd("date")
        return null
    }

    private fun handle(alts: List<String>) {
        val texts = alts.map { norm(it) }.filter { it.isNotEmpty() }
        if (texts.isEmpty()) return
        addLog("Eshitdim: " + texts[0])

        val wake = texts.any { isWake(it) }
        val now = System.currentTimeMillis()
        if (wake) {
            activeUntil = now + 30000
            beep()
        }
        if (!wake && now >= activeUntil) return

        val cmd = texts.firstNotNullOfOrNull { findCommand(it) }
        if (cmd == null) {
            if (wake) say("Salom, $NOM") else say("Tushunmadim. Yana aytib ko'ring")
            return
        }
        activeUntil = System.currentTimeMillis() + 30000
        runCommand(cmd)
    }

    /* ---------- BUYRUQLAR ---------- */

    private fun runCommand(c: Cmd) {
        when (c.name) {
            "torch_on" -> say(if (setTorch(true)) "Chiroq yoqildi" else "Fonarni yoqib bo'lmadi")
            "torch_off" -> say(if (setTorch(false)) "Chiroq o'chirildi" else "Fonarni o'chirib bo'lmadi")
            "torch_ask" -> say("Chiroqni yoqaymi yoki o'chiraymi")
            "call" -> doCall(c.text)
            "battery" -> {
                val bm = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
                val p = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
                say("Batareya $p foiz")
            }
            "vol_up" -> { volume(true); say("Ovoz oshirildi") }
            "vol_down" -> { volume(false); say("Ovoz pasaytirildi") }
            "app" -> openApp(c.text)
            "time" -> {
                val cal = Calendar.getInstance()
                val h = cal.get(Calendar.HOUR_OF_DAY)
                val m = cal.get(Calendar.MINUTE)
                say("Hozir soat $h" + (if (m > 0) " $m daqiqa" else ""))
            }
            "date" -> {
                val cal = Calendar.getInstance()
                val wd = listOf("yakshanba", "dushanba", "seshanba", "chorshanba", "payshanba", "juma", "shanba")
                val mo = listOf("yanvar", "fevral", "mart", "aprel", "may", "iyun", "iyul", "avgust", "sentabr", "oktabr", "noyabr", "dekabr")
                say("Bugun " + cal.get(Calendar.DAY_OF_MONTH) + " " + mo[cal.get(Calendar.MONTH)] + ", " +
                    wd[cal.get(Calendar.DAY_OF_WEEK) - 1] + ". " + cal.get(Calendar.YEAR) + " yil")
            }
            "help" -> say("Men chiroqni yoqaman, qo'ng'iroq qilaman, soat va sanani aytaman, ilovalarni ochaman")
            "bye" -> {
                activeUntil = 0L
                say("Xayr, $NOM")
            }
        }
    }

    private fun setTorch(on: Boolean): Boolean {
        return try {
            val cm = getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val id = torchId ?: cm.cameraIdList.firstOrNull {
                val ch = cm.getCameraCharacteristics(it)
                ch.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true &&
                    ch.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            }
            if (id == null) {
                false
            } else {
                torchId = id
                cm.setTorchMode(id, on)
                true
            }
        } catch (e: Exception) {
            addLog("Fonar xatosi: " + e.message)
            false
        }
    }

    private fun volume(up: Boolean) {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.adjustStreamVolume(
            AudioManager.STREAM_MUSIC,
            if (up) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER,
            AudioManager.FLAG_SHOW_UI
        )
    }

    private fun openApp(key: String) {
        val pkg = APPS[key] ?: return
        if (!Settings.canDrawOverlays(this)) {
            say("Ilovani ochish uchun, Yoda ilovasida, boshqa ilovalar ustida ko'rsatish ruxsatini bering")
            return
        }
        val i = packageManager.getLaunchIntentForPackage(pkg)
        if (i == null) {
            say("Bu ilova topilmadi")
            return
        }
        say("Ochilyapti")
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try { startActivity(i) } catch (e: Exception) { addLog("Ochib bo'lmadi: " + e.message) }
    }

    /* ---------- QO'NG'IROQ ---------- */

    private val CALL_STOP = listOf("qongir", "kongir", "zvonok", "chaqir", "telefon", "qil", "ber", "menga", "yoda", "salom", "ga", "ni")

    private val SYN = listOf(
        listOf("moma", "momam", "momo", "buvi", "buvim", "buvijon", "ona", "onam", "oyi", "oyim", "mama", "mamam", "mom", "mum", "onajon", "oyijon"),
        listOf("ota", "otam", "dada", "dadam", "papa", "otajon", "dadajon"),
        listOf("aka", "akam", "uka", "ukam", "opa", "opam", "singil", "singlim")
    )

    private fun normNumber(s: String): String {
        val d = s.replace(Regex("\\D"), "")
        if (d.length == 9) return "+998$d"
        if (d.startsWith("998")) return "+$d"
        return d
    }

    private fun resolveNumber(t: String): Pair<String, String>? {
        val digits = t.replace(Regex("\\D"), "")
        if (digits.length >= 7) return Pair(digits, normNumber(digits))
        if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            addLog("Kontaktlarga ruxsat berilmagan")
            return null
        }

        val base = ArrayList<String>()
        for (w in t.split(" ")) {
            if (w.length < 3 || CALL_STOP.any { w.startsWith(it) }) continue
            base.add(w)
            for (suf in listOf("ga", "ka", "qa", "ni", "dan")) {
                if (w.endsWith(suf)) base.add(w.dropLast(suf.length))
            }
        }
        val more = ArrayList<String>()
        for (v in base) {
            if (v.endsWith("im")) more.add(v.dropLast(2))
            if (v.endsWith("m")) more.add(v.dropLast(1))
        }
        base.addAll(more)
        val vs0 = base.filter { it.length >= 3 }.distinct()
        if (vs0.isEmpty()) return null

        val vs1 = ArrayList<String>(vs0)
        for (v in vs0) {
            for (g in SYN) if (g.contains(v)) vs1.addAll(g)
        }

        val people = ArrayList<Pair<String, String>>()
        val cur = contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER),
            null, null, null
        )
        cur?.use {
            while (it.moveToNext()) {
                val name = it.getString(0) ?: ""
                val num = it.getString(1) ?: ""
                if (num.isNotEmpty()) people.add(Pair(name, num))
            }
        }
        addLog("Kontaktlar: " + people.size + " ta, qidiruv: " + vs0.joinToString(","))

        fun match(vlist: List<String>): Pair<String, String>? {
            for (pr in people) {
                val parts = norm(pr.first).split(" ")
                val ok = vlist.any { v ->
                    parts.any { p ->
                        p.length >= 3 && (p.startsWith(v) || v.startsWith(p) || (v.length >= 4 && p.length >= 4 && lev(p, v) <= 1))
                    }
                }
                if (ok) return pr
            }
            return null
        }
        return match(vs0) ?: match(vs1.distinct())
    }

    private fun doCall(t: String) {
        if (checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            say("Qo'ng'iroq ruxsati berilmagan")
            return
        }
        val found = resolveNumber(t)
        if (found == null) {
            say("Kontakt topilmadi")
            return
        }
        addLog("Kontakt: " + found.first)
        say("Qo'ng'iroq qilyapman")
        main.postDelayed({ placeCall(found.second) }, 2500)
    }

    private fun placeCall(number: String) {
        addLog("Qo'ng'iroq: $number")
        val uri = Uri.fromParts("tel", number, null)
        try {
            val tm = getSystemService(Context.TELECOM_SERVICE) as TelecomManager
            tm.placeCall(uri, Bundle())
        } catch (e: Exception) {
            try {
                val i = Intent(Intent.ACTION_CALL, uri)
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(i)
            } catch (e2: Exception) {
                addLog("Qo'ng'iroq xatosi: " + e2.message)
            }
        }
    }

    /* ---------- OVOZ ---------- */

    private val ONES = listOf("nol", "bir", "ikki", "uch", "to'rt", "besh", "olti", "yetti", "sakkiz", "to'qqiz")
    private val TENS = listOf("", "o'n", "yigirma", "o'ttiz", "qirq", "ellik", "oltmish", "yetmish", "sakson", "to'qson")

    private fun below1000(n: Int): String {
        val p = ArrayList<String>()
        val h = n / 100
        val r = n % 100
        val t = r / 10
        val o = r % 10
        if (h > 0) p.add(if (h == 1) "yuz" else ONES[h] + " yuz")
        if (t > 0) p.add(TENS[t])
        if (o > 0) p.add(ONES[o])
        return p.joinToString(" ")
    }

    private fun intToUz(n0: Long): String {
        var n = n0
        if (n == 0L) return "nol"
        if (n >= 1_000_000_000_000L) return n.toString().map { ONES[it - '0'] }.joinToString(" ")
        val p = ArrayList<String>()
        for ((v, name) in listOf(1_000_000_000L to "milliard", 1_000_000L to "million", 1_000L to "ming")) {
            if (n >= v) {
                val q = (n / v).toInt()
                p.add(if (q == 1 && v == 1000L) "ming" else below1000(q) + " " + name)
                n %= v
            }
        }
        if (n > 0) p.add(below1000(n.toInt()))
        return p.joinToString(" ")
    }

    private fun speakable(text: String): String {
        return Regex("-?\\d+(?:[.,]\\d+)?").replace(text) { m ->
            val s = m.value
            val neg = s.startsWith("-")
            val parts = s.replace("-", "").replace(",", ".").split(".")
            var r = intToUz(parts[0].toLongOrNull() ?: 0L)
            if (parts.size > 1) r += " nuqta " + parts[1].map { ONES[it - '0'] }.joinToString(" ")
            (if (neg) "minus " else "") + r
        }
    }

    private fun beep() {
        try {
            ToneGenerator(AudioManager.STREAM_MUSIC, 80).startTone(ToneGenerator.TONE_PROP_ACK, 150)
        } catch (e: Exception) {}
    }

    private fun say(text: String) {
        addLog("Yoda: $text")
        try { Toast.makeText(this, text, Toast.LENGTH_LONG).show() } catch (e: Exception) {}
        speaking = true
        main.removeCallbacks(restartRunnable)
        try { recognizer?.cancel() } catch (e: Exception) {}
        val spoken = speakable(text)
        val key = (getSharedPreferences("yoda", MODE_PRIVATE).getString("aikey", "") ?: "")
            .replace(Regex("[\\s\"']"), "")
        try {
            executor.execute {
                var f: File? = null
                if (key.isNotEmpty()) {
                    f = try {
                        aishaTts(spoken, key)
                    } catch (e: Exception) {
                        addLog("Aisha xatosi: " + e.message)
                        null
                    }
                    if (f == null && lastHttp >= 500) {
                        val alt = spoken.replace(",", "").trim().let { if (it.endsWith(".")) it else "$it." }
                        addLog("Aisha qayta urinish: $alt")
                        f = try {
                            aishaTts(alt, key)
                        } catch (e: Exception) {
                            addLog("Aisha xatosi: " + e.message)
                            null
                        }
                    }
                }
                if (f == null) {
                    f = try {
                        googleTts(spoken)
                    } catch (e: Exception) {
                        addLog("Google ovozi xatosi: " + e.message)
                        null
                    }
                }
                main.post {
                    if (!stopped) {
                        if (f != null) play(f, spoken) else speakFallback(spoken)
                    }
                }
            }
        } catch (e: Exception) {
            speakFallback(spoken)
        }
    }

    private fun googleTts(text: String): File? {
        val q = java.net.URLEncoder.encode(text.take(190), "UTF-8")
        val conn = URL("https://translate.google.com/translate_tts?ie=UTF-8&client=tw-ob&tl=uz&q=" + q).openConnection() as HttpURLConnection
        conn.connectTimeout = 10000
        conn.readTimeout = 15000
        conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36")
        val code = conn.responseCode
        if (code != 200) {
            addLog("Google ovozi HTTP $code")
            return null
        }
        val f = File(cacheDir, "g_" + System.currentTimeMillis() + ".mp3")
        conn.inputStream.use { input -> f.outputStream().use { out -> input.copyTo(out) } }
        if (f.length() < 500) {
            f.delete()
            return null
        }
        addLog("Google ovozi ishlatildi")
        return f
    }

    private fun aishaTts(text: String, key: String): File? {
        val boundary = "----yoda" + System.currentTimeMillis()
        val conn = URL("https://back.aisha.group/api/v1/tts/post/").openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.connectTimeout = 10000
        conn.readTimeout = 20000
        conn.setRequestProperty("X-Api-Key", key)
        conn.setRequestProperty("Accept-Language", "uz")
        conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
        val fields = linkedMapOf(
            "transcript" to text.take(900),
            "language" to "uz",
            "model" to "Gulnoza",
            "mood" to "Neutral",
            "speed" to "1.0"
        )
        conn.outputStream.use { os ->
            for ((k, v) in fields) {
                val part = "--$boundary\r\nContent-Disposition: form-data; name=\"$k\"\r\n\r\n$v\r\n"
                os.write(part.toByteArray(Charsets.UTF_8))
            }
            os.write("--$boundary--\r\n".toByteArray(Charsets.UTF_8))
        }
        val code = conn.responseCode
        lastHttp = code
        if (code !in 200..299) {
            val err = try { conn.errorStream?.bufferedReader()?.readText()?.take(160) } catch (e: Exception) { "" }
            addLog("Aisha HTTP $code $err")
            return null
        }
        val body = conn.inputStream.bufferedReader().use { it.readText() }
        val json = org.json.JSONObject(body)
        var path = json.optString("audio_path")
        if (path.isEmpty()) path = json.optString("audioUrl")
        if (path.isEmpty()) path = json.optString("audio_url")
        if (path.isEmpty()) {
            addLog("Aisha javobida audio yo'q")
            return null
        }
        val url = if (path.startsWith("/")) "https://back.aisha.group$path" else path
        val f = File(cacheDir, "tts_" + System.currentTimeMillis() + ".wav")
        URL(url).openStream().use { input -> f.outputStream().use { out -> input.copyTo(out) } }
        return f
    }

    private fun play(f: File, spoken: String) {
        try {
            player?.release()
            val mp = MediaPlayer()
            player = mp
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            mp.setDataSource(f.absolutePath)
            mp.setOnCompletionListener {
                it.release()
                player = null
                f.delete()
                speechFinished()
            }
            mp.setOnErrorListener { m, _, _ ->
                m.release()
                player = null
                speakFallback(spoken)
                true
            }
            mp.prepare()
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            if (am.getStreamVolume(AudioManager.STREAM_MUSIC) == 0) {
                addLog("Telefonning media ovozi 0, ovozni oshiring")
            }
            addLog("Aisha ovozi ijro etilmoqda")
            mp.start()
        } catch (e: Exception) {
            addLog("Ijro xatosi: " + e.message)
            speakFallback(spoken)
        }
    }

    private fun speakFallback(text: String) {
        val t = tts
        if (t == null || !ttsReady) {
            addLog("Ovoz chiqarib bo'lmadi: telefonda matn o'qish (TTS) yo'q")
            beep()
            speechFinished()
            return
        }
        val r = t.speak(text, TextToSpeech.QUEUE_FLUSH, null, "yoda")
        if (r != TextToSpeech.SUCCESS) {
            addLog("Telefon ovozi xatosi")
            speechFinished()
        }
    }

    private fun speechFinished() {
        speaking = false
        if (!stopped) restart(400)
    }
}
