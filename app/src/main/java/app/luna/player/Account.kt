package app.luna.player

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import androidx.core.content.edit
import com.metrolist.innertubex.InnerTubeHttpException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The listener's YouTube Music session, used for one thing: copying their library into Luna. Nothing is ever changed there.
 * Whoever has the session can use the account, so it is encrypted with a key that cannot leave the phone, never logged,
 * and given only to [YouTube.library]. Search and playback stay anonymous.
 */
object Account {
    sealed interface State {
        data object SignedOut : State
        data class SignedIn(val about: String) : State
        data class Importing(val step: String) : State
    }

    private lateinit var file: SharedPreferences
    private val scope = MainScope()
    private var importing: Job? = null
    private val _state = MutableStateFlow<State>(State.SignedOut)
    val state: StateFlow<State> = _state
    private val _profile = MutableStateFlow<Profile?>(null)

    /** Null when signed out, or when YouTube did not say. */
    val profile: StateFlow<Profile?> = _profile

    fun init(context: Context) {
        file = context.getSharedPreferences("account", Context.MODE_PRIVATE)
        _profile.value = file.getString(PROFILE, null)?.let(lunaJson::decodeFromString)
        if (file.contains(SESSION)) _state.value = State.SignedIn("Tap to bring in anything new")
    }

    fun signIn(cookie: String) {
        file.edit { putString(SESSION, Vault.lock(cookie)) }
        import()
    }

    /** Forgets the session, and what was copied with it if [removeMusic]. */
    fun signOut(removeMusic: Boolean = false) {
        importing?.cancel()
        if (removeMusic) Library.removeImported()
        file.edit { clear() }
        _profile.value = null
        _state.value = State.SignedOut
    }

    fun import() {
        if (_state.value is State.Importing) return
        val cookie = file.getString(SESSION, null)?.let(Vault::open) ?: return signOut()
        _state.value = State.Importing("Starting…")
        importing = scope.launch {
            val result = try {
                showProfile(cookie)
                val found = YouTube.library(cookie) { _state.value = State.Importing(it) }
                Library.import(found)
                found.summary()
            } catch (e: CancellationException) {
                throw e
            } catch (e: InnerTubeHttpException) {
                Log.w("LunaAccount", "Import refused")
                "YouTube Music refused. Sign out and in again."
            } catch (e: Exception) {
                Log.w("LunaAccount", "Import failed: ${e.javaClass.simpleName}")
                "Couldn't finish. Check your internet and tap to try again."
            }
            _state.value = State.SignedIn(result)
        }
    }

    /** Only for show, so the import goes on without it. */
    private suspend fun showProfile(cookie: String) {
        try {
            val profile = YouTube.profile(cookie) ?: return
            file.edit { putString(PROFILE, lunaJson.encodeToString(profile)) }
            _profile.value = profile
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("LunaAccount", "No profile: ${e.javaClass.simpleName}")
        }
    }

    private const val SESSION = "session"
    private const val PROFILE = "profile"
}

@Serializable
data class Profile(val name: String, val photo: String?)

/** What was found in a YouTube Music library, newest first. */
class Found(val liked: List<Song>, val saved: List<Collection>, val playlists: List<FoundPlaylist>) {
    fun summary(): String {
        if (liked.isEmpty() && saved.isEmpty() && playlists.isEmpty()) return "Nothing found. If that's wrong, sign out and in again."
        val artists = saved.count { it.kind == Collection.Kind.ARTIST }
        return "Found ${liked.size} likes, ${saved.size - artists} albums, $artists artists and ${playlists.size} playlists"
    }
}

class FoundPlaylist(val id: String, val name: String, val songs: List<Song>)

/** Encrypts with a key kept by Android's secure storage, which never hands it out, not even to Luna. */
private object Vault {
    private const val KEY = "account"
    private const val IV_BYTES = 12

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEY, null) as SecretKey?)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(
                KeyGenParameterSpec.Builder(KEY, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build(),
            )
        }.generateKey()
    }

    private fun cipher() = Cipher.getInstance("AES/GCM/NoPadding")

    fun lock(text: String): String {
        val cipher = cipher().apply { init(Cipher.ENCRYPT_MODE, key()) }
        return Base64.encodeToString(cipher.iv + cipher.doFinal(text.toByteArray()), Base64.NO_WRAP)
    }

    /** Null when it cannot be read any more, for example after the phone's keys were reset. */
    fun open(locked: String): String? = runCatching {
        val bytes = Base64.decode(locked, Base64.NO_WRAP)
        cipher().run {
            init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, IV_BYTES))
            doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES).decodeToString()
        }
    }.getOrNull()
}
