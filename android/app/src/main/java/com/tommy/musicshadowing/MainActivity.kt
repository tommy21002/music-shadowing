package com.tommy.musicshadowing

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.webkit.WebViewAssetLoader
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private var tts: TextToSpeech? = null
    @Volatile
    private var ttsReady: Boolean = false
    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var fallbackLoaded: Boolean = false

    companion object {
        private const val ONLINE_URL = "https://tommy21002.github.io/music-shadowing/"
        private const val LOCAL_FALLBACK_URL = "https://appassets.androidplatform.net/assets/www/index.html"
    }

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val cb = filePathCallback
        filePathCallback = null
        if (cb == null) return@registerForActivityResult
        val uris = WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data)
        cb.onReceiveValue(uris)
    }

    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ -> }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        requestNotificationPermissionIfNeeded()
        initTextToSpeech()

        webView = WebView(this).apply {
            setBackgroundColor(0xFF0F172A.toInt())
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.allowFileAccess = true
            settings.allowContentAccess = true
            settings.cacheMode = WebSettings.LOAD_DEFAULT
        }

        val root = FrameLayout(this).apply {
            setBackgroundColor(0xFF0B1120.toInt())
            addView(
                webView,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
        }
        setContentView(root)

        // Android 15以降のEdge-to-Edgeで時計・バッテリーや下部バーと被らないよう余白を確保
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(root)

        val assetLoader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()

        webView.addJavascriptInterface(AndroidBridge(), "AndroidBridge")

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val u = request?.url ?: return false
                val host = (u.host ?: "").lowercase(Locale.US)
                if (host.contains("youtube.com") || host == "youtu.be") {
                    openExternalUrlInternal(u.toString())
                    return true
                }
                return false
            }

            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest
            ): WebResourceResponse? {
                return assetLoader.shouldInterceptRequest(request.url)
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame == true && !fallbackLoaded) {
                    fallbackLoaded = true
                    view?.loadUrl(LOCAL_FALLBACK_URL)
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (ttsReady) {
                    notifyVoicesReady()
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                this@MainActivity.filePathCallback?.onReceiveValue(null)
                this@MainActivity.filePathCallback = filePathCallback
                return try {
                    val intent = fileChooserParams?.createIntent() ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "*/*"
                    }
                    fileChooserLauncher.launch(intent)
                    true
                } catch (_: Exception) {
                    this@MainActivity.filePathCallback = null
                    false
                }
            }
        }

        ShadowingPlaybackService.onMediaAction = { action ->
            runOnUiThread {
                val safe = action.replace("'", "")
                webView.evaluateJavascript("window.__onAndroidMediaAction && window.__onAndroidMediaAction('$safe');", null)
            }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                moveTaskToBack(true)
            }
        })

        // 常に最新の公開版を読み込み、自動反映させる（localStorageの曲・合言葉は保持）
        webView.clearCache(true)
        webView.loadUrl(ONLINE_URL)
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun initTextToSpeech() {
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                ttsReady = true
                tts?.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}
                    override fun onDone(utteranceId: String?) {
                        if (utteranceId != null) notifySpeakDone(utteranceId)
                    }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        if (utteranceId != null) notifySpeakDone(utteranceId)
                    }
                    override fun onError(utteranceId: String?, errorCode: Int) {
                        if (utteranceId != null) notifySpeakDone(utteranceId)
                    }
                    override fun onStop(utteranceId: String?, interrupted: Boolean) {
                        if (utteranceId != null) notifySpeakDone(utteranceId)
                    }
                })
                notifyVoicesReady()
            }
        }
    }

    private fun notifyVoicesReady() {
        runOnUiThread {
            if (::webView.isInitialized) {
                webView.evaluateJavascript("window.__onAndroidVoicesReady && window.__onAndroidVoicesReady();", null)
            }
        }
    }

    private fun notifySpeakDone(reqId: String) {
        val safe = reqId.replace("'", "")
        runOnUiThread {
            if (::webView.isInitialized) {
                webView.evaluateJavascript("window.__onAndroidSpeakDone && window.__onAndroidSpeakDone('$safe');", null)
            }
        }
    }

    private fun openExternalUrlInternal(url: String) {
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
        } catch (_: Exception) {}
    }

    inner class AndroidBridge {
        @JavascriptInterface
        fun openExternalUrl(url: String) {
            if (url.isBlank()) return
            runOnUiThread {
                openExternalUrlInternal(url)
            }
        }

        @JavascriptInterface
        fun getVoicesJson(): String {
            val arr = JSONArray()
            val engine = tts
            if (!ttsReady || engine == null) return "[]"
            try {
                val voices = engine.voices ?: return "[]"
                val filtered = voices
                    .filter { v ->
                        val lang = v.locale?.language?.lowercase(Locale.US) ?: ""
                        lang == "ja" || lang == "en"
                    }
                    .sortedWith(
                        compareBy<android.speech.tts.Voice>(
                            { it.isNetworkConnectionRequired },
                            { -it.quality },
                            { it.name }
                        )
                    )
                for (v in filtered) {
                    val obj = JSONObject()
                    obj.put("name", v.name)
                    obj.put("lang", v.locale.toLanguageTag())
                    arr.put(obj)
                }
            } catch (_: Exception) {}
            return arr.toString()
        }

        @JavascriptInterface
        fun speak(
            text: String,
            lang: String,
            rate: Float,
            pitch: Float,
            voiceName: String,
            reqId: String
        ) {
            val engine = tts
            if (!ttsReady || engine == null || text.isBlank()) {
                notifySpeakDone(reqId)
                return
            }
            try {
                val matched = if (voiceName.isNotBlank()) {
                    engine.voices?.firstOrNull { it.name == voiceName }
                } else {
                    null
                }
                if (matched != null) {
                    engine.voice = matched
                } else {
                    val locale = Locale.forLanguageTag(lang.ifBlank { "ja-JP" })
                    engine.language = locale
                }
                engine.setSpeechRate(rate.coerceIn(0.4f, 2.0f))
                engine.setPitch(pitch.coerceIn(0.5f, 2.0f))
                val res = engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, reqId)
                if (res != TextToSpeech.SUCCESS) {
                    notifySpeakDone(reqId)
                }
            } catch (_: Exception) {
                notifySpeakDone(reqId)
            }
        }

        @JavascriptInterface
        fun stopSpeak() {
            try {
                tts?.stop()
            } catch (_: Exception) {}
        }

        @JavascriptInterface
        fun setPlaybackState(playing: Boolean, title: String, artist: String, album: String) {
            val intent = Intent(this@MainActivity, ShadowingPlaybackService::class.java).apply {
                action = ShadowingPlaybackService.ACTION_START_OR_UPDATE
                putExtra(ShadowingPlaybackService.EXTRA_PLAYING, playing)
                if (title.isNotBlank()) putExtra(ShadowingPlaybackService.EXTRA_TITLE, title)
                if (artist.isNotBlank()) putExtra(ShadowingPlaybackService.EXTRA_ARTIST, artist)
                if (album.isNotBlank()) putExtra(ShadowingPlaybackService.EXTRA_ALBUM, album)
            }
            ContextCompat.startForegroundService(this@MainActivity, intent)
        }

        @JavascriptInterface
        fun updateMetadata(title: String, artist: String, album: String, playing: Boolean) {
            if (!playing) return
            val intent = Intent(this@MainActivity, ShadowingPlaybackService::class.java).apply {
                action = ShadowingPlaybackService.ACTION_START_OR_UPDATE
                putExtra(ShadowingPlaybackService.EXTRA_PLAYING, true)
                putExtra(ShadowingPlaybackService.EXTRA_TITLE, title)
                putExtra(ShadowingPlaybackService.EXTRA_ARTIST, artist)
                putExtra(ShadowingPlaybackService.EXTRA_ALBUM, album)
            }
            ContextCompat.startForegroundService(this@MainActivity, intent)
        }
    }

    override fun onDestroy() {
        ShadowingPlaybackService.onMediaAction = null
        try {
            startService(Intent(this, ShadowingPlaybackService::class.java).apply {
                action = ShadowingPlaybackService.ACTION_STOP_SERVICE
            })
        } catch (_: Exception) {}
        try {
            tts?.stop()
            tts?.shutdown()
        } catch (_: Exception) {}
        super.onDestroy()
    }
}
