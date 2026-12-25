package com.example.vocabapp

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import org.json.JSONObject
import java.io.File
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private var ocrBridge: OcrBridge? = null
    private var speechBridge: SpeechBridge? = null
    private var ttsBridge: TtsBridge? = null

    private var pendingSpeechLang: String = "en-US"
    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var cameraImageUri: Uri? = null
    private var pendingCameraForOcr: Boolean = false

    private val requestAudioPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                launchSpeechRecognizer(pendingSpeechLang)
            } else {
                speechBridge?.sendResult("", "permission_denied")
            }
        }

    private val requestCameraPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                if (pendingCameraForOcr) {
                    launchOcrCamera()
                } else {
                    openFileChooserWithCamera()
                }
            } else {
                if (pendingCameraForOcr) {
                    pendingCameraForOcr = false
                    ocrBridge?.sendResult("", "camera_permission_denied")
                } else {
                    filePathCallback?.onReceiveValue(null)
                    filePathCallback = null
                }
            }
        }

    private val speechRecognizerLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                val matches = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                val spokenText = matches?.firstOrNull().orEmpty()
                if (spokenText.isNotBlank()) {
                    speechBridge?.sendResult(spokenText, null)
                } else {
                    speechBridge?.sendResult("", "no_match")
                }
            } else {
                speechBridge?.sendResult("", "canceled_or_failed")
            }
        }

    private val fileChooserLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val callback = filePathCallback
            filePathCallback = null
            if (callback == null) return@registerForActivityResult

            if (result.resultCode != Activity.RESULT_OK) {
                callback.onReceiveValue(null)
                return@registerForActivityResult
            }

            val data = result.data
            val clipCount = data?.clipData?.itemCount ?: 0
            val uris = mutableListOf<Uri>()

            if (clipCount > 0) {
                for (i in 0 until clipCount) {
                    data?.clipData?.getItemAt(i)?.uri?.let { uris.add(it) }
                }
            } else if (data?.data != null) {
                uris.add(data.data!!)
            } else {
                cameraImageUri?.let { uris.add(it) }
            }

            callback.onReceiveValue(if (uris.isEmpty()) null else uris.toTypedArray())
        }

    private val ocrCameraLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val uri = cameraImageUri
            if (result.resultCode == Activity.RESULT_OK && uri != null) {
                ocrBridge?.recognizeTextFromUri(uri)
            } else {
                ocrBridge?.sendResult("", "camera_canceled")
            }
        }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = true
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE

            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?
                ): Boolean = false
            }

            webChromeClient = object : WebChromeClient() {
                override fun onShowFileChooser(
                    webView: WebView?,
                    filePathCallback: ValueCallback<Array<Uri>>?,
                    fileChooserParams: FileChooserParams?
                ): Boolean {
                    this@MainActivity.filePathCallback?.onReceiveValue(null)
                    this@MainActivity.filePathCallback = filePathCallback
                    pendingCameraForOcr = false

                    val hasCamera = ContextCompat.checkSelfPermission(
                        this@MainActivity,
                        Manifest.permission.CAMERA
                    ) == PackageManager.PERMISSION_GRANTED

                    if (hasCamera) {
                        openFileChooserWithCamera()
                    } else {
                        requestCameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                    }
                    return true
                }
            }

            val ocr = OcrBridge(this@MainActivity, this)
            ocrBridge = ocr
            addJavascriptInterface(ocr, "AndroidOcr")

            val speech = SpeechBridge(this@MainActivity, this)
            speechBridge = speech
            addJavascriptInterface(speech, "AndroidSpeech")

            val tts = TtsBridge(this@MainActivity, this)
            ttsBridge = tts
            addJavascriptInterface(tts, "AndroidTts")

            loadUrl("file:///android_asset/vocab_app.html")
        }

        setContentView(webView)
    }

    private fun createTempImageUri(): Uri? {
        return try {
            val imagesDir = File(cacheDir, "images").apply { mkdirs() }
            val imageFile = File(imagesDir, "lens_${System.currentTimeMillis()}.jpg")
            FileProvider.getUriForFile(this, "$packageName.fileprovider", imageFile)
        } catch (_: Exception) {
            null
        }
    }

    private fun openFileChooserWithCamera() {
        val photoUri = createTempImageUri()
        cameraImageUri = photoUri

        val takePictureIntent = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
            if (photoUri != null) {
                putExtra(MediaStore.EXTRA_OUTPUT, photoUri)
                addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }

        val contentIntent = Intent(Intent.ACTION_GET_CONTENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
        }

        val chooserIntent = Intent.createChooser(contentIntent, "Select or capture image").apply {
            if (takePictureIntent.resolveActivity(packageManager) != null) {
                putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf(takePictureIntent))
            }
        }

        try {
            fileChooserLauncher.launch(chooserIntent)
        } catch (_: Exception) {
            filePathCallback?.onReceiveValue(null)
            filePathCallback = null
        }
    }

    internal fun startNativeOcrCamera() {
        pendingCameraForOcr = true
        runOnUiThread {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.CAMERA
            ) == PackageManager.PERMISSION_GRANTED

            if (granted) {
                launchOcrCamera()
            } else {
                requestCameraPermissionLauncher.launch(Manifest.permission.CAMERA)
            }
        }
    }

    private fun launchOcrCamera() {
        pendingCameraForOcr = false
        val photoUri = createTempImageUri()
        cameraImageUri = photoUri
        if (photoUri == null) {
            ocrBridge?.sendResult("", "fileprovider_error")
            return
        }

        val intent = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
            putExtra(MediaStore.EXTRA_OUTPUT, photoUri)
            addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

        try {
            ocrCameraLauncher.launch(intent)
        } catch (e: Exception) {
            ocrBridge?.sendResult("", e.message ?: "camera_unavailable")
        }
    }

    internal fun startNativeSpeech(langTag: String?) {
        val normalizedLang = if (langTag.isNullOrBlank()) "en-US" else langTag.trim()
        pendingSpeechLang = normalizedLang

        runOnUiThread {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED

            if (granted) {
                launchSpeechRecognizer(normalizedLang)
            } else {
                requestAudioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
    }

    private fun launchSpeechRecognizer(langTag: String) {
        val localeTag = Locale.forLanguageTag(langTag).toLanguageTag()
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
            )
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, localeTag)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, localeTag)
            putExtra(RecognizerIntent.EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE, false)
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak now...")
        }

        try {
            speechRecognizerLauncher.launch(intent)
        } catch (e: Exception) {
            speechBridge?.sendResult("", e.message ?: "speech_unavailable")
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (::webView.isInitialized && webView.canGoBack()) {
            webView.goBack()
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    override fun onDestroy() {
        ocrBridge?.close()
        ocrBridge = null
        speechBridge = null
        ttsBridge?.shutdown()
        ttsBridge = null
        filePathCallback?.onReceiveValue(null)
        filePathCallback = null
        if (::webView.isInitialized) {
            webView.removeJavascriptInterface("AndroidOcr")
            webView.removeJavascriptInterface("AndroidSpeech")
            webView.removeJavascriptInterface("AndroidTts")
            webView.destroy()
        }
        super.onDestroy()
    }

    class TtsBridge(
        private val activity: MainActivity,
        private val webView: WebView
    ) : TextToSpeech.OnInitListener {

        private var isReady = false
        private var pendingText: String? = null
        private var pendingLang: String = "en-US"

        private val tts: TextToSpeech = TextToSpeech(activity.applicationContext, this)

        override fun onInit(status: Int) {
            if (status == TextToSpeech.SUCCESS) {
                isReady = true
                applyLocale(pendingLang)
                pendingText?.let { text ->
                    pendingText = null
                    speakInternal(text, pendingLang)
                }
            } else {
                isReady = false
                sendStatus("error", "tts_init_failed")
            }
        }

        private fun applyLocale(langTag: String) {
            val locale = Locale.forLanguageTag(if (langTag.isBlank()) "en-US" else langTag.trim())
            val res = tts.setLanguage(locale)
            if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                tts.language = Locale.US
            }
        }

        private fun speakInternal(text: String, langTag: String) {
            applyLocale(langTag)
            val utteranceId = "vocab_${System.currentTimeMillis()}"
            val result = tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
            if (result == TextToSpeech.ERROR) {
                sendStatus("error", "tts_speak_failed")
            }
        }

        @JavascriptInterface
        fun speak(text: String, langTag: String = "en-US") {
            val cleaned = text.trim()
            if (cleaned.isEmpty()) return
            activity.runOnUiThread {
                pendingLang = langTag
                if (!isReady) {
                    pendingText = cleaned
                    return@runOnUiThread
                }
                speakInternal(cleaned, langTag)
            }
        }

        @JavascriptInterface
        fun stop() {
            activity.runOnUiThread {
                tts.stop()
            }
        }

        fun shutdown() {
            tts.stop()
            tts.shutdown()
        }

        private fun sendStatus(status: String, error: String?) {
            val escapedStatus = JSONObject.quote(status)
            val escapedError = if (error == null) "null" else JSONObject.quote(error)
            activity.runOnUiThread {
                webView.evaluateJavascript(
                    "window.onNativeTtsStatus && window.onNativeTtsStatus($escapedStatus, $escapedError);",
                    null
                )
            }
        }
    }

    class SpeechBridge(
        private val activity: MainActivity,
        private val webView: WebView
    ) {
        @JavascriptInterface
        fun startSpeech(langTag: String = "en-US") {
            activity.startNativeSpeech(langTag)
        }

        @JavascriptInterface
        fun startRecognition(langTag: String = "en-US") {
            activity.startNativeSpeech(langTag)
        }

        fun sendResult(text: String, error: String?) {
            val escapedText = JSONObject.quote(text)
            val escapedError = if (error == null) "null" else JSONObject.quote(error)
            activity.runOnUiThread {
                webView.evaluateJavascript(
                    "window.onNativeSpeechResult($escapedText, $escapedError);",
                    null
                )
            }
        }
    }

    class OcrBridge(
        private val activity: MainActivity,
        private val webView: WebView
    ) {
        private val recognizer: TextRecognizer by lazy {
            TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        }

        @JavascriptInterface
        fun startCameraOcr() {
            activity.startNativeOcrCamera()
        }

        @JavascriptInterface
        fun recognizeTextFromBase64(base64Data: String) {
            val pureBase64 = base64Data.substringAfter(",", base64Data).trim()
            if (pureBase64.isEmpty()) {
                sendResult("", "empty_image")
                return
            }

            val bytes = try {
                Base64.decode(pureBase64, Base64.DEFAULT)
            } catch (e: Exception) {
                sendResult("", e.message ?: "decode_error")
                return
            }

            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            if (bitmap == null) {
                sendResult("", "invalid_bitmap")
                return
            }

            val image = InputImage.fromBitmap(bitmap, 0)
            recognizer.process(image)
                .addOnSuccessListener { visionText ->
                    sendResult(visionText.text, null)
                }
                .addOnFailureListener { e ->
                    sendResult("", e.message ?: "ocr_failed")
                }
        }

        fun recognizeTextFromUri(uri: Uri) {
            try {
                val image = InputImage.fromFilePath(activity, uri)
                recognizer.process(image)
                    .addOnSuccessListener { visionText ->
                        sendResult(visionText.text, null)
                    }
                    .addOnFailureListener { e ->
                        sendResult("", e.message ?: "ocr_failed")
                    }
            } catch (e: Exception) {
                sendResult("", e.message ?: "uri_read_failed")
            }
        }

        fun close() {
            recognizer.close()
        }

        fun sendResult(text: String, error: String?) {
            val escapedText = JSONObject.quote(text)
            val escapedError = if (error == null) "null" else JSONObject.quote(error)
            activity.runOnUiThread {
                webView.evaluateJavascript(
                    "window.onNativeOcrResult($escapedText, $escapedError);",
                    null
                )
            }
        }
    }
}
