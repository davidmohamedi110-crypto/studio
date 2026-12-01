package ir.hawza.eraeh

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.MediaStore
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewClientCompat
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap

class MainActivity : AppCompatActivity() {

    private lateinit var rootContainer: FrameLayout
    private lateinit var webView: WebView
    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var customVideoView: View? = null
    private var customVideoCallback: WebChromeClient.CustomViewCallback? = null
    private var lastBackPressMs: Long = 0L

    private data class PendingTransfer(
        val file: File,
        val fileName: String,
        val mimeType: String,
        val out: BufferedOutputStream
    )

    private val activeTransfers = ConcurrentHashMap<String, PendingTransfer>()

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val callback = filePathCallback
        filePathCallback = null
        if (callback == null) return@registerForActivityResult

        if (result.resultCode != Activity.RESULT_OK || result.data == null) {
            callback.onReceiveValue(null)
            return@registerForActivityResult
        }

        val data = result.data!!
        val uris = mutableListOf<Uri>()
        val clip = data.clipData
        if (clip != null && clip.itemCount > 0) {
            for (i in 0 until clip.itemCount) {
                clip.getItemAt(i)?.uri?.let { uris.add(it) }
            }
        } else {
            data.data?.let { uris.add(it) }
        }
        callback.onReceiveValue(if (uris.isEmpty()) null else uris.toTypedArray())
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        WindowCompat.setDecorFitsSystemWindows(window, true)
        applySystemBarsTheme(false)

        rootContainer = FrameLayout(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(0xFFF8F6F0.toInt())
        }

