package app.luna.player

import android.app.Application
import android.content.Intent
import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LinksTest {
    private val id = "a1B2-_c3D4e"
    private val song = Link.ToSong(id)
    private val artist = "UC" + "a".repeat(22)
    private val album = "MPREb_a1B2c3D4e5F"
    private val list = "PL" + "b".repeat(32)
    private val albumList = "OLAK5uy_" + "c".repeat(33)

    @Before
    fun start() { Links.waiting.value = null }

    @Test
    fun `songs, albums, artists and playlists`() {
        for (link in listOf(
            "https://music.youtube.com/watch?v=$id", "https://music.youtube.com/watch?v=$id&si=AbC", "https://music.youtube.com/watch?list=RDAMVM$id&v=$id",
            "http://www.youtube.com/watch?v=$id#t=3", "https://m.youtube.com/watch/?v=$id", "HTTPS://YouTu.be/$id?si=x", "https://youtube.com/watch?app=desktop&v=$id",
        )) assertEquals(link, song, linkTo(link))
        assertEquals(Link.ToPage(Collection.Kind.ALBUM, album), linkTo("https://music.youtube.com/browse/$album"))
        assertEquals(Link.ToAlbum(albumList), linkTo("https://music.youtube.com/playlist?list=$albumList&si=x"))
        assertEquals(Link.ToPage(Collection.Kind.ARTIST, artist), linkTo("https://music.youtube.com/channel/$artist?si=x"))
        assertEquals(Link.ToPage(Collection.Kind.ARTIST, artist), linkTo("https://music.youtube.com/browse/$artist"))
        assertEquals(Link.ToPage(Collection.Kind.PLAYLIST, list), linkTo("https://www.youtube.com/playlist?list=$list"))
        assertEquals(Link.ToPage(Collection.Kind.PLAYLIST, list), linkTo("https://music.youtube.com/browse/VL$list"))
    }

    @Test
    fun `odd and hostile links are refused`() {
        for (link in listOf(
            "", " ", "https://", "https:///watch?v=$id", "not a link", id, "luna:$id", "//youtu.be/$id", "ftp://youtu.be/$id", "file:///watch?v=$id", "javascript:https://youtu.be/$id", "content://youtu.be/$id",
            // Another host that looks like it
            "https://music.youtube.com.evil.com/watch?v=$id", "https://evilyoutube.com/watch?v=$id", "https://evil.com/https://youtu.be/$id", "https://evil.com?https://youtu.be/$id",
            "https://music.youtube.com@evil.com/watch?v=$id", "https://evil.com@youtu.be/$id", "https://evil.com#@youtu.be/$id", "https://evil.com\\@youtu.be/$id", "https://youtu.be:8080/$id", "https://yоutu.be/$id",
            // An ID that isn't one
            "https://youtu.be/", "https://youtu.be/short", "https://youtu.be/${id}x", "https://youtu.be/$id/more", "https://youtu.be/a1B2%2F..D4e", "https://youtu.be/a1B2/../D4e", "https://youtu.be/éééééééééé1",
            "https://youtu.be/$id\n", "https://music.youtube.com/watch", "https://music.youtube.com/watch?v=", "https://music.youtube.com/watch?vv=$id", "https://music.youtube.com/watch?v=$id&v=bbbbbbbbbbb",
            "https://music.youtube.com/watch?v=$id' OR 1=1", "https://music.youtube.com/browse/../$album", "https://music.youtube.com/browse/FEmusic_home", "https://music.youtube.com/channel/$album",
            // The listener's own lists, which need an account
            "https://music.youtube.com/playlist?list=LM", "https://music.youtube.com/playlist?list=WL", "https://music.youtube.com/playlist?list=$album",
            "https://music.youtube.com/", "https://www.youtube.com/@someone", "https://music.youtube.com/search?q=$id",
        )) assertEquals(link, Link.Other, linkTo(link))
    }

    @Test
    fun `the link is found in what other apps share with it`() {
        assertEquals(song, linkIn("Listen to this: https://music.youtube.com/watch?v=$id&feature=share. It's good"))
        assertEquals(song, linkIn("(https://youtu.be/$id)"))
        assertEquals(song, linkIn("https://evil.com/$id https://youtu.be/$id"))
        assertEquals(Link.Other, linkIn("no link, only $id"))
        assertEquals(Link.Other, linkIn("https://".repeat(200_000)))
        assertEquals(Link.Other, linkIn("x".repeat(1_000_000) + " https://youtu.be/$id"))
    }

    @Test
    fun `only a share or a link counts, and not one from the past`() {
        Links.take(Intent(Intent.ACTION_MAIN).putExtra(Intent.EXTRA_TEXT, "https://youtu.be/$id"))
        assertNull(Links.waiting.value)
        val share = Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_TEXT, "https://youtu.be/$id")
        Links.take(Intent(share).addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY))
        assertNull(Links.waiting.value)
        Links.take(share)
        assertEquals(song, Links.waiting.value)
        Links.take(Intent(Intent.ACTION_VIEW)) // without an address
        assertEquals(Link.Other, Links.waiting.value)
        Links.take(Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_TEXT, 5))
        assertEquals(Link.Other, Links.waiting.value)
    }

    @Test
    fun `Android offers Luna for these links and no others`() {
        val context = RuntimeEnvironment.getApplication()
        fun offered(link: String) = context.packageManager.queryIntentActivities(Intent(Intent.ACTION_VIEW, Uri.parse(link)).addCategory(Intent.CATEGORY_BROWSABLE), 0).isNotEmpty()
        for (link in listOf("https://music.youtube.com/watch?v=$id", "https://music.youtube.com/browse/$album", "https://www.youtube.com/watch?v=$id", "https://youtu.be/$id")) assertEquals(link, true, offered(link))
        for (link in listOf("https://music.youtube.com/", "https://www.youtube.com/feed", "https://example.com/watch")) assertEquals(link, false, offered(link))
    }
}
