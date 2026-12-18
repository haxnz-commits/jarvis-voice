package app.jarvis.voice

import android.app.Activity
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast

/** Shows the Cloudflare Access login (emailed code) and keeps its cookie for API calls. */
class LoginActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val url = intent.getStringExtra("url") ?: return finish()
        val cookies = CookieManager.getInstance().apply { setAcceptCookie(true) }
        if (cookies.getCookie(url)?.contains("CF_Authorization") == true) {
            Toast.makeText(this, "Already signed in to Cloudflare", Toast.LENGTH_LONG).show()
            return finish()
        }
        val web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, page: String) {
                if (cookies.getCookie(url)?.contains("CF_Authorization") == true) {
                    cookies.flush()
                    Toast.makeText(this@LoginActivity, "Signed in", Toast.LENGTH_SHORT).show()
                    finish()
                }
            }
        }
        setContentView(web)
        web.loadUrl(url)
    }
}
