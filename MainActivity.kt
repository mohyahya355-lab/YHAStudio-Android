package com.yhastudio.app

import android.annotation.SuppressLint
import android.app.Activity
import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.view.View
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import java.io.File
import java.io.FileOutputStream

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var progressBar: ProgressBar
    private lateinit var swipeRefresh: SwipeRefreshLayout
    private lateinit var offlineLayout: LinearLayout
    private var filePathCallback: ValueCallback<Array<Uri>>? = null

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val callback = filePathCallback
        filePathCallback = null
        if (callback == null) return@registerForActivityResult

        var results: Array<Uri>? = null
        if (result.resultCode == Activity.RESULT_OK) {
            val data = result.data
            if (data != null) {
                val clipData = data.clipData
                val dataUri = data.data
                if (clipData != null) {
                    results = Array(clipData.itemCount) { i -> clipData.getItemAt(i).uri }
                } else if (dataUri != null) {
                    results = arrayOf(dataUri)
                }
            }
        }
        callback.onReceiveValue(results)
    }

    companion object {
        private const val START_URL = "https://yhastudio-by-nohyahya.netlify.app"

        private val DOWNLOAD_HOOK_JS = """
            (function() {
              if (window.__yhaDownloadHooked) return;
              window.__yhaDownloadHooked = true;

              const origRevoke = URL.revokeObjectURL.bind(URL);
              URL.revokeObjectURL = function(url) {
                setTimeout(function() { origRevoke(url); }, 10000);
              };

              async function handleDownload(href, filename) {
                try {
                  if (!href) return false;
                  if (href.startsWith('data:')) {
                    const m = href.match(/^data:([^;]+);/);
                    const mime = (m && m[1]) ? m[1] : 'audio/mpeg';
                    AndroidDownload.saveBase64(href, filename || 'YHAStudio_audio.mp3', mime);
                    return true;
                  }
                  if (href.startsWith('blob:')) {
                    const res = await fetch(href);
                    const blob = await res.blob();
                    const mime = blob.type || 'audio/mpeg';
                    const reader = new FileReader();
                    reader.onloadend = function() {
                      AndroidDownload.saveBase64(reader.result, filename || 'YHAStudio_audio.mp3', mime);
                    };
                    reader.readAsDataURL(blob);
                    return true;
                  }
                } catch (e) {
                  AndroidDownload.onError(String(e));
                }
                return false;
              }

              const origClick = HTMLAnchorElement.prototype.click;
              HTMLAnchorElement.prototype.click = function() {
                const href = this.getAttribute('href') || this.href || '';
                if (this.hasAttribute('download') && (href.startsWith('blob:') || href.startsWith('data:'))) {
                  handleDownload(href, this.getAttribute('download') || '');
                  return;
                }
                return origClick.apply(this, arguments);
              };

              document.addEventListener('click', function(ev) {
                const a = ev.target && ev.target.closest ? ev.target.closest('a[download]') : null;
                if (!a) return;
                const href = a.getAttribute('href') || a.href || '';
                if (href.startsWith('blob:') || href.startsWith('data:')) {
                  ev.preventDefault();
                  handleDownload(href, a.getAttribute('download') || '');
                }
              }, true);
            })();
        """.trimIndent()
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        webView = findViewById(R.id.webView)
        progressBar = findViewById(R.id.progressBar)
        swipeRefresh = findViewById(R.id.swipeRefresh)
        offlineLayout = findViewById(R.id.offlineLayout)

        findViewById<Button>(R.id.btnRetry).setOnClickListener {
            offlineLayout.visibility = View.GONE
            webView.visibility = View.VISIBLE
            webView.reload()
        }

        swipeRefresh.setColorSchemeColors(0xFF38BDF8.toInt())
        swipeRefresh.setOnRefreshListener {
            webView.reload()
        }

        setupWebView()
        setupBackNavigation()

        if (savedInstanceState == null) {
            webView.loadUrl(START_URL)
        } else {
            webView.restoreState(savedInstanceState)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        val settings: WebSettings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.databaseEnabled = true
        settings.mediaPlaybackRequiresUserGesture = false
        settings.allowFileAccess = true
        settings.allowContentAccess = true
        settings.loadWithOverviewMode = true
        settings.useWideViewPort = true
        settings.builtInZoomControls = false
        settings.displayZoomControls = false
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE

        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)

        webView.addJavascriptInterface(BlobDownloader(), "AndroidDownload")

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                if (newProgress < 100) {
                    progressBar.visibility = View.VISIBLE
                    progressBar.progress = newProgress
                } else {
                    progressBar.visibility = View.GONE
                    swipeRefresh.isRefreshing = false
                }
            }

            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                this@MainActivity.filePathCallback?.onReceiveValue(null)
                this@MainActivity.filePathCallback = filePathCallback

                val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    val mimeTypes = fileChooserParams?.acceptTypes
                        ?.filter { it.isNotBlank() && it.contains("/") }
                        ?: emptyList()
                    type = if (mimeTypes.size == 1) mimeTypes[0] else "*/*"
                    if (mimeTypes.size > 1) {
                        putExtra(Intent.EXTRA_MIME_TYPES, mimeTypes.toTypedArray())
                    }
                    if (fileChooserParams?.mode == FileChooserParams.MODE_OPEN_MULTIPLE) {
                        putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                    }
                }

                return try {
                    fileChooserLauncher.launch(Intent.createChooser(intent, "Pilih File Audio"))
                    true
                } catch (e: ActivityNotFoundException) {
                    this@MainActivity.filePathCallback = null
                    Toast.makeText(
                        this@MainActivity,
                        "Pemilih file tidak tersedia di HP.",
                        Toast.LENGTH_SHORT
                    ).show()
                    false
                }
            }
        }

        webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                offlineLayout.visibility = View.GONE
                webView.visibility = View.VISIBLE
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                swipeRefresh.isRefreshing = false
                progressBar.visibility = View.GONE
                view?.evaluateJavascript(DOWNLOAD_HOOK_JS, null)
            }

            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val uri = request?.url ?: return false
                val url = uri.toString()

                if (url.startsWith("whatsapp:") ||
                    url.startsWith("https://wa.me/") ||
                    url.startsWith("https://api.whatsapp.com/") ||
                    url.startsWith("tel:") ||
                    url.startsWith("mailto:") ||
                    url.startsWith("intent:")
                ) {
                    return try {
                        startActivity(Intent(Intent.ACTION_VIEW, uri))
                        true
                    } catch (e: Exception) {
                        Toast.makeText(
                            this@MainActivity,
                            "Aplikasi tujuan tidak ditemukan di HP.",
                            Toast.LENGTH_SHORT
                        ).show()
                        true
                    }
                }
                return false
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                if (request?.isForMainFrame == true) {
                    swipeRefresh.isRefreshing = false
                    progressBar.visibility = View.GONE
                    webView.visibility = View.GONE
                    offlineLayout.visibility = View.VISIBLE
                }
            }
        }

        webView.setDownloadListener { url, _, contentDisposition, mimeType, _ ->
            val fileName = URLUtil.guessFileName(url, contentDisposition, mimeType)
            when {
                url.startsWith("blob:") -> {
                    val safeMime = mimeType ?: "audio/mpeg"
                    val js = """
                        (async function() {
                            try {
                                const res = await fetch('$url');
                                const blob = await res.blob();
                                const reader = new FileReader();
                                reader.onloadend = function() {
                                    AndroidDownload.saveBase64(reader.result, '$fileName', '$safeMime');
                                };
                                reader.readAsDataURL(blob);
                            } catch (e) {
                                AndroidDownload.onError(e.toString());
                            }
                        })();
                    """.trimIndent()
                    webView.evaluateJavascript(js, null)
                }
                url.startsWith("data:") -> {
                    BlobDownloader().saveBase64(url, fileName, mimeType ?: "audio/mpeg")
                }
                else -> {
                    try {
                        val req = DownloadManager.Request(Uri.parse(url)).apply {
                            setMimeType(mimeType)
                            setTitle(fileName)
                            setDescription("Mengunduh dari YHAStudio")
                            setNotificationVisibility(
                                DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
                            )
                            setDestinationInExternalPublicDir(
                                Environment.DIRECTORY_DOWNLOADS,
                                fileName
                            )
                        }
                        val dm = getSystemService(DOWNLOAD_SERVICE) as DownloadManager
                        dm.enqueue(req)
                        Toast.makeText(this, "Mengunduh $fileName...", Toast.LENGTH_SHORT).show()
                    } catch (e: Exception) {
                        Toast.makeText(this, "Gagal mengunduh file.", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) {
                    webView.goBack()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        webView.saveState(outState)
    }

    inner class BlobDownloader {
        @JavascriptInterface
        fun saveBase64(dataUrl: String, fileName: String, mimeType: String) {
            try {
                val base64Data = dataUrl.substringAfter(",", "")
                if (base64Data.isEmpty()) {
                    onError("Data file kosong")
                    return
                }
                val bytes = Base64.decode(base64Data, Base64.DEFAULT)
                val cleanName = fileName.trim().ifEmpty { "YHAStudio_${System.currentTimeMillis()}.mp3" }
                val finalName = if (cleanName.contains(".")) cleanName else "$cleanName.mp3"

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, finalName)
                        put(MediaStore.Downloads.MIME_TYPE, mimeType)
                        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                        put(MediaStore.Downloads.IS_PENDING, 1)
                    }
                    val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    if (uri != null) {
                        contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                        values.clear()
                        values.put(MediaStore.Downloads.IS_PENDING, 0)
                        contentResolver.update(uri, values, null, null)
                    }
                } else {
                    @Suppress("DEPRECATION")
                    val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                    if (!dir.exists()) dir.mkdirs()
                    FileOutputStream(File(dir, finalName)).use { it.write(bytes) }
                }

                runOnUiThread {
                    Toast.makeText(
                        this@MainActivity,
                        "Tersimpan di folder Download: $finalName",
                        Toast.LENGTH_LONG
                    ).show()
                }
            } catch (e: Exception) {
                onError(e.message ?: "Gagal menyimpan file")
            }
        }

        @JavascriptInterface
        fun onError(message: String) {
            runOnUiThread {
                Toast.makeText(this@MainActivity, "Gagal unduh: $message", Toast.LENGTH_SHORT).show()
            }
        }
    }
}
