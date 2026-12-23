package com.example.vocabapp

import android.annotation.SuppressLint
import android.graphics.BitmapFactory
import android.os.Bundle
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private var ocrBridge: OcrBridge? = null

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
            webChromeClient = WebChromeClient()

            val bridge = OcrBridge(this@MainActivity, this)
            ocrBridge = bridge
            addJavascriptInterface(bridge, "AndroidOcr")

            loadUrl("file:///android_asset/vocab_app.html")
        }

        setContentView(webView)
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
        if (::webView.isInitialized) {
            webView.removeJavascriptInterface("AndroidOcr")
            webView.destroy()
        }
        super.onDestroy()
    }

    class OcrBridge(
        private val activity: MainActivity,
        private val webView: WebView
    ) {
        private val recognizer: TextRecognizer by lazy {
            TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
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

        fun close() {
            recognizer.close()
        }

        private fun sendResult(text: String, error: String?) {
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
