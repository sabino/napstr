package net.napstr.nostrfy

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.view.View
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : TauriActivity() {
  private var notificationPermissionRequested = false

  override fun onCreate(savedInstanceState: Bundle?) {
    enableEdgeToEdge(
      statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
      navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
    )
    super.onCreate(savedInstanceState)
    // Older WebViews report zero CSS safe-area insets in three-button mode.
    // Inset the entire web surface once, including its fixed player and tabs.
    val content = findViewById<View>(android.R.id.content)
    content.setBackgroundColor(Color.rgb(16, 16, 18))
    ViewCompat.setOnApplyWindowInsetsListener(content) { view, insets ->
      val safe = insets.getInsets(
        WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or
          WindowInsetsCompat.Type.ime()
      )
      view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
      WindowInsetsCompat.CONSUMED
    }
    ViewCompat.requestApplyInsets(content)
    // Keep Napstr visible until the user locks the phone or leaves the app.
    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
  }

  override fun onWebViewCreate(webView: WebView) {
    super.onWebViewCreate(webView)
    // The bundled UI is secure, while private audio is served by the
    // token-protected loopback server allowed by the CSP and network policy.
    webView.settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
    MediaControlBridge.attach(webView)
    webView.addJavascriptInterface(MediaControlBridge(this), "NapstrfyMedia")
  }

  fun ensureMediaNotificationPermission() {
    if (
      Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
      ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
        PackageManager.PERMISSION_GRANTED &&
      !notificationPermissionRequested
    ) {
      notificationPermissionRequested = true
      ActivityCompat.requestPermissions(
        this,
        arrayOf(Manifest.permission.POST_NOTIFICATIONS),
        MEDIA_NOTIFICATION_PERMISSION
      )
    }
  }

  override fun onDestroy() {
    MediaControlBridge.detach()
    super.onDestroy()
  }

  companion object {
    private const val MEDIA_NOTIFICATION_PERMISSION = 7301
  }
}
