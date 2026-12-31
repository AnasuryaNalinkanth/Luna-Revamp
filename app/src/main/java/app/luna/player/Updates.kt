package app.luna.player

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.IntentCompat
import androidx.core.content.edit
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.UUID

/** Finds new versions on GitHub, downloads them, checks them, and hands them to Android to install. */
object Updates {
    private const val RELEASES = "https://api.github.com/repos/AnasuryaNalinkanth/Luna-Revamp/releases?per_page=10"

    @Serializable
    private data class Release(@SerialName("tag_name") val tag: String, val body: String? = null, val draft: Boolean = false, val assets: List<Asset> = emptyList())

    @Serializable
    private data class Asset(val name: String, @SerialName("browser_download_url") val url: String, val size: Long, val digest: String? = null)

    class Update internal constructor(val version: String, val notes: String, internal val url: String, internal val size: Long, internal val sha256: String)

    sealed interface State {
        data object Idle : State
        data class Offered(val update: Update) : State
        data class Downloading(val progress: Float) : State
        data class Failed(val reason: String) : State
    }

    private val scope: CoroutineScope = MainScope()
    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state

    fun version(context: Context) = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()

    /** True if there is something newer, which is then offered. Throws when GitHub can't be reached. */
    suspend fun check(context: Context): Boolean {
        val releases = withContext(Dispatchers.IO) {
            lunaJson.decodeFromString<List<Release>>(open(RELEASES).inputStream.use { it.readBytes().decodeToString() })
        }
        val newest = releases.filter { !it.draft }.maxWithOrNull { a, b -> compareVersions(a.tag, b.tag) } ?: return false
        if (compareVersions(newest.tag, version(context)) <= 0) return false
        val apk = newest.assets.find { it.name.endsWith(".apk") } ?: return false
        val sha256 = apk.digest?.removePrefix("sha256:") ?: return false
        _state.value = State.Offered(Update(newest.tag.removePrefix("v"), newest.body.orEmpty(), apk.url, apk.size, sha256))
        return true
    }

    fun dismiss() { _state.value = State.Idle }

    fun install(context: Context, update: Update) {
        val app = context.applicationContext
        scope.launch {
            _state.value = State.Downloading(0f)
            _state.value = try {
                withContext(Dispatchers.IO) { handToAndroid(app, download(app, update)) }
                State.Idle
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("LunaUpdates", "Update failed", e)
                State.Failed(if (isConnectionFailure(e)) "The connection was lost." else e.message ?: "Something went wrong.")
            }
        }
    }

    private fun open(url: String) = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 15_000
        readTimeout = 15_000
        if (responseCode != 200) throw IOException("GitHub answered $responseCode")
    }

    private fun download(context: Context, update: Update): File {
        val file = File(context.cacheDir, "update.apk")
        val hash = MessageDigest.getInstance("SHA-256")
        open(update.url).inputStream.use { from ->
            file.outputStream().use { to ->
                val buffer = ByteArray(64 * 1024)
                var done = 0L
                while (true) {
                    val read = from.read(buffer)
                    if (read < 0) break
                    to.write(buffer, 0, read)
                    hash.update(buffer, 0, read)
                    done += read
                    _state.value = State.Downloading(done.toFloat() / update.size)
                }
            }
        }
        val sha256 = hash.digest().joinToString("") { "%02x".format(it) }
        if (!sha256.equals(update.sha256, ignoreCase = true)) throw IOException("The download was damaged. Try again.")
        return file
    }

    /** Android asks the listener to confirm, and refuses anything not signed with Luna's own key. */
    private fun handToAndroid(context: Context, apk: File) {
        val installer = context.packageManager.packageInstaller
        val id = installer.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply { setAppPackageName(context.packageName) })
        installer.openSession(id).use { session ->
            session.openWrite("luna", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val secret = UUID.randomUUID().toString()
            secrets(context).edit { putString(SECRET, secret) }
            val result = Intent(context, MainActivity::class.java).setAction(INSTALL_RESULT).putExtra(SECRET, secret)
            session.commit(PendingIntent.getActivity(context, 1, result, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE).intentSender)
        }
        apk.delete()
    }

    fun onInstallResult(activity: Activity, intent: Intent) {
        if (intent.action != INSTALL_RESULT) return
        // Any app can send this, and the answer holds a screen to open. Only Android knows what Luna gave it.
        val secret = secrets(activity).getString(SECRET, null)
        if (secret == null || intent.getStringExtra(SECRET) != secret) return
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION ->
                IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)?.let(activity::startActivity)
            PackageInstaller.STATUS_SUCCESS, PackageInstaller.STATUS_FAILURE_ABORTED -> {}
            else -> Toast.makeText(activity, "Luna couldn't be updated: ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}", Toast.LENGTH_LONG).show()
        }
        intent.action = null // handled, so turning the phone does not ask again
    }

    private fun secrets(context: Context) = context.getSharedPreferences("install", Context.MODE_PRIVATE)

    private const val SECRET = "secret"
    private const val INSTALL_RESULT = "app.luna.player.INSTALL_RESULT"
}

/** Orders versions such as v2.0.0-alpha.4. A finished version comes after its own alphas. */
internal fun compareVersions(a: String, b: String): Int {
    fun parts(version: String): List<Int> {
        val (main, early) = version.removePrefix("v").split('-', limit = 2).let { it[0] to it.getOrNull(1) }
        val numbers = main.split('.').map { it.toIntOrNull() ?: 0 }
        val stage = when { early == null -> 3; early.startsWith("rc") -> 2; early.startsWith("beta") -> 1; else -> 0 }
        return List(3) { numbers.getOrElse(it) { 0 } } + stage + (early?.substringAfterLast('.')?.toIntOrNull() ?: 0)
    }
    return parts(a).zip(parts(b)).map { (x, y) -> x.compareTo(y) }.firstOrNull { it != 0 } ?: 0
}

/** Looks once at launch, quietly, and shows whatever there is to say about an update. */
@Composable
fun UpdateOffer() {
    val context = LocalContext.current
    val state by Updates.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) {
        try {
            Updates.check(context)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.i("LunaUpdates", "No update check", e)
        }
    }
    when (val now = state) {
        Updates.State.Idle -> {}
        is Updates.State.Offered -> AlertDialog(
            onDismissRequest = Updates::dismiss,
            confirmButton = { DialogButton("Update") { Updates.install(context, now.update) } },
            dismissButton = { DialogButton("Later", onClick = Updates::dismiss) },
            title = { Text("Luna ${now.update.version} is out") },
            text = { Text(plain(now.update.notes), Modifier.verticalScroll(rememberScrollState())) },
        )
        is Updates.State.Downloading -> AlertDialog(
            onDismissRequest = {}, confirmButton = {}, title = { Text("Downloading the update") },
            text = { Column(verticalArrangement = Arrangement.spacedBy(Space.small)) { LinearProgressIndicator({ now.progress }) } },
        )
        is Updates.State.Failed -> AlertDialog(
            onDismissRequest = Updates::dismiss, confirmButton = { DialogButton("OK", onClick = Updates::dismiss) },
            title = { Text("The update didn't finish") }, text = { Text(now.reason) },
        )
    }
}

/** Release notes without their Markdown marks. */
private fun plain(notes: String) = notes.replace("**", "").replace("`", "").replace(Regex("(?m)^#+ "), "").replace(Regex("(?m)^- "), "• ")