        webView = WebView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            overScrollMode = View.OVER_SCROLL_NEVER
            setBackgroundColor(0xFFF8F6F0.toInt())
        }

        rootContainer.addView(webView)
        setContentView(rootContainer)

        val assetLoader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            allowFileAccess = true
            allowContentAccess = true
            mediaPlaybackRequiresUserGesture = false
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = false
            displayZoomControls = false
            textZoom = 100
            cacheMode = WebSettings.LOAD_DEFAULT
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        }

        webView.addJavascriptInterface(HozehAndroidBridge(), "_HozehAndroid")

        webView.webViewClient = object : WebViewClientCompat() {
            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest
            ): WebResourceResponse? {
                return assetLoader.shouldInterceptRequest(request.url)
            }

            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest
            ): Boolean {
                val url = request.url.toString()
                if (url.startsWith("https://appassets.androidplatform.net/")) {
                    return false
                }
                if (url.startsWith("http://") || url.startsWith("https://")) {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, request.url))
                        return true
                    } catch (_: Exception) {}
                }
                return false
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                webView: WebView?,
                callback: ValueCallback<Array<Uri>>?,
                params: FileChooserParams?
            ): Boolean {
                filePathCallback?.onReceiveValue(null)
                filePathCallback = callback

                val acceptTypes = params?.acceptTypes?.filter { it.isNotBlank() } ?: emptyList()
                val allowMultiple = params?.mode == FileChooserParams.MODE_OPEN_MULTIPLE

                val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    putExtra(Intent.EXTRA_ALLOW_MULTIPLE, allowMultiple)
                }

                val normalized = acceptTypes
                    .flatMap { it.split(",") }
                    .map { it.trim().lowercase() }
                    .filter { it.isNotEmpty() }
                val hasCustomExt = normalized.any { it.startsWith(".") }
                val mimeOnly = normalized.filter { it.contains("/") }

                when {
                    normalized.isEmpty() || hasCustomExt -> {
                        intent.type = "*/*"
                    }
                    mimeOnly.size == 1 -> {
                        intent.type = mimeOnly[0]
                    }
                    mimeOnly.size > 1 -> {
                        intent.type = "*/*"
                        intent.putExtra(Intent.EXTRA_MIME_TYPES, mimeOnly.toTypedArray())
                    }
                    else -> {
                        intent.type = "*/*"
                    }
                }

                return try {
                    fileChooserLauncher.launch(Intent.createChooser(intent, "انتخاب فایل"))
                    true
                } catch (_: Exception) {
                    filePathCallback?.onReceiveValue(null)
                    filePathCallback = null
                    false
                }
            }

            override fun onPermissionRequest(request: PermissionRequest?) {
                runOnUiThread {
                    try {
                        request?.grant(request.resources)
                    } catch (_: Exception) {}
                }
            }

            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                if (view == null) return
                customVideoView?.let {
                    rootContainer.removeView(it)
                    customVideoCallback?.onCustomViewHidden()
                }
                customVideoView = view
                customVideoCallback = callback
                rootContainer.addView(
                    view,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                )
                setImmersiveFullscreen(true)
            }

            override fun onHideCustomView() {
                customVideoView?.let { rootContainer.removeView(it) }
                customVideoView = null
                customVideoCallback?.onCustomViewHidden()
                customVideoCallback = null
                setImmersiveFullscreen(false)
            }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (customVideoView != null) {
                    webView.webChromeClient?.onHideCustomView()
                    return
                }
                webView.evaluateJavascript(
                    "(function(){ return (window.__HOZEH_HANDLE_BACK__ ? window.__HOZEH_HANDLE_BACK__() : 'exit'); })();"
                ) { raw ->
                    val cleaned = raw?.replace("\"", "")?.trim()
                    if (cleaned == "handled") return@evaluateJavascript
                    val now = System.currentTimeMillis()
                    if (now - lastBackPressMs < 2000L) {
                        finish()
                    } else {
                        lastBackPressMs = now
                        Toast.makeText(
                            this@MainActivity,
                            "برای خروج، دوباره دکمه بازگشت را بزنید",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
        })

        webView.loadUrl("https://appassets.androidplatform.net/assets/index.html")
    }

    private fun applySystemBarsTheme(isDark: Boolean) {
        val barColor = if (isDark) 0xFF0B1120.toInt() else 0xFFF8F6F0.toInt()
        window.statusBarColor = barColor
        window.navigationBarColor = barColor
        if (::rootContainer.isInitialized) rootContainer.setBackgroundColor(barColor)
        if (::webView.isInitialized) webView.setBackgroundColor(barColor)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = !isDark
            isAppearanceLightNavigationBars = !isDark
        }
    }

    private fun setImmersiveFullscreen(enabled: Boolean) {
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        if (enabled) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    private fun saveCopyToDownloads(sourceFile: File, fileName: String, mimeType: String): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, mimeType)
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/EraehHawza")
                }
                val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    contentResolver.openOutputStream(uri)?.use { dst ->
                        FileInputStream(sourceFile).use { src -> src.copyTo(dst) }
                    }
                    true
                } else false
            } else {
                @Suppress("DEPRECATION")
                val dlDir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                    "EraehHawza"
                )
                dlDir.mkdirs()
                val dstFile = File(dlDir, fileName)
                FileInputStream(sourceFile).use { src ->
                    FileOutputStream(dstFile).use { dst -> src.copyTo(dst) }
                }
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun shareExportedFile(file: File, fileName: String, mimeType: String) {
        try {
            val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", file)
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = if (mimeType.isNotBlank()) mimeType else "*/*"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, fileName)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(shareIntent, "اشتراک‌گذاری یا ارسال فایل"))
        } catch (_: Exception) {
            Toast.makeText(this, "فایل در پوشه Downloads/EraehHawza ذخیره شد.", Toast.LENGTH_LONG).show()
        }
    }

    inner class HozehAndroidBridge {

        @JavascriptInterface
        fun copyToClipboard(text: String) {
            runOnUiThread {
                try {
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("EraehHawza", text))
                } catch (_: Exception) {}
            }
        }

        @JavascriptInterface
        fun setClassroomMode(enabled: Boolean) {
            runOnUiThread {
                setImmersiveFullscreen(enabled)
                requestedOrientation = if (enabled) {
                    ActivityInfo.SCREEN_ORIENTATION_SENSOR
                } else {
                    ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                }
            }
        }

        @JavascriptInterface
        fun toggleOrientation() {
            runOnUiThread {
                val isLand = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
                requestedOrientation = if (isLand) {
                    ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                } else {
                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                }
            }
        }

        @JavascriptInterface
        fun setThemeDark(isDark: Boolean) {
            runOnUiThread { applySystemBarsTheme(isDark) }
        }

        @JavascriptInterface
        fun vibrateWakeup() {
            runOnUiThread {
                try {
                    val timings = longArrayOf(0, 180, 120, 220, 120, 260)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                        vm.defaultVibrator.vibrate(VibrationEffect.createWaveform(timings, -1))
                    } else {
                        @Suppress("DEPRECATION")
                        val vib = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            vib.vibrate(VibrationEffect.createWaveform(timings, -1))
                        } else {
                            @Suppress("DEPRECATION")
                            vib.vibrate(timings, -1)
                        }
                    }
                } catch (_: Exception) {}
            }
        }

        @JavascriptInterface
        fun beginFile(transferId: String, fileName: String, mimeType: String) {
            try {
                val safeName = fileName
                    .replace(Regex("[^a-zA-Z0-9._\-\u0600-\u06FF]+"), "_")
                    .ifBlank { "eraeh-file.bin" }
                val exportDir = File(cacheDir, "exports").apply { mkdirs() }
                val target = File(exportDir, safeName)
                if (target.exists()) target.delete()
                val bos = BufferedOutputStream(FileOutputStream(target), 65536)
                activeTransfers[transferId] = PendingTransfer(target, safeName, mimeType, bos)
            } catch (_: Exception) {}
        }

        @JavascriptInterface
        fun appendChunk(transferId: String, base64Chunk: String) {
            val transfer = activeTransfers[transferId] ?: return
            try {
                val bytes = Base64.decode(base64Chunk, Base64.DEFAULT)
                transfer.out.write(bytes)
            } catch (_: Exception) {}
        }

        @JavascriptInterface
        fun finishFile(transferId: String, shareNow: Boolean) {
            val transfer = activeTransfers.remove(transferId) ?: return
            try {
                transfer.out.flush()
                transfer.out.close()
                val savedInDl = saveCopyToDownloads(transfer.file, transfer.fileName, transfer.mimeType)
                runOnUiThread {
                    val msg = if (savedInDl) {
                        "✅ در Downloads/EraehHawza ذخیره شد: ${transfer.fileName}"
                    } else {
                        "✅ فایل آماده اشتراک‌گذاری شد: ${transfer.fileName}"
                    }
                    Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
                    if (shareNow) {
                        shareExportedFile(transfer.file, transfer.fileName, transfer.mimeType)
                    }
                }
            } catch (_: Exception) {}
        }
    }

    override fun onDestroy() {
        activeTransfers.values.forEach {
            try { it.out.close() } catch (_: Exception) {}
        }
        activeTransfers.clear()
        webView.destroy()
        super.onDestroy()
    }
}
