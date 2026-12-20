package com.example.vocabapp

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.io.File
import java.util.Locale

class MainActivity : AppCompatActivity(), TextToSpeech.OnInitListener {

    private lateinit var webView: WebView
    private var tts: TextToSpeech? = null
    private var ttsReady = false

    private var pendingWebPermissionRequest: PermissionRequest? = null
    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var cameraImageUri: Uri? = null

    private val textRecognizer by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    private val permissionsLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
            val req = pendingWebPermissionRequest
            pendingWebPermissionRequest = null
            if (req != null) {
                val cameraOk = results[Manifest.permission.CAMERA] == true
                val micOk = results[Manifest.permission.RECORD_AUDIO] == true
                val granted = req.resources.filter { res ->
                    (res == PermissionRequest.RESOURCE_VIDEO_CAPTURE && cameraOk) ||
                        (res == PermissionRequest.RESOURCE_AUDIO_CAPTURE && micOk)
                }.toTypedArray()

                if (granted.isNotEmpty()) {
                    req.grant(granted)
                } else {
                    req.deny()
                }
            }
        }

    private val speechRecognizerLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val text = result.data
                ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()
                ?.replace("'", "\\'")
                ?: ""
            runOnUiThread {
                webView.evaluateJavascript("window.onNativeSpeechResult && window.onNativeSpeechResult('$text');", null)
            }
        }

    private val cameraLauncher =
        registerForActivityResult(ActivityResultContracts.TakePicture()) { success ->
            val cb = filePathCallback
            filePathCallback = null
            val uri = cameraImageUri

            if (!success || uri == null) {
                cb?.onReceiveValue(null)
                return@registerForActivityResult
            }

            cb?.onReceiveValue(arrayOf(uri))
            runOcrOnUri(uri)
        }

    private val fileChooserLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val cb = filePathCallback
            filePathCallback = null
            if (cb == null) return@registerForActivityResult

            val data = result.data
            val uris: Array<Uri>? = when {
                data == null -> null
                data.clipData != null -> {
                    val clip = data.clipData!!
                    Array(clip.itemCount) { i -> clip.getItemAt(i).uri }
                }
                data.data != null -> arrayOf(data.data!!)
                else -> null
            }
            cb.onReceiveValue(uris)
        }

    private fun createTempImageUri(): Uri {
        val imagesDir = File(cacheDir, "images").apply { mkdirs() }
        val imageFile = File(imagesDir, "lens_${System.currentTimeMillis()}.jpg")
        return FileProvider.getUriForFile(this, "${packageName}.fileprovider", imageFile)
    }

    private fun runOcrOnUri(uri: Uri) {
        try {
            val image = InputImage.fromFilePath(this, uri)
            textRecognizer.process(image)
                .addOnSuccessListener { visionText ->
                    val raw = visionText.text.trim()
                    val candidate = raw
                        .split(Regex("\\s+"))
                        .firstOrNull { it.any { ch -> ch.isLetter() } }
                        ?.replace(Regex("^[^A-Za-z]+|[^A-Za-z'-]+$"), "")
                        ?: ""

                    val safeCandidate = candidate
                        .replace("\\", "\\\\")
                        .replace("'", "\\'")
                    val safeRaw = raw
                        .replace("\\", "\\\\")
                        .replace("'", "\\'")
                        .replace("\n", " ")

                    runOnUiThread {
                        webView.evaluateJavascript(
                            "window.onNativeOcrResult && window.onNativeOcrResult('$safeCandidate', '$safeRaw');",
                            null
                        )
                    }
                }
                .addOnFailureListener {
                    runOnUiThread {
                        webView.evaluateJavascript(
                            "window.onNativeOcrResult && window.onNativeOcrResult('', '');",
                            null
                        )
                    }
                }
        } catch (_: Exception) {
            runOnUiThread {
                webView.evaluateJavascript(
                    "window.onNativeOcrResult && window.onNativeOcrResult('', '');",
                    null
                )
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        tts = TextToSpeech(this, this)

        webView = WebView(this).apply {
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = true
                allowContentAccess = true
                mediaPlaybackRequiresUserGesture = false
                mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            }

            addJavascriptInterface(AndroidBridge(), "Android")

            webViewClient = WebViewClient()

            webChromeClient = object : WebChromeClient() {
                override fun onPermissionRequest(request: PermissionRequest) {
                    runOnUiThread {
                        val needed = mutableListOf<String>()
                        val resources = request.resources

                        if (resources.contains(PermissionRequest.RESOURCE_VIDEO_CAPTURE) &&
                            ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.CAMERA)
                            != PackageManager.PERMISSION_GRANTED
                        ) {
                            needed.add(Manifest.permission.CAMERA)
                        }

                        if (resources.contains(PermissionRequest.RESOURCE_AUDIO_CAPTURE) &&
                            ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO)
                            != PackageManager.PERMISSION_GRANTED
                        ) {
                            needed.add(Manifest.permission.RECORD_AUDIO)
                        }

                        if (needed.isEmpty()) {
                            request.grant(resources)
                        } else {
                            pendingWebPermissionRequest = request
                            permissionsLauncher.launch(needed.toTypedArray())
                        }
                    }
                }

                override fun onShowFileChooser(
                    webView: WebView?,
                    filePathCallback: ValueCallback<Array<Uri>>?,
                    fileChooserParams: FileChooserParams?
                ): Boolean {
                    this@MainActivity.filePathCallback?.onReceiveValue(null)
                    this@MainActivity.filePathCallback = filePathCallback

                    val hasCameraPerm = ContextCompat.checkSelfPermission(
                        this@MainActivity, Manifest.permission.CAMERA
                    ) == PackageManager.PERMISSION_GRANTED

                    if (!hasCameraPerm) {
                        permissionsLauncher.launch(arrayOf(Manifest.permission.CAMERA))
                    }

                    return try {
                        val uri = createTempImageUri()
                        cameraImageUri = uri
                        cameraLauncher.launch(uri)
                        true
                    } catch (_: Exception) {
                        val fallbackIntent = Intent(Intent.ACTION_GET_CONTENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = "image/*"
                        }
                        try {
                            fileChooserLauncher.launch(fallbackIntent)
                            true
                        } catch (_: Exception) {
                            this@MainActivity.filePathCallback = null
                            false
                        }
                    }
                }
            }

            loadUrl("file:///android_asset/vocab_app.html")
        }

        setContentView(webView)
        requestInitialPermissionsIfNeeded()
    }

    private fun requestInitialPermissionsIfNeeded() {
        val missing = listOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.CAMERA
        ).filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            permissionsLauncher.launch(missing.toTypedArray())
        }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts?.language = Locale.US
            ttsReady = true
        }
    }

    override fun onDestroy() {
        textRecognizer.close()
        tts?.stop()
        tts?.shutdown()
        super.onDestroy()
    }

    inner class AndroidBridge {
        @JavascriptInterface
        fun speak(text: String, lang: String = "en-US") {
            if (!ttsReady || text.isBlank()) return
            runOnUiThread {
                val locale = if (lang.startsWith("ar")) Locale("ar") else Locale.US
                tts?.language = locale
                tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "vocab_tts")
            }
        }

        @JavascriptInterface
        fun startSpeechInput(lang: String = "en-US") {
            runOnUiThread {
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
                }
                try {
                    speechRecognizerLauncher.launch(intent)
                } catch (_: Exception) {
                    webView.evaluateJavascript("window.onNativeSpeechResult && window.onNativeSpeechResult('');", null)
                }
            }
        }
    }
}
