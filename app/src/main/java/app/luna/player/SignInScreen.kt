package app.luna.player

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri

private const val MUSIC = "https://music.youtube.com"
private const val START = "https://accounts.google.com/ServiceLogin?service=youtube&continue=https%3A%2F%2Fwww.youtube.com%2Fsignin%3Faction_handle_signin%3Dtrue%26next%3Dhttps%253A%252F%252Fmusic.youtube.com%252F"

@Composable
fun SignInScreen() = Column(Modifier.fillMaxSize()) {
    val luna = LocalLuna.current
    var started by remember { mutableStateOf(false) }
    BackBar()
    if (started) {
        GooglePage { cookie ->
            Account.signIn(cookie)
            luna.back()
        }
    } else {
        Column(Modifier.padding(horizontal = Space.edge), Arrangement.spacedBy(Space.large)) {
            Text("Bring your music", style = MaterialTheme.typography.headlineLarge)
            Text("Sign in with Google to copy your liked songs, saved albums, artists and playlists from YouTube Music into Luna.")
            Text("Nothing in your account is changed. Google handles your password, and Luna keeps the sign-in encrypted on this phone and sends it only to Google. Songs still play signed out.")
            Text(
                "This is not an official YouTube feature. Google could block it, and an account's safety can't be guaranteed, so use one you're comfortable with.",
                color = Night.quiet,
            )
            Button({ started = true }, Modifier.fillMaxWidth()) { Text("Continue to Google") }
        }
    }
}

/** Google's own page. It ends on YouTube Music, and the session is then in its cookies. */
@SuppressLint("SetJavaScriptEnabled") // Google's sign-in does not work without it
@Composable
private fun GooglePage(onSignedIn: (String) -> Unit) = Column(Modifier.fillMaxSize().imePadding()) {
    var host by remember { mutableStateOf("accounts.google.com") }
    Text(host, Modifier.padding(horizontal = Space.edge, vertical = Space.small), style = MaterialTheme.typography.bodySmall, color = Night.quiet)
    AndroidView(
        { context ->
            WebView(context).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                webViewClient = object : WebViewClient() {
                    private var done = false

                    override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                        host = url.toUri().host.orEmpty()
                    }

                    override fun onPageFinished(view: WebView, url: String) {
                        if (done || url.toUri().host != MUSIC.toUri().host) return
                        val cookie = CookieManager.getInstance().getCookie(MUSIC)?.takeIf(::isSession) ?: return
                        done = true
                        onSignedIn(cookie)
                    }
                }
                loadUrl(START)
            }
        },
        Modifier.fillMaxSize(),
        onRelease = {
            // The only copy left is the encrypted one.
            it.destroy()
            CookieManager.getInstance().run { removeAllCookies(null); flush() }
            WebStorage.getInstance().deleteAllData()
        },
    )
}

/** Visitors get cookies too. Only a signed-in one has this. */
internal fun isSession(cookie: String) = cookie.split(";").any { it.trim().startsWith("SAPISID=") && it.trim().length > "SAPISID=".length }
