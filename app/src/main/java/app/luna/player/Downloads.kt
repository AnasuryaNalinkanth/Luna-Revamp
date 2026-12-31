package app.luna.player

import android.Manifest
import android.app.Activity
import android.app.Application
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadNotificationHelper
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors
import kotlin.concurrent.thread

class LunaApp : Application(), SingletonImageLoader.Factory {
    override fun newImageLoader(context: PlatformContext) = ImageLoader.Builder(context).components { add(Covers.Kept) }.build()

    /** Before everything else, or it would miss the crashes that keep Luna from opening. */
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        Log.init(this)
        Crashes.watch(this)
    }

    override fun onCreate() {
        super.onCreate()
        Settings.init(this)
        Loudness.init(this)
        Waves.init(this)
        MixClips.init(this)
        AudioCheck.init(this)
        AiArtists.init(this)
        BrokenSongs.init(this)
        Library.init(this)
        Account.init(this)
        Covers.init(this)
        Lyrics.init(this)
        Downloads.init(this)
        if (Build.VERSION.SDK_INT >= 30) thread { Crashes.askAndroid(this) }
    }
}

data class SongDownload(val song: Song, val state: State, val percent: Int) {
    enum class State { WAITING, DOWNLOADING, DONE, FAILED }
}

/** Media3 does the downloading: it resumes after a dropped connection and only marks a song done when every byte is there. */
@OptIn(UnstableApi::class)
object Downloads {
    lateinit var manager: DownloadManager
        private set
    lateinit var cache: Cache
        private set

    /** What was streamed lately. Apart from the downloads, because this one throws the oldest away by itself and may hold half a song. */
    lateinit var streamed: Cache
        private set

    private val scope = MainScope()
    private val _songs = MutableStateFlow<Map<String, SongDownload>>(emptyMap())

    /** Every download by song ID, oldest first. */
    val songs: StateFlow<Map<String, SongDownload>> = _songs

    /** Null until the downloads have been read, which is not the same as having none. */
    private val covers = MutableStateFlow<Set<String>?>(null)

    /** Waits for the downloads to be read, right after Luna starts. */
    suspend fun ready() { covers.first { it != null } }

    fun init(context: Context) {
        scope.launch { covers.filterNotNull().collectLatest { Covers.keep(it) } }
        scope.launch {
            ready()
            // Not LRCLIB, which is only told about songs whose lyrics the listener opens.
            combine(songs, BrokenSongs.fixes) { songs, _ ->
                songs.values.associate { Waves.key(it.song.id) to it.song.takeIf { _ -> it.state == SongDownload.State.DONE } }
            }.distinctUntilChanged().collectLatest { Lyrics.keep(it, lrclib = false) }
        }
        val database = StandaloneDatabaseProvider(context)
        cache = SimpleCache(File(context.filesDir, "downloads"), NoOpCacheEvictor(), database)
        streamed = SimpleCache(File(context.cacheDir, "songs"), LeastRecentlyUsedCacheEvictor(STREAMED_BYTES), database)
        manager = DownloadManager(context, database, cache, YouTubeDataSource.Factory(cache), Executors.newFixedThreadPool(2))
        manager.maxParallelDownloads = 2
        manager.addListener(object : DownloadManager.Listener {
            override fun onInitialized(downloadManager: DownloadManager) = refresh()
            override fun onDownloadChanged(downloadManager: DownloadManager, download: Download, finalException: Exception?) {
                if (finalException != null) Log.w("LunaDownloads", "Could not download ${download.request.id}", finalException)
                refresh()
            }
            override fun onDownloadRemoved(downloadManager: DownloadManager, download: Download) = refresh()
        })
        refresh()
    }

    fun add(context: Context, song: Song) {
        askToNotify(context)
        val request = DownloadRequest.Builder(song.id, songUri(song.id)).setData(lunaJson.encodeToString(song).toByteArray()).build()
        DownloadService.sendAddDownload(context, SongDownloadService::class.java, request, false)
    }

    /** The first download is when progress in a notification starts to mean something. After a no, Luna doesn't ask again, and downloads go on without it. */
    private fun askToNotify(context: Context) {
        if (Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        val screen = generateSequence(context) { (it as? ContextWrapper)?.baseContext }.firstNotNullOfOrNull { it as? Activity } ?: return
        if (!screen.shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)) screen.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)
    }

    fun remove(context: Context, songId: String) =
        DownloadService.sendRemoveDownload(context, SongDownloadService::class.java, songId, false)

    /** Carries on with anything left unfinished when the app was last closed. */
    fun resume(context: Context) {
        manager.resumeDownloads()
        DownloadService.start(context, SongDownloadService::class.java)
    }

    /** Safe on any thread. False for a download of the version a fix has since replaced. */
    fun isDone(uri: Uri) = manager.downloadIndex.getDownload(uri.schemeSpecificPart.substringBefore('/'))
        ?.let { it.state == Download.STATE_COMPLETED && it.request.uri == uri } == true

    private const val STREAMED_BYTES = 500L * 1024 * 1024

    /** Call on the main thread. Progress has no callback, so the screen calls this while something is downloading. */
    fun refresh() {
        val live = manager.currentDownloads.associateBy { it.request.id }
        scope.launch {
            _songs.value = withContext(Dispatchers.IO) {
                buildMap {
                    manager.downloadIndex.getDownloads().use { rows ->
                        while (rows.moveToNext()) {
                            val download = rows.download.let { live[it.request.id] ?: it }
                            if (download.state != Download.STATE_REMOVING) put(download.request.id, download.toSongDownload())
                        }
                    }
                }
            }
            covers.value = _songs.value.values.mapNotNullTo(mutableSetOf()) { it.song.artwork }
        }
    }

    private fun Download.toSongDownload() = SongDownload(
        runCatching { lunaJson.decodeFromString<Song>(request.data.decodeToString()) }.getOrElse { Song(request.id, request.id, "") },
        when (state) {
            Download.STATE_COMPLETED -> SongDownload.State.DONE
            Download.STATE_FAILED -> SongDownload.State.FAILED
            Download.STATE_DOWNLOADING -> SongDownload.State.DOWNLOADING
            else -> SongDownload.State.WAITING
        },
        percentDownloaded.toInt().coerceAtLeast(0),
    )
}

/** Keeps downloads going, with a progress notification, while Luna is in the background. */
@OptIn(UnstableApi::class)
class SongDownloadService : DownloadService(2, DEFAULT_FOREGROUND_NOTIFICATION_UPDATE_INTERVAL, CHANNEL, R.string.downloads, 0) {
    override fun getDownloadManager() = Downloads.manager

    // Android restarts this service itself when it was killed mid-download. Media3 ignores a scheduler from Android 12 on.
    // shortcut: on Android 11 and older, downloads waiting for internet may need Luna opened again, add one if that matters
    override fun getScheduler() = null

    /** Unfinished songs keep what they have, and carry on when Luna is opened again. The service ends once nothing runs. */
    override fun onTaskRemoved(rootIntent: Intent) {
        super.onTaskRemoved(rootIntent)
        if (!Settings.now.value.runWhenClosed) downloadManager.pauseDownloads()
    }

    override fun getForegroundNotification(downloads: MutableList<Download>, notMetRequirements: Int): Notification {
        val openApp = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return DownloadNotificationHelper(this, CHANNEL)
            .buildProgressNotification(this, R.drawable.ic_moon, openApp, null, downloads, notMetRequirements)
    }

    private companion object {
        const val CHANNEL = "downloads"
    }
}
