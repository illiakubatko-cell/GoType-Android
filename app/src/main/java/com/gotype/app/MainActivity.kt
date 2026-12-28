package com.gotype.app

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import androidx.core.content.FileProvider
import java.io.File
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Bundle
import android.graphics.Color
import android.graphics.PixelFormat
import android.provider.Settings
import android.speech.RecognizerIntent
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import android.provider.AlarmClock
import android.webkit.JavascriptInterface
import android.webkit.JsResult
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.webkit.WebViewAssetLoader
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    private lateinit var web: WebView
    private lateinit var root: FrameLayout

    // Плавающее окно
    private var panel: LinearLayout? = null
    private var params: WindowManager.LayoutParams? = null
    private var picking = false
    private var exportText = ""
    private val wm by lazy { applicationContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager }
    private val prefs by lazy { getSharedPreferences("gotype", Context.MODE_PRIVATE) }

    private val voiceResult =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
            picking = false
            val t = r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (t != null) js("window.__voice&&window.__voice(${JSONObject.quote(t)})")
        }

    private val saveResult =
        registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
            picking = false
            if (uri != null) runCatching {
                contentResolver.openOutputStream(uri)?.use { it.write(exportText.toByteArray()) }
            }
        }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this)
        root = FrameLayout(this)
        root.addView(web, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)

        // Отступы под системные панели и клавиатуру
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val b = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime()
            )
            v.setPadding(b.left, b.top, b.right, b.bottom)
            insets
        }

        val loader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()

        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
        }

        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView, request: WebResourceRequest
            ): WebResourceResponse? = loader.shouldInterceptRequest(request.url)

            override fun shouldOverrideUrlLoading(
                view: WebView, request: WebResourceRequest
            ): Boolean {
                if (request.url.host == "appassets.androidplatform.net") return false
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, request.url)) }
                return true
            }
        }

        // Без этого confirm() в странице всегда возвращает false
        web.webChromeClient = object : WebChromeClient() {
            override fun onJsConfirm(
                view: WebView, url: String, message: String, result: JsResult
            ): Boolean {
                dialogBuilder()
                    .setMessage(message)
                    .setPositiveButton("OK") { _, _ -> result.confirm() }
                    .setNegativeButton("Отмена") { _, _ -> result.cancel() }
                    .setOnCancelListener { result.cancel() }
                    .create().also { present(it) }
                return true
            }
        }

        web.addJavascriptInterface(Bridge(), "Android")
        web.loadUrl("https://appassets.androidplatform.net/assets/GoType.html")

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (web.canGoBack()) web.goBack() else finish()
            }
        })
    }

    /** Ответ странице: window.__toolDone(id, ok, text) */
    private fun reply(id: String, ok: Boolean, text: String) {
        val js = "window.__toolDone(${JSONObject.quote(id)},$ok,${JSONObject.quote(text)})"
        js(js)
    }

    private fun js(code: String) = runOnUiThread { web.evaluateJavascript(code, null) }

    // ---------- Плавающее окно ----------

    private fun dialogBuilder() = AlertDialog.Builder(
        if (panel == null) this
        else ContextThemeWrapper(applicationContext, android.R.style.Theme_DeviceDefault_Dialog_Alert)
    )

    /** Пока приложение свёрнуто, диалог должен показываться поверх других окон. */
    private fun present(d: AlertDialog) {
        if (panel != null) d.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        d.show()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun showFloating() {
        if (panel != null) return
        web.evaluateJavascript("document.activeElement&&document.activeElement.blur();document.documentElement.classList.add('floating')", null)

        val lp = WindowManager.LayoutParams(
            minOf(dp(320), resources.displayMetrics.widthPixels - dp(24)),
            minOf(dp(440), resources.displayMetrics.heightPixels - dp(80)),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(12); y = dp(60)
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }
        val fullHeight = lp.height
        val fullWidth = lp.width

        val box = LinearLayout(applicationContext).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(32, 33, 36))
        }
        val bar = LinearLayout(applicationContext)
        fun label(text: String, click: (() -> Unit)?) = TextView(applicationContext).apply {
            this.text = text
            setTextColor(Color.WHITE)
            textSize = 16f
            setPadding(dp(14), dp(10), dp(14), dp(10))
            if (click != null) setOnClickListener { click() }
        }
        val title = label("⠿ GoType", null)
        bar.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(label("—") {
            val collapse = web.visibility == View.VISIBLE
            setFocusable(false)
            web.visibility = if (collapse) View.GONE else View.VISIBLE
            lp.width = if (collapse) dp(220) else fullWidth
            lp.height = if (collapse) ViewGroup.LayoutParams.WRAP_CONTENT else fullHeight
            wm.updateViewLayout(box, lp)
        })
        bar.addView(label("⤢") {
            startActivity(Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        })
        bar.addView(label("✕") { hideFloating() })

        // Перетаскивание за заголовок
        var startX = 0; var startY = 0; var touchX = 0f; var touchY = 0f
        title.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = lp.x; startY = lp.y; touchX = e.rawX; touchY = e.rawY
                }
                MotionEvent.ACTION_MOVE -> {
                    lp.x = startX + (e.rawX - touchX).toInt()
                    lp.y = startY + (e.rawY - touchY).toInt()
                    wm.updateViewLayout(box, lp)
                }
            }
            true
        }
        box.setOnTouchListener { _, e ->
            if (e.action == MotionEvent.ACTION_OUTSIDE) {
                setFocusable(false)
                js("document.activeElement&&document.activeElement.blur()")
            }
            false
        }

        root.removeView(web)
        box.addView(bar, LinearLayout.LayoutParams(-1, -2))
        box.addView(web, LinearLayout.LayoutParams(-1, 0, 1f))
        try {
            wm.addView(box, lp)
            panel = box
            params = lp
        } catch (e: Exception) {
            box.removeView(web)
            root.addView(web, FrameLayout.LayoutParams(-1, -1))
            web.evaluateJavascript("document.documentElement.classList.remove('floating')", null)
        }
    }

    private fun hideFloating() {
        val box = panel ?: return
        box.removeView(web)
        runCatching { wm.removeView(box) }
        panel = null
        params = null
        web.visibility = View.VISIBLE
        root.addView(web, FrameLayout.LayoutParams(-1, -1))
        web.evaluateJavascript("document.documentElement.classList.remove('floating')", null)
    }

    /** Фокус нужен только для ввода текста, иначе окно мешает кнопке «Назад» в других приложениях. */
    private fun setFocusable(on: Boolean) {
        val box = panel ?: return
        val lp = params ?: return
        val flag = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        lp.flags = if (on) lp.flags and flag.inv() else lp.flags or flag
        wm.updateViewLayout(box, lp)
        if (on) web.postDelayed({
            web.requestFocus()
            (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                .showSoftInput(web, 0)
        }, 150)
    }

    private fun floatOn() = prefs.getBoolean("float", false)

    private fun askOverlayPermission() {
        startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName")))
    }

    override fun onStart() {
        super.onStart()
        hideFloating()
    }

    override fun onStop() {
        super.onStop()
        if (!isFinishing && !isChangingConfigurations && !picking &&
            floatOn() && Settings.canDrawOverlays(this)) showFloating()
    }

    override fun onDestroy() {
        hideFloating()
        web.destroy()
        super.onDestroy()
    }

    private fun describe(name: String, a: JSONObject): String? = when (name) {
        "open_app" -> "Открыть приложение «${a.optString("name")}»"
        "set_alarm" -> "Поставить будильник на %02d:%02d %s".format(
            a.optInt("hour"), a.optInt("minute"), a.optString("label")
        )
        "set_timer" -> "Запустить таймер на ${a.optInt("seconds")} сек. ${a.optString("label")}"
        "flashlight" -> if (a.optBoolean("on", true)) "Включить фонарик" else "Выключить фонарик"
        "open_url" -> "Открыть ссылку:\n${a.optString("url")}"
        "dial" -> "Открыть набор номера ${a.optString("number")}\n(звонок начнёшь сам)"
        "sms" -> "Открыть SMS для ${a.optString("number")} с текстом:\n«${a.optString("text")}»\n(отправить нужно будет самому)"
        "map" -> "Найти на карте: ${a.optString("query")}"
        "copy" -> "Скопировать текст в буфер обмена:\n«${a.optString("text").take(200)}»"
        "pydroid" -> "Создать файл ${pyName(a)} и открыть в Pydroid 3:\n\n${a.optString("code")}"
        "battery" -> ""   // только чтение, подтверждение не нужно
        else -> null
    }

    private fun pyName(a: JSONObject): String =
        a.optString("name", "script").removeSuffix(".py")
            .replace(Regex("[^\\p{L}\\p{N}_-]"), "_").take(40).ifEmpty { "script" } + ".py"

    private fun execute(id: String, name: String, a: JSONObject) {
        try {
            when (name) {
                "open_app" -> {
                    val q = a.optString("name").trim().lowercase()
                    if (q.isBlank()) {
                        reply(id, false, "не указано название приложения")
                        return
                    }
                    val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                    val hit = packageManager.queryIntentActivities(main, 0)
                        .firstOrNull { it.loadLabel(packageManager).toString().lowercase().contains(q) }
                    val launch = hit?.let { packageManager.getLaunchIntentForPackage(it.activityInfo.packageName) }
                    if (hit == null || launch == null) {
                        reply(id, false, "приложение не найдено")
                    } else {
                        startActivity(launch)
                        reply(id, true, "открыто: ${hit.loadLabel(packageManager)}")
                    }
                }
                "set_alarm" -> {
                    startActivity(
                        Intent(AlarmClock.ACTION_SET_ALARM)
                            .putExtra(AlarmClock.EXTRA_HOUR, a.optInt("hour"))
                            .putExtra(AlarmClock.EXTRA_MINUTES, a.optInt("minute"))
                            .putExtra(AlarmClock.EXTRA_MESSAGE, a.optString("label", ""))
                            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                    )
                    reply(id, true, "будильник поставлен")
                }
                "set_timer" -> {
                    startActivity(
                        Intent(AlarmClock.ACTION_SET_TIMER)
                            .putExtra(AlarmClock.EXTRA_LENGTH, a.optInt("seconds").coerceIn(1, 86400))
                            .putExtra(AlarmClock.EXTRA_MESSAGE, a.optString("label", ""))
                            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                    )
                    reply(id, true, "таймер запущен")
                }
                "flashlight" -> {
                    val cm = getSystemService(Context.CAMERA_SERVICE) as CameraManager
                    val cam = cm.cameraIdList.firstOrNull {
                        cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                    } ?: throw IllegalStateException("нет вспышки")
                    val on = a.optBoolean("on", true)
                    cm.setTorchMode(cam, on)
                    reply(id, true, if (on) "фонарик включён" else "фонарик выключен")
                }
                "open_url" -> {
                    val u = Uri.parse(a.optString("url"))
                    require(u.scheme == "http" || u.scheme == "https") { "разрешены только http и https" }
                    startActivity(Intent(Intent.ACTION_VIEW, u))
                    reply(id, true, "ссылка открыта")
                }
                "dial" -> {
                    startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(a.optString("number")))))
                    reply(id, true, "набор номера открыт")
                }
                "sms" -> {
                    startActivity(
                        Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(a.optString("number"))))
                            .putExtra("sms_body", a.optString("text"))
                    )
                    reply(id, true, "окно SMS открыто, отправка за пользователем")
                }
                "map" -> {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(a.optString("query")))))
                    reply(id, true, "карта открыта")
                }
                "copy" -> {
                    val cb = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cb.setPrimaryClip(ClipData.newPlainText("GoType", a.optString("text")))
                    reply(id, true, "скопировано")
                }
                "pydroid" -> {
                    val code = a.optString("code")
                    require(code.isNotBlank()) { "пустой код" }
                    val file = File(File(cacheDir, "py").apply { mkdirs() }, pyName(a))
                    file.writeText(code)
                    val uri = FileProvider.getUriForFile(this, "$packageName.files", file)
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW)
                            .setDataAndType(uri, "text/x-python")
                            .setPackage("ru.iiec.pydroid3")
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                        reply(id, true, "файл передан в Pydroid; запуск нажимает пользователь, результат сюда не вернётся")
                    } catch (e: ActivityNotFoundException) {
                        reply(id, false, "Pydroid 3 не установлен или не принимает такой файл")
                    }
                }
                "battery" -> {
                    val bm = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
                    val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
                    if (pct !in 0..100) reply(id, false, "уровень заряда недоступен")
                    else reply(id, true, "заряд $pct%")
                }
                else -> reply(id, false, "неизвестный инструмент")
            }
        } catch (e: Exception) {
            reply(id, false, e.message ?: e.javaClass.simpleName)
        }
    }

    inner class Bridge {
        @JavascriptInterface
        fun floatState(): String = when {
            !floatOn() -> "off"
            !Settings.canDrawOverlays(this@MainActivity) -> "perm"
            else -> "on"
        }

        @JavascriptInterface
        fun toggleFloat() {
            val needPermission = !Settings.canDrawOverlays(this@MainActivity)
            // Если уже включено, но нет разрешения, только открываем настройки
            val enable = if (floatOn() && needPermission) true else !floatOn()
            prefs.edit().putBoolean("float", enable).commit()
            if (enable && needPermission) runOnUiThread { askOverlayPermission() }
        }

        @JavascriptInterface
        fun focus(on: Boolean) {
            runOnUiThread { setFocusable(on) }
        }

        @JavascriptInterface
        fun voice(lang: String) {
            runOnUiThread {
                picking = true
                runCatching {
                    voiceResult.launch(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                            RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang))
                }.onFailure { picking = false }
            }
        }

        @JavascriptInterface
        fun saveText(name: String, text: String) {
            runOnUiThread {
                exportText = text
                picking = true
                runCatching { saveResult.launch(name) }.onFailure { picking = false }
            }
        }

        @JavascriptInterface
        fun request(id: String, name: String, args: String) {
            runOnUiThread {
                val a = try { JSONObject(args) } catch (e: Exception) { JSONObject() }
                val desc = describe(name, a)
                when {
                    desc == null -> reply(id, false, "неизвестный инструмент")
                    desc.isEmpty() -> execute(id, name, a)
                    else -> dialogBuilder()
                        .setTitle("Агент GoType хочет:")
                        .setMessage(desc)
                        .setPositiveButton("Разрешить") { _, _ -> execute(id, name, a) }
                        .setNegativeButton("Отмена") { _, _ -> reply(id, false, "пользователь отказался") }
                        .setOnCancelListener { reply(id, false, "пользователь отказался") }
                        .create().also { present(it) }
                }
            }
        }
    }
}
