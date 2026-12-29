package com.gotype.app

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import androidx.core.content.FileProvider
import androidx.documentfile.provider.DocumentFile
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
import android.os.Build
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
    private var pendingFolderId: String? = null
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

    private val projectFolderResult =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            picking = false
            val id = pendingFolderId
            pendingFolderId = null
            if (id == null) return@registerForActivityResult
            if (uri == null) {
                reply(id, false, "выбор папки отменён")
                return@registerForActivityResult
            }
            runCatching {
                contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
                prefs.edit().putString("project_tree_uri", uri.toString()).apply()
                reply(id, true, "папка проекта выбрана: ${DocumentFile.fromTreeUri(this, uri)?.name ?: "папка"}")
            }.onFailure { reply(id, false, "не удалось сохранить доступ к папке: ${it.message}") }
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
        web.evaluateJavascript("document.activeElement&&document.activeElement.blur();window.setFloatingMode&&setFloatingMode(true)", null)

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
            web.evaluateJavascript("window.setFloatingMode&&setFloatingMode(false)", null)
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
        web.evaluateJavascript("window.setFloatingMode&&setFloatingMode(false)", null)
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
        "project_folder" -> "Выбрать папку проекта. MaxCode сможет читать и изменять файлы внутри неё."
        "project_write" -> "Сохранить файл ${a.optString("path")} (${a.optString("content").length} символов). Существующий файл будет заменён."
        "project_patch" -> "Заменить один фрагмент в ${a.optString("path")}:\n${a.optString("find").take(240)}\n→\n${a.optString("replace").take(240)}"
        "battery" -> ""   // только чтение, подтверждение не нужно
        "project_list", "project_read", "project_search" -> "" // чтение выбранной пользователем папки
        else -> null
    }

    private fun pyName(a: JSONObject): String =
        a.optString("name", "script").removeSuffix(".py")
            .replace(Regex("[^\\p{L}\\p{N}_-]"), "_").take(40).ifEmpty { "script" } + ".py"

    private fun execute(id: String, name: String, a: JSONObject) {
        try {
            when (name) {
                "project_folder" -> {
                    pendingFolderId = id
                    picking = true
                    projectFolderResult.launch(null)
                }
                "project_list" -> {
                    val root = projectRoot() ?: throw IllegalStateException("сначала выбери папку проекта")
                    val path = projectPath(a.optString("path", ""))
                    val dir = projectDir(root, path, create = false)
                        ?: throw IllegalArgumentException("папка не найдена: ${a.optString("path")}")
                    val rows = mutableListOf<String>()
                    fun walk(d: DocumentFile, prefix: String, depth: Int) {
                        if (depth > 8 || rows.size >= 400) return
                        d.listFiles().sortedBy { !it.isDirectory }.forEach { f ->
                            val p = if (prefix.isEmpty()) f.name.orEmpty() else "$prefix/${f.name.orEmpty()}"
                            rows += (if (f.isDirectory) "📁 " else "📄 ") + p
                            if (f.isDirectory) walk(f, p, depth + 1)
                            if (rows.size >= 400) return
                        }
                    }
                    walk(dir, "", 0)
                    reply(id, true, if (rows.isEmpty()) "папка пуста" else rows.joinToString("\n") + if (rows.size >= 400) "\n…список ограничен 400 элементами" else "")
                }
                "project_read" -> {
                    val file = projectFile(a.optString("path"))
                    require(file.isFile) { "это не файл" }
                    require(file.length() <= 2_000_000) { "файл больше лимита 2 МБ" }
                    val text = contentResolver.openInputStream(file.uri)?.bufferedReader()?.use { it.readText() }
                        ?: throw IllegalStateException("не удалось прочитать файл")
                    reply(id, true, if (text.length > 24000) text.take(24000) + "\n…обрезано до 24000 символов" else text)
                }
                "project_write" -> {
                    val path = projectPath(a.optString("path"))
                    require(path.isNotEmpty()) { "укажи имя файла" }
                    val content = a.optString("content")
                    require(content.length <= 200000) { "файл больше лимита 200000 символов" }
                    val root = projectRoot() ?: throw IllegalStateException("сначала выбери папку проекта")
                    val fileName = path.last()
                    val parent = projectDir(root, path.dropLast(1), create = true)
                        ?: throw IllegalArgumentException("не удалось создать папку")
                    val old = parent.findFile(fileName)
                    require(old == null || old.isFile) { "по этому пути уже есть папка" }
                    val mime = when (fileName.substringAfterLast('.', "").lowercase()) {
                        "kt" -> "text/x-kotlin"; "java" -> "text/x-java-source"; "html", "htm" -> "text/html"
                        "json" -> "application/json"; "xml" -> "application/xml"; "py" -> "text/x-python"
                        "js", "mjs", "ts" -> "text/javascript"; "md", "txt", "gradle", "kts", "css" -> "text/plain"
                        else -> "application/octet-stream"
                    }
                    val target = old ?: parent.createFile(mime, fileName) ?: throw IllegalStateException("не удалось создать файл")
                    contentResolver.openOutputStream(target.uri, if (old == null) "w" else "wt")?.use {
                        it.write(content.toByteArray(Charsets.UTF_8))
                    } ?: throw IllegalStateException("не удалось записать файл")
                    reply(id, true, "сохранено: ${path.joinToString("/")} (${content.length} символов)")
                }
                "project_patch" -> {
                    val file = projectFile(a.optString("path"))
                    require(file.isFile && file.length() <= 2_000_000) { "файл недоступен или больше 2 МБ" }
                    val find = a.optString("find")
                    require(find.isNotEmpty()) { "фрагмент для поиска пуст" }
                    val old = contentResolver.openInputStream(file.uri)?.bufferedReader()?.use { it.readText() }
                        ?: throw IllegalStateException("не удалось прочитать файл")
                    val first = old.indexOf(find)
                    require(first >= 0) { "фрагмент не найден; файл не изменён" }
                    require(old.indexOf(find, first + find.length) < 0) { "найдено несколько совпадений; уточни фрагмент, файл не изменён" }
                    val updated = old.substring(0, first) + a.optString("replace") + old.substring(first + find.length)
                    contentResolver.openOutputStream(file.uri, "wt")?.use { it.write(updated.toByteArray(Charsets.UTF_8)) }
                        ?: throw IllegalStateException("не удалось записать файл")
                    reply(id, true, "заменён один фрагмент в ${a.optString("path")}")
                }
                "project_search" -> {
                    val root = projectRoot() ?: throw IllegalStateException("сначала выбери папку проекта")
                    val query = a.optString("query").trim()
                    require(query.isNotEmpty()) { "укажи текст для поиска" }
                    val start = projectDir(root, projectPath(a.optString("path", "")), create = false)
                        ?: throw IllegalArgumentException("папка не найдена")
                    val hits = mutableListOf<String>()
                    var scanned = 0
                    fun walk(d: DocumentFile, prefix: String, depth: Int) {
                        if (depth > 8 || hits.size >= 80 || scanned >= 600) return
                        d.listFiles().forEach { f ->
                            val p = if (prefix.isEmpty()) f.name.orEmpty() else "$prefix/${f.name.orEmpty()}"
                            if (f.isDirectory) walk(f, p, depth + 1)
                            else if (f.isFile && f.length() in 1..2_000_000) {
                                scanned++
                                runCatching {
                                    contentResolver.openInputStream(f.uri)?.bufferedReader()?.useLines { lines ->
                                        lines.forEachIndexed { i, line ->
                                            if (line.contains(query, ignoreCase = true) && hits.size < 80)
                                                hits += "$p:${i + 1}: ${line.take(240)}"
                                        }
                                    }
                                }
                            }
                            if (hits.size >= 80 || scanned >= 600) return
                        }
                    }
                    walk(start, "", 0)
                    reply(id, true, if (hits.isEmpty()) "совпадений нет (проверено файлов: $scanned)" else hits.joinToString("\n") + if (hits.size >= 80 || scanned >= 600) "\n…поиск ограничен" else "")
                }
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

    private fun projectRoot(): DocumentFile? {
        val uri = prefs.getString("project_tree_uri", null)?.let(Uri::parse) ?: return null
        return DocumentFile.fromTreeUri(this, uri)?.takeIf { it.canRead() }
    }

    private fun projectPath(raw: String): List<String> {
        val parts = raw.replace('\\', '/').split('/').filter { it.isNotBlank() }
        require(parts.size <= 32 && parts.none { it == "." || it == ".." || it.contains('\u0000') }) {
            "недопустимый путь"
        }
        return parts
    }

    private fun projectDir(root: DocumentFile, parts: List<String>, create: Boolean): DocumentFile? {
        var dir = root
        for (part in parts) {
            val child = dir.findFile(part)
            dir = if (child != null && child.isDirectory) child
            else if (child == null && create) dir.createDirectory(part) ?: return null
            else return null
        }
        return dir
    }

    private fun projectFile(raw: String): DocumentFile {
        val path = projectPath(raw)
        require(path.isNotEmpty()) { "укажи путь к файлу" }
        val root = projectRoot() ?: throw IllegalStateException("сначала выбери папку проекта")
        val parent = projectDir(root, path.dropLast(1), create = false)
            ?: throw IllegalArgumentException("папка не найдена")
        return parent.findFile(path.last()) ?: throw IllegalArgumentException("файл не найден")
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
            prefs.edit().putBoolean("float", enable).apply()
            if (enable && needPermission) runOnUiThread { askOverlayPermission() }
        }

        @JavascriptInterface
        fun deviceInfo(): String = "${Build.MANUFACTURER} ${Build.MODEL}"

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
