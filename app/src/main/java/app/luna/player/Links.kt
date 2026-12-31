package app.luna.player

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS
import android.provider.Settings.ACTION_APP_OPEN_BY_DEFAULT_SETTINGS
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import java.net.URI
import java.net.URISyntaxException

/** What a link from outside Luna is about. */
sealed interface Link {
    data class ToSong(val id: String) : Link
    data class ToPage(val kind: Collection.Kind, val id: String) : Link

    /** An album under the ID of its list of songs, which is how YouTube Music shares albums. */
    data class ToAlbum(val list: String) : Link
    data object Other : Link
}

/** Links on their way in. The activity puts one here and the screens take it out once it is followed, so turning the phone can't follow it again. */
object Links {
    val waiting = MutableStateFlow<Link?>(null)

    /** Any app can send anything, so nothing of [intent] is used but an ID of the right shape. */
    fun take(intent: Intent) {
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return // reopened from recent apps, long after it was followed
        waiting.value = when (intent.action) {
            Intent.ACTION_SEND -> linkIn(runCatching { intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString() }.getOrNull().orEmpty())
            Intent.ACTION_VIEW -> linkTo(intent.dataString.orEmpty())
            else -> return
        }
    }

    /** Plays or opens what [link] is about. */
    suspend fun follow(link: Link, luna: Luna, player: PlayerUi) {
        fun open(kind: Collection.Kind, id: String) = luna.open(Page.Details(Collection(id, "", "", null, kind)))
        try {
            when (link) {
                is Link.ToSong -> {
                    Downloads.ready()
                    val song = Downloads.songs.value[link.id]?.song ?: YouTube.song(link.id)
                    if (song == null) luna.say("YouTube Music doesn't have this song", null) else player.play(listOf(song))
                }
                is Link.ToPage -> open(link.kind, link.id)
                is Link.ToAlbum -> YouTube.albumOf(link.list).let { if (it == null) open(Collection.Kind.PLAYLIST, link.list) else open(Collection.Kind.ALBUM, it) }
                Link.Other -> luna.say("Luna can only open songs, albums, artists and playlists from YouTube Music", null)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("LunaLinks", "Could not follow a link", e)
            luna.say(if (isConnectionFailure(e)) "No internet connection" else "YouTube didn't answer. Try the link again later.", null)
        }
        waiting.compareAndSet(link, null)
    }

    /** Android opens links in an app by itself only when the website agrees, which YouTube's doesn't, so the listener has to allow it there. */
    fun openSettings(context: Context) {
        val app = Uri.fromParts("package", context.packageName, null)
        val details = Intent(ACTION_APPLICATION_DETAILS_SETTINGS, app)
        try {
            context.startActivity(if (Build.VERSION.SDK_INT >= 31) Intent(ACTION_APP_OPEN_BY_DEFAULT_SETTINGS, app) else details)
        } catch (_: ActivityNotFoundException) {
            context.startActivity(details)
        }
    }
}

/** The first link in shared text that Luna can open. Apps often put words around it. */
internal fun linkIn(text: String): Link = Regex("""(?i)https?://\S+""").findAll(text.take(5000))
    .map { linkTo(it.value.trimEnd('.', ',', ';', ':', '!', '?', ')', ']', '}', '>', '"', '\'')) }.firstOrNull { it != Link.Other } ?: Link.Other

/** Strict on purpose: a known host, a known path, and an ID that looks like one. Anything else is [Link.Other]. */
internal fun linkTo(address: String): Link {
    val uri = try { URI(address) } catch (_: URISyntaxException) { return Link.Other }
    if (uri.scheme?.lowercase() !in setOf("https", "http") || uri.rawUserInfo != null || uri.port != -1) return Link.Other
    val path = uri.rawPath.orEmpty().trim('/').split('/')
    /** Null too when it is there twice, because then it is anybody's guess which one counts. */
    fun query(name: String) = uri.rawQuery.orEmpty().split('&').filter { it.startsWith("$name=") }.singleOrNull()?.substringAfter('=')
    val id = path.getOrNull(1)
    return when (uri.host?.lowercase()) {
        "youtu.be" -> song(path.singleOrNull())
        "music.youtube.com", "youtube.com", "www.youtube.com", "m.youtube.com" -> when {
            path == listOf("watch") -> song(query("v"))
            path == listOf("playlist") -> page(query("list")?.takeIf { it.matches(LIST) })
            path.size == 2 && path[0] == "browse" -> page(id)
            path.size == 2 && path[0] == "channel" -> page(id?.takeIf { it.matches(ARTIST) })
            else -> null
        }
        else -> null
    } ?: Link.Other
}

private fun song(id: String?) = id?.takeIf { it.matches(SONG) }?.let(Link::ToSong)

private fun page(id: String?): Link? = when {
    id == null -> null
    id.matches(ALBUM) -> Link.ToPage(Collection.Kind.ALBUM, id)
    id.matches(ARTIST) -> Link.ToPage(Collection.Kind.ARTIST, id)
    !id.removePrefix("VL").matches(LIST) -> null
    id.removePrefix("VL").startsWith("OLAK") -> Link.ToAlbum(id.removePrefix("VL"))
    else -> Link.ToPage(Collection.Kind.PLAYLIST, id.removePrefix("VL"))
}

// Not \w, which on Android also takes letters of other alphabets.
private val SONG = Regex("[A-Za-z0-9_-]{11}")
private val ALBUM = Regex("MPREb_[A-Za-z0-9_-]{8,30}")
private val ARTIST = Regex("UC[A-Za-z0-9_-]{22}")
private val LIST = Regex("(PL|OLAK5uy_|RDCLAK5uy_)[A-Za-z0-9_-]{10,60}")
