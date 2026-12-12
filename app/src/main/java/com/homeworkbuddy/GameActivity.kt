package com.homeworkbuddy

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.print.PrintAttributes
import android.print.PrintManager
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceError
import android.webkit.WebResourceResponse
import android.webkit.SslErrorHandler
import android.net.http.SslError
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Print
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

class GameActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocaleManager.wrapContext(newBase))
    }

    private var microphoneRequest: PermissionRequest? = null
    private var microphonePromptActive = false
    private val microphonePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        microphonePromptActive = false
        val request = microphoneRequest
        microphoneRequest = null
        if (request != null) {
            if (granted) request.grant(arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE))
            else {
                request.deny()
                Toast.makeText(this, R.string.game_mic_permission_denied, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun requestMicrophone(request: PermissionRequest, pageUrl: String?) {
        if (!WebMicrophonePolicy.allows(request.origin.toString(), pageUrl) ||
            PermissionRequest.RESOURCE_AUDIO_CAPTURE !in request.resources || microphonePromptActive
        ) {
            request.deny()
            return
        }
        cancelMicrophoneRequest()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            request.grant(arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE))
        } else {
            microphoneRequest = request
            microphonePromptActive = true
            microphonePermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun cancelMicrophoneRequest() {
        microphoneRequest?.deny()
        microphoneRequest = null
    }

    override fun onDestroy() {
        cancelMicrophoneRequest()
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val homework = intent.getBooleanExtra(EXTRA_HOMEWORK, false)
        val requestedTitle = intent.getStringExtra(EXTRA_TITLE)?.takeIf { it.isNotBlank() }
        val requestedPrintable = intent.getBooleanExtra(EXTRA_PRINTABLE, false)
        val requestedUrl = intent.getStringExtra(EXTRA_URL)
        val url = requestedUrl?.takeIf {
            if (homework) HomeworkLinks.isWebUrl(it) else isAllowedCyeamToolUrl(it)
        } ?: run {
            android.app.AlertDialog.Builder(this)
                .setTitle(R.string.game_cannot_open_link_title)
                .setMessage(learningPageErrorMessage(requestedUrl,
                    if (homework) getString(R.string.game_invalid_homework_link)
                    else getString(R.string.game_disallowed_tool_url)))
                .setPositiveButton(R.string.back_to_homework) { _, _ -> finish() }
                .setOnCancelListener { finish() }
                .show()
            return
        }
        hideNavigationBar()
        setContent {
            MaterialTheme {
                GameScreen(
                    initialUrl = url,
                    initialTitle = requestedTitle,
                    initialPrintable = requestedPrintable,
                    finish = ::finish,
                    homework = homework,
                    requestMicrophone = ::requestMicrophone,
                    cancelMicrophoneRequest = ::cancelMicrophoneRequest,
                ) { canceled ->
                    // A canceled WebView request is no longer valid: just forget it.
                    if (microphoneRequest === canceled) microphoneRequest = null
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        KioskPolicy(this).apply {
            markManagedActivityForeground()
            if (mode() == KioskMode.STUDY) applyForCurrentTime(this@GameActivity)
        }
        hideNavigationBar()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideNavigationBar()
    }

    private fun hideNavigationBar() {
        // Keep clock/battery visible and use the in-app back button for navigation.
        // Reapply after keyboard/dialog/external-activity focus changes.
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.navigationBars())
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        val policy = KioskPolicy(this)
        if (policy.isDeviceOwner && policy.mode() == KioskMode.STUDY) {
            Handler(Looper.getMainLooper()).postDelayed({
                if (policy.shouldRestoreStudyTask()) {
                    policy.applyForCurrentTime(this, navigate = true)
                }
            }, 200)
        }
    }

    companion object {
        const val GAME_24_URL = "https://www.cyeam.com/game/24"
        const val SUDOKU_URL = "https://www.cyeam.com/game/sudoku"
        const val TOOLS_URL = "https://homework.cyeam.com/tools"
        const val ARITHMETIC_URL = "https://homework.cyeam.com/tools/arithmetic"
        const val PINYIN_URL = "https://homework.cyeam.com/tools/pinyin"
        const val DICTIONARY_URL = "https://homework.cyeam.com/tools/dictionary"
        const val TEMPLATES_URL = "https://homework.cyeam.com/tools/templates"
        const val LEGACY_ARITHMETIC_URL = "https://www.cyeam.com/tool/arithmetic"
        const val ENGLISH_READING_URL = "https://www.cyeam.com/ai/translate"
        private const val EXTRA_URL = "game_url"
        private const val EXTRA_HOMEWORK = "homework_link"
        private const val EXTRA_TITLE = "tool_title"
        private const val EXTRA_PRINTABLE = "tool_printable"

        fun intent(context: Context, url: String, title: String? = null, printable: Boolean = false) =
            Intent(context, GameActivity::class.java)
                .putExtra(EXTRA_URL, url)
                .apply {
                    if (!title.isNullOrBlank()) putExtra(EXTRA_TITLE, title)
                    if (printable) putExtra(EXTRA_PRINTABLE, true)
                }

        fun homeworkIntent(context: Context, url: String) =
            intent(context, url).putExtra(EXTRA_HOMEWORK, true)

        /** All assignment and review web links stay in the app-owned WebView. */
        fun openHomeworkLink(context: Context, url: String) {
            require(HomeworkLinks.isWebUrl(url)) { context.getString(R.string.game_invalid_link_short) }
            context.startActivity(homeworkIntent(context, url))
        }

        internal fun isAllowedCyeamToolUrl(url: String): Boolean =
            StudyToolsCatalog.isAllowedToolUrl(url)

        internal fun isPrintableToolsUrl(url: String): Boolean {
            val uri = Uri.parse(url)
            return uri.scheme == "https" && uri.host == "homework.cyeam.com" &&
                (uri.path == "/tools" || uri.path?.startsWith("/tools/") == true)
        }

        fun titleFor(context: Context, url: String): String {
            val normalized = url.substringBefore('?').substringBefore('#').trimEnd('/')
            return when (normalized) {
                GAME_24_URL -> context.getString(R.string.tool_game_24)
                SUDOKU_URL -> context.getString(R.string.tool_sudoku)
                ARITHMETIC_URL, LEGACY_ARITHMETIC_URL -> context.getString(R.string.tool_arithmetic)
                PINYIN_URL -> context.getString(R.string.tool_pinyin)
                DICTIONARY_URL -> context.getString(R.string.tool_dictionary)
                TEMPLATES_URL -> context.getString(R.string.tool_templates)
                TOOLS_URL -> context.getString(R.string.tool_study_tools)
                ENGLISH_READING_URL -> context.getString(R.string.tool_english_reading)
                else -> if (Uri.parse(url).path == "/ai/translate") context.getString(R.string.tool_vocabulary) else context.getString(R.string.tool_study_apps)
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun GameScreen(
    initialUrl: String,
    initialTitle: String? = null,
    initialPrintable: Boolean = false,
    finish: () -> Unit,
    homework: Boolean = false,
    requestMicrophone: (PermissionRequest, String?) -> Unit,
    cancelMicrophoneRequest: () -> Unit,
    onMicrophoneRequestCanceled: (PermissionRequest) -> Unit,
) {
    var webView by remember { mutableStateOf<WebView?>(null) }
    var ttsBridge by remember { mutableStateOf<WebViewTtsBridge?>(null) }
    var currentUrl by remember(initialUrl) { mutableStateOf(initialUrl) }
    var pageError by remember { mutableStateOf<String?>(null) }
    val goBack = {
        webView?.takeIf(WebView::canGoBack)?.goBack() ?: finish()
    }
    BackHandler(onBack = goBack)

    Surface(Modifier.fillMaxSize()) {
        // Reserve space for system bars/keyboard whenever Android keeps them visible.
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            Row(
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilledTonalIconButton(onClick = goBack) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.game_back_to_study_apps))
                }
                val ctx = LocalContext.current
                val pageTitle = when {
                    homework -> stringResource(R.string.game_homework_link)
                    currentUrl == initialUrl && !initialTitle.isNullOrBlank() -> initialTitle
                    else -> GameActivity.titleFor(ctx, currentUrl)
                }
                Text(
                    pageTitle,
                    modifier = Modifier.padding(start = 14.dp),
                    fontSize = 24.sp,
                )
                Spacer(Modifier.weight(1f))
                val showPrint = (currentUrl == initialUrl && initialPrintable) || GameActivity.isPrintableToolsUrl(currentUrl)
                if (showPrint) {
                    FilledTonalIconButton(
                        onClick = {
                            val view = webView ?: return@FilledTonalIconButton
                            val printManager = ctx.getSystemService(Context.PRINT_SERVICE) as? PrintManager
                            printManager?.print(
                                pageTitle,
                                view.createPrintDocumentAdapter(pageTitle),
                                PrintAttributes.Builder().build(),
                            )
                        },
                        modifier = Modifier.padding(end = 8.dp),
                    ) {
                        Icon(Icons.Outlined.Print, stringResource(R.string.game_print_page))
                    }
                }
                FilledTonalIconButton(onClick = {
                    webView?.apply {
                        // Clear HTTP resources, preserving cookies and saved learning text.
                        clearCache(true)
                        reload()
                    }
                }) {
                    Icon(Icons.Outlined.Refresh, stringResource(R.string.game_refresh_page))
                }
            }
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { context ->
                    WebView(context).apply {
                        val bridge = WebViewTtsBridge(context).also {
                            it.attach(this)
                            ttsBridge = it
                        }
                        addJavascriptInterface(bridge, "__androidTts")
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        if (Uri.parse(initialUrl).path == "/ai/translate") {
                            // The textbook script has a stable URL and a seven-day
                            // HTTP lifetime. Always fetch current learning content.
                            settings.cacheMode = WebSettings.LOAD_NO_CACHE
                        }
                        settings.javaScriptCanOpenWindowsAutomatically = false
                        settings.setSupportMultipleWindows(false)
                        webChromeClient = object : WebChromeClient() {
                            override fun onPermissionRequest(request: PermissionRequest) {
                                requestMicrophone(request, url)
                            }

                            override fun onPermissionRequestCanceled(request: PermissionRequest) {
                                onMicrophoneRequestCanceled(request)
                            }
                        }
                        webViewClient = object : WebViewClient() {
                            override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                                cancelMicrophoneRequest()
                                bridge.cancel()
                                if (!url.isNullOrBlank()) currentUrl = url
                            }

                            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                val blocked = if (homework) !HomeworkLinks.allowsNavigation(request.url.toString())
                                    else !request.url.isCyeamUrl()
                                if (blocked && request.isForMainFrame) {
                                    pageError = learningPageErrorMessage(request.url.toString(),
                                        if (homework && !HomeworkLinks.isWebUrl(request.url.toString())) context.getString(R.string.game_nav_invalid_protocol)
                                        else if (homework) context.getString(R.string.game_nav_not_allowlisted, HomeworkLinks.studyAllowedHosts.joinToString(context.getString(R.string.list_separator_comma)))
                                        else context.getString(R.string.game_nav_cyeam_only))
                                }
                                return blocked
                            }

                            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                                if (request.isForMainFrame) {
                                    pageError = learningPageErrorMessage(request.url.toString(), context.getString(R.string.game_page_load_error, error.errorCode, error.description))
                                }
                            }

                            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                                if (request.isForMainFrame) {
                                    pageError = learningPageErrorMessage(request.url.toString(), context.getString(R.string.game_http_error, response.statusCode))
                                }
                            }

                            override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
                                handler.cancel()
                                // SSL callbacks include subresources; report only a page destination.
                                if (error.url == view.url || error.url == view.originalUrl || error.url == initialUrl) {
                                    pageError = learningPageErrorMessage(error.url, context.getString(R.string.game_ssl_error, error.primaryError))
                                }
                            }

                            override fun onPageFinished(view: WebView, url: String?) {
                                // WebView ships without the Web Speech API; back the page's
                                // speechSynthesis usage (e.g. dictation) with the device TTS.
                                view.evaluateJavascript(WebViewTtsBridge.POLYFILL_JS, null)
                            }
                        }
                        // A parent explicitly assigned this URL. Later navigations use the allowlist.
                        loadUrl(initialUrl)
                        webView = this
                    }
                },
            )
        }
    }

    pageError?.let { message ->
        AlertDialog(
            onDismissRequest = { pageError = null },
            title = { Text(stringResource(R.string.game_cannot_open_link_title)) },
            text = { Text(message) },
            confirmButton = { TextButton(onClick = { pageError = null }) { Text(stringResource(R.string.got_it)) } },
            dismissButton = { TextButton(onClick = finish) { Text(stringResource(R.string.back_to_homework)) } },
        )
    }

    DisposableEffect(Unit) {
        onDispose {
            cancelMicrophoneRequest()
            ttsBridge?.shutdown()
            ttsBridge = null
            webView?.apply {
                stopLoading()
                destroy()
            }
            webView = null
        }
    }
}

private fun Uri.isCyeamUrl(): Boolean =
    scheme == "https" && (host == "cyeam.com" || host?.endsWith(".cyeam.com") == true)
