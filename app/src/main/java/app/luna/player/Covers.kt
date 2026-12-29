package app.luna.player

import android.content.Context
import android.util.Log
import coil3.map.Mapper
import coil3.request.Options
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.URL
import java.util.UUID

/** The size kept for downloaded songs, whatever size a screen asks for. */
internal const val KEPT_COVER = 544

/**
 * Covers of downloaded songs. They are files of their own, because the image cache throws old covers away when it is
 * full. A cover is kept by its address, so an album's songs share one.
 */
object Covers {
    private lateinit var folder: File

    fun init(context: Context) = open(File(context.filesDir, "covers"))

    internal fun open(folder: File) { this.folder = folder }

    private fun file(address: String) = File(folder, UUID.nameUUIDFromBytes(coverAt(address, KEPT_COVER).toByteArray()).toString())

    /** Gives Coil the file instead of the address, unless a bigger cover is asked for. That one is tried first, and [Cover] falls back to this size. */
    object Kept : Mapper<String, File> {
        override fun map(data: String, options: Options) = kept(data)
    }

    internal fun kept(address: String) = if ((coverWidth(address) ?: 0) > KEPT_COVER) null else file(address).takeIf { it.exists() }

    /** Makes the folder hold the covers at these [addresses] and nothing else. shortcut: one that couldn't be fetched is tried again when a download is added or Luna starts, listen for the network if that is too late. */
    internal suspend fun keep(addresses: Set<String>, fetch: (String) -> ByteArray = ::fetch) = withContext(Dispatchers.IO) {
        folder.mkdirs()
        val wanted = addresses.associateBy { file(it) }
        folder.listFiles()?.forEach { if (it !in wanted) it.delete() }
        for ((file, address) in wanted) {
            ensureActive()
            if (file.exists()) continue
            try {
                // Renamed once it is whole, so half a cover is never shown.
                val part = File(folder, "${file.name}.part")
                part.writeBytes(fetch(coverAt(address, KEPT_COVER)))
                part.renameTo(file)
            } catch (e: IOException) {
                Log.w("LunaCovers", "No cover yet: ${e.javaClass.simpleName}")
            }
        }
    }

    private fun fetch(address: String) = URL(address).openConnection().run {
        connectTimeout = 10_000
        readTimeout = 10_000
        getInputStream().use { it.readBytes() }
    }
}
