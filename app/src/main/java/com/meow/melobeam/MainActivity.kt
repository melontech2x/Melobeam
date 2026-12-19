package com.meow.melobeam

import android.Manifest
import android.app.Presentation
import android.content.ContentValues
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.provider.Settings
import android.util.Base64
import android.view.Display
import android.view.WindowManager
import android.webkit.*
import android.widget.ImageView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.webkit.WebViewAssetLoader
import org.json.JSONObject
import java.io.File

class MainActivity : AppCompatActivity() {
    private lateinit var web: WebView
    private lateinit var dm: DisplayManager
    private var chooser: ValueCallback<Array<Uri>>? = null
    private var out: Presentation? = null
    private var iv: ImageView? = null
    private var auto = true
    private val mediaDir by lazy { File(filesDir, "media").apply { mkdirs() } }

    private val picker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        chooser?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(it.resultCode, it.data))
        chooser = null
    }

    private val mediaPicker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        Thread {
            for (u in uris) {
                try {
                    val mime = contentResolver.getType(u) ?: ""
                    var name = "file"
                    contentResolver.query(u, null, null, null, null)?.use { c ->
                        val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (i >= 0 && c.moveToFirst()) name = c.getString(i)
                    }
                    val ext = when {
                        name.contains('.') -> name.substringAfterLast('.')
                        mime.startsWith("video") -> "mp4"
                        mime.contains("png") -> "png"
                        else -> "jpg"
                    }.replace(Regex("[^A-Za-z0-9]"), "")
                    val safe = "${System.nanoTime()}.$ext"
                    val f = File(mediaDir, safe)
                    contentResolver.openInputStream(u)?.use { i -> f.outputStream().use { o -> i.copyTo(o) } }
                    val vid = mime.startsWith("video")
                    val url = "https://appassets.androidplatform.net/media/$safe"
                    js("addMedia(${JSONObject.quote(name)},${JSONObject.quote(url)},$vid)")
                } catch (e: Exception) {
                    runOnUiThread { Toast.makeText(this, "Import failed: ${e.message}", Toast.LENGTH_LONG).show() }
                }
            }
        }.start()
    }

    private fun js(s: String) = runOnUiThread { web.evaluateJavascript(s, null) }
    private fun disp(): Display? = dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION).firstOrNull()

    private fun startOut(d: Display) {
        if (out != null) return
        val v = ImageView(this).apply { setBackgroundColor(Color.BLACK); scaleType = ImageView.ScaleType.FIT_CENTER }
        val p = Presentation(this, d)
        p.setContentView(v)
        try { p.show() } catch (e: Exception) { return }
        out = p; iv = v
        js("setCast(1)")
    }

    private fun stopOut() {
        out?.dismiss(); out = null; iv = null
        js("setCast(0)")
    }

    private val dl = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(id: Int) { if (auto) runOnUiThread { disp()?.let { startOut(it) } } }
        override fun onDisplayRemoved(id: Int) { runOnUiThread { if (out != null && disp() == null) stopOut() } }
        override fun onDisplayChanged(id: Int) {}
    }

    inner class Bridge {
        @JavascriptInterface fun pick() = runOnUiThread { mediaPicker.launch(arrayOf("image/*", "video/*")) }

        @JavascriptInterface fun fs(on: Boolean) = runOnUiThread {
            val c = WindowCompat.getInsetsController(window, window.decorView)
            if (on) {
                c.hide(WindowInsetsCompat.Type.systemBars())
                c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            } else c.show(WindowInsetsCompat.Type.systemBars())
        }

        @JavascriptInterface fun cast() = runOnUiThread {
            if (out != null) { auto = false; stopOut() }
            else {
                val d = disp()
                if (d != null) { auto = true; startOut(d) }
                else {
                    Toast.makeText(this@MainActivity, "No screen found. Connect HDMI or start Cast / Smart View, then tap Cast again.", Toast.LENGTH_LONG).show()
                    try { startActivity(Intent(Settings.ACTION_CAST_SETTINGS)) } catch (e: Exception) {}
                }
            }
        }

        @JavascriptInterface fun frame(b64: String) {
            val b = Base64.decode(b64, 0)
            val bmp = BitmapFactory.decodeByteArray(b, 0, b.size)
            runOnUiThread {
                bmp?.let { iv?.setImageBitmap(it) }
                web.evaluateJavascript("nf()", null)
            }
        }

        @JavascriptInterface fun save(name: String, b64: String) {
            val mime = if (name.endsWith(".json")) "application/json" else "video/webm"
            val v = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, mime)
            }
            val u = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: return
            contentResolver.openOutputStream(u)?.use { it.write(Base64.decode(b64, 0)) }
            runOnUiThread { Toast.makeText(this@MainActivity, "Saved to Downloads/$name", Toast.LENGTH_LONG).show() }
        }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO), 1)
        dm = getSystemService(DISPLAY_SERVICE) as DisplayManager
        mediaDir.listFiles()?.forEach { it.delete() }
        val loader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .addPathHandler("/media/", WebViewAssetLoader.InternalStoragePathHandler(this, mediaDir))
            .build()
        web = WebView(this)
        setContentView(web)
        web.settings.apply {
            javaScriptEnabled = true; domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
        }
        web.addJavascriptInterface(Bridge(), "Android")
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest) = loader.shouldInterceptRequest(r.url)
            override fun onPageFinished(v: WebView, u: String) { if (auto) disp()?.let { startOut(it) } }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(r: PermissionRequest) = runOnUiThread { r.grant(r.resources) }
            override fun onShowFileChooser(w: WebView, cb: ValueCallback<Array<Uri>>, p: FileChooserParams): Boolean {
                chooser?.onReceiveValue(null); chooser = cb
                val i = Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                    putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*", "video/*"))
                    putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                }
                return try { picker.launch(i); true } catch (e: Exception) { chooser = null; false }
            }
        }
        dm.registerDisplayListener(dl, null)
        web.loadUrl("https://appassets.androidplatform.net/assets/index.html")
    }

    override fun onDestroy() {
        dm.unregisterDisplayListener(dl)
        out?.dismiss()
        super.onDestroy()
    }

    @Deprecated("x")
    override fun onBackPressed() { if (web.canGoBack()) web.goBack() else super.onBackPressed() }
}