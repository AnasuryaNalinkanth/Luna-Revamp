package app.luna.player

import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

/** Keeps the last crash on the phone, for the listener to share if they want to. shortcut: freezes and crashes in native code aren't caught. */
object Crashes {
    private fun file(context: Context) = File(context.filesDir, "crash.txt")

    fun watch(context: Context) {
        val android = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            // Whatever happens here, Android still has to close Luna the usual way.
            runCatching { note(context, "On ${thread.name}\n${Log.getStackTraceString(error).ifEmpty { error.stackTraceToString() }}") }
            android?.uncaughtException(thread, error)
        }
    }

    fun note(context: Context, what: String) = file(context).writeText(
        "Luna ${Updates.version(context)}, Android ${Build.VERSION.RELEASE}, ${Build.MANUFACTURER} ${Build.MODEL}\n" +
            "${LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS)}\n\n${withoutLinks(what).take(MOST)}",
    )

    fun last(context: Context): String? = file(context).takeIf { it.isFile }?.readText()

    fun forget(context: Context) { file(context).delete() }

    private const val MOST = 30_000 // more can be too much to share
}

/** A song's link is signed for this phone's connection, so it doesn't belong in a report. */
internal fun withoutLinks(text: String) = text.replace(Regex("""https?://[^\s"')]+"""), "[link]")
