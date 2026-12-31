package app.luna.player

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * What Luna was doing, for a report the listener may share. Used like Android's own log, which also gets every line.
 * Nobody waits for the disk: one thread writes, and when it can't keep up or the phone is full, lines are lost instead.
 *
 * Everything goes through [clean] first, and of an error only its kind and place are kept, because its message can quote
 * whatever was being read. That is a net, not a licence: never log a cookie, the account, a link, a search or a playlist's name.
 */
object Log {
    private val writer = ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, LinkedBlockingQueue(500), { Thread(it, "Luna log").apply { isDaemon = true } }, ThreadPoolExecutor.DiscardPolicy())
    private val songs = ConcurrentHashMap.newKeySet<String>()
    @Volatile private var file: LogFile? = null

    fun init(context: Context) {
        file = LogFile(context.filesDir)
        i("Luna", "Started. ${about(context)}")
    }

    fun d(tag: String, message: String, error: Throwable? = null) = add('D', tag, message, error, android.util.Log::d)
    fun i(tag: String, message: String, error: Throwable? = null) = add('I', tag, message, error, android.util.Log::i)
    fun w(tag: String, message: String, error: Throwable? = null) = add('W', tag, message, error, android.util.Log::w)
    fun e(tag: String, message: String, error: Throwable? = null) = add('E', tag, message, error, android.util.Log::e)

    private fun add(level: Char, tag: String, message: String, error: Throwable?, android: (String, String) -> Int): Int {
        val text = clean(message) + error?.let { "\n" + trace(it).trimEnd() }.orEmpty()
        val to = file
        if (to != null) {
            val at = LocalDateTime.now()
            writer.execute { to.add("${at.format(TIME)} $level $tag: ${marked(text)}") }
        }
        return android(tag, text)
    }

    /** Says that [id] is a song, so a report can swap it for a number. Anything that isn't shaped like an ID is left alone. */
    fun knowSong(id: String) { if (id.length == ID_LENGTH) songs += id }

    /** [text] with every known song written as `[song <id>]`, which tells an ID from a word of 11 letters, also after a restart. */
    fun marked(text: String): String {
        if (songs.isEmpty()) return text
        return buildString {
            var at = 0
            while (at < text.length) {
                val id = if (at + ID_LENGTH <= text.length) text.substring(at, at + ID_LENGTH) else null
                if (id != null && id in songs) {
                    append("[song ").append(id).append(']')
                    at += ID_LENGTH
                } else append(text[at++])
            }
        }
    }

    /** The newest lines, at most [length] letters. Waits only a moment for what is still being written, because Luna may be crashing. */
    fun last(length: Int): String {
        val from = file ?: return ""
        val task: Future<String> = writer.submit<String> { from.last(length) }
        return runCatching { task.get(300, TimeUnit.MILLISECONDS) }.getOrElse { runCatching { from.last(length) }.getOrDefault("") }
    }

    private const val ID_LENGTH = 11
    private val TIME = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss.SSS")
}

/** Two files of at most [size] bytes. When the first is full it takes the place of the second, which drops the oldest lines. */
internal class LogFile(folder: File, private val size: Long = 64 * 1024L) {
    private val now = File(folder, "log.txt")
    private val before = File(folder, "log.old.txt")

    fun add(line: String) {
        try {
            if (now.length() >= size && !now.renameTo(before)) now.delete()
            FileOutputStream(now, true).use { it.write("$line\n".toByteArray()) }
        } catch (_: IOException) {
            // The phone is full, and a log is not worth more than that.
        }
    }

    fun last(length: Int): String = cutStart(listOf(before, now).filter { it.isFile }.joinToString("") { it.readText() }, length)
}

/** The end of [text], from the start of a line, because half a song's ID would not be recognised. */
internal fun cutStart(text: String, length: Int) = if (text.length <= length) text else text.takeLast(length).substringAfter('\n', "")

/** The start of [text], up to the end of a line. */
internal fun cutEnd(text: String, length: Int) = if (text.length <= length) text else text.take(length).substringBeforeLast('\n', "")

/** One line without anything that could be private: links, sign-ins, addresses, and whatever is quoted. */
internal fun clean(message: String): String = hidden
    .fold(withoutLinks(message.take(1000)).replace('\n', ' ')) { text, (pattern, instead) -> text.replace(pattern, instead) }

private val hidden = listOf(
    Regex("""(JSON input:|\{\s*").*""") to "[data]",
    Regex("""(?i)\b(cookie|authorization)["']?\s*[:=].*""") to "[sign-in]",
    Regex("""(?i)[\w-]*(sid|sidcc|sidts|login_info|visitor_\w+|token|auth\w*)\s*=\s*[^\s;,)]+""") to "[sign-in]",
    Regex("""\S+@[\w-]+\.[\w.]+|(?<!\S)@[\w.-]+""") to "[account]",
    Regex("""\b(?:[\w-]+\.)+(?:com|be|net|org)\b(?:/[^\s"')]*)?""") to "[link]",
    Regex(""""[^"]*("|$)|(?<!\w)'[^']*'(?!\w)""") to "[quoted]",
)

/**
 * An error and what caused it, as kinds and places. For a crash [all] of the places and the messages that can only hold numbers and
 * names of code. Otherwise Luna's own few, which in a release have short made-up names, like those of its libraries.
 */
internal fun trace(error: Throwable, all: Boolean = false): String = generateSequence(error) { it.cause }.take(5).withIndex().joinToString("") { (index, it) ->
    val message = it.message?.takeIf { _ -> all && it.javaClass.name in PLAIN }?.let { text -> ": ${clean(text)}" }.orEmpty()
    val places = it.stackTrace.filter { place -> all || ELSEWHERE.none(place.className::startsWith) }.take(if (all) 30 else 8)
    (if (index > 0) "Caused by " else "") + it.javaClass.name + message + "\n" + places.joinToString("") { place -> "    at $place\n" }
}

private val PLAIN = listOf("NullPointerException", "ClassCastException", "ArithmeticException", "IndexOutOfBoundsException", "ArrayIndexOutOfBoundsException", "StringIndexOutOfBoundsException", "OutOfMemoryError")
    .map { "java.lang.$it" }
private val ELSEWHERE = listOf("android.", "androidx.", "java.", "javax.", "jdk.", "sun.", "kotlin.", "kotlinx.", "dalvik.", "libcore.", "com.", "io.", "okhttp3.", "okio.", "org.")
