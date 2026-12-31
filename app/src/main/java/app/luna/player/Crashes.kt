package app.luna.player

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.content.edit
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** Keeps the last problem on the phone, with what Luna did before it, for the listener to share if they want to. */
object Crashes {
    private fun file(context: Context) = File(context.filesDir, "problem.txt")

    fun watch(context: Context) {
        File(context.filesDir, "crash.txt").delete() // from before beta 3, with messages that can quote anything
        val android = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            // Whatever happens here, Android still has to close Luna the usual way.
            runCatching { note(context, "On ${clean(thread.name)}\n${trace(error, all = true)}") }
            android?.uncaughtException(thread, error)
        }
    }

    fun note(context: Context, what: String, at: LocalDateTime = LocalDateTime.now()) {
        val text = "${about(context)}\n${at.truncatedTo(ChronoUnit.SECONDS)}\n\n${cutEnd(Log.marked(withoutLinks(what)), 12_000).trimEnd()}\n\n$BEFORE\n${Log.last(8000)}"
        try {
            file(context).writeText(text)
        } catch (_: IOException) {
            // A full phone.
        }
    }

    fun last(context: Context): String? = file(context).takeIf { it.isFile }?.readText()

    fun forget(context: Context) { file(context).delete() }

    /** Everything there is to share. Songs in it are still marked, see [withoutSongs]. Reads files. */
    fun report(context: Context): String {
        val problem = last(context) ?: return "${about(context)}\n\n$LATELY\n${Log.last(MOST)}"
        val told = problem.lines().toSet()
        val since = Log.last(MOST).lines().filter { it !in told }.joinToString("\n")
        return "$problem\n$LATELY\n${cutStart(since, MOST - problem.length)}"
    }

    /**
     * Freezes and crashes in native code end Luna before it can note anything, but Android remembers why it closed. Call it off the main thread.
     * shortcut: of a native crash only its kind, read the places from Android's trace if one ever needs finding
     */
    @RequiresApi(Build.VERSION_CODES.R)
    fun askAndroid(context: Context) {
        val seen = context.getSharedPreferences("exits", Context.MODE_PRIVATE)
        val since = seen.getLong("until", Long.MAX_VALUE) // the first time, what is there is from an older Luna
        val exits = context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(null, 0, 0).filter { it.processName == context.packageName }
        seen.edit { putLong("until", maxOf(exits.maxOfOrNull { it.timestamp } ?: 0, if (since == Long.MAX_VALUE) System.currentTimeMillis() else since)) }
        val new = exits.filter { it.timestamp > since }
        new.forEach { Log.i("Luna", "Closed at ${time(it.timestamp)}, reason ${it.reason}, status ${it.status}") }
        val worst = new.filter { it.reason == ApplicationExitInfo.REASON_ANR || it.reason == ApplicationExitInfo.REASON_CRASH_NATIVE }.maxByOrNull { it.timestamp } ?: return
        if (worst.timestamp < file(context).lastModified()) return // a newer problem is there already
        val what = if (worst.reason == ApplicationExitInfo.REASON_CRASH_NATIVE) "Crashed in native code, signal ${worst.status}" else {
            val places = runCatching { worst.traceInputStream?.bufferedReader()?.useLines(::mainThread) }.getOrNull()
            "Stopped answering\n${places.orEmpty()}"
        }
        note(context, what, time(worst.timestamp))
    }

    private fun time(ms: Long) = LocalDateTime.ofInstant(Instant.ofEpochMilli(ms), ZoneId.systemDefault())

    private const val MOST = 30_000 // more can be too much to share
    private const val BEFORE = "Before that:"
    private const val LATELY = "Lately:"
}

internal fun about(context: Context) = "Luna ${Updates.version(context)}, Android ${Build.VERSION.RELEASE}, ${Build.MANUFACTURER} ${Build.MODEL}"

/** Of all the threads Android writes down for a freeze, the one that froze. */
internal fun mainThread(trace: Sequence<String>) = trace.dropWhile { !it.startsWith("\"main\"") }.takeWhile { it.isNotBlank() }.take(80).joinToString("\n")

/** A song's link is signed for this phone's connection, so it doesn't belong in a report. */
internal fun withoutLinks(text: String) = text.replace(Regex("""(?i)https?://[^\s"')]+"""), "[link]")

private val song = Regex("""\[song ([\w-]{11})]""")

/** What was played is the listener's business. The same song has the same number all through [report]. */
internal fun withoutSongs(report: String): String {
    val numbers = mutableMapOf<String, Int>()
    return song.replace(report) { "song ${numbers.getOrPut(it.groupValues[1]) { numbers.size + 1 }}" }
}

internal fun withSongs(report: String) = song.replace(report) { it.groupValues[1] }
