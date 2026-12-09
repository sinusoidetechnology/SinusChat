package pl.sinusoide.sinuschat.util

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

object DeliveryTrace {

    private const val PREFS = "delivery_trace"
    private const val KEY = "t"
    private const val MAX = 400
    private const val RETAIN_MS = 2 * 24 * 3600_000L
    private const val SAVE_DELAY_MS = 500L

    private val lock = Any()
    private var items: ArrayDeque<String>? = null
    private var saveScheduled = false
    private val saver = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "delivery-trace").apply { isDaemon = true }
    }

    fun id(raw: String?): String = raw.orEmpty().removePrefix("s_").take(6).ifEmpty { "-" }

    fun time(ms: Long): String =
        if (ms <= 0L) "-" else SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(Date(ms))

    fun add(context: Context, line: String) {
        val app = context.applicationContext
        synchronized(lock) {
            val list = load(app)
            list.addLast("${System.currentTimeMillis()}|${line.replace('\n', ' ').take(160)}")
            while (list.size > MAX) list.removeFirst()
            if (saveScheduled) return
            saveScheduled = true
        }
        try {
            saver.schedule({ save(app) }, SAVE_DELAY_MS, TimeUnit.MILLISECONDS)
        } catch (_: Exception) {
            synchronized(lock) { saveScheduled = false }
        }
    }

    private fun load(app: Context): ArrayDeque<String> {
        items?.let { return it }
        val raw = try {
            app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
        } catch (_: Exception) { null }
        val list = ArrayDeque<String>()
        raw?.split('\n')?.filter { it.isNotEmpty() }?.let { list.addAll(it.takeLast(MAX)) }
        items = list
        return list
    }

    private fun save(app: Context) {
        val now = System.currentTimeMillis()
        val text = synchronized(lock) {
            saveScheduled = false
            val list = load(app)
            while (list.isNotEmpty() && now - stamp(list.first()) > RETAIN_MS) list.removeFirst()
            list.joinToString("\n")
        }
        try {
            app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, text).commit()
        } catch (_: Exception) {}
    }

    private fun stamp(entry: String): Long = entry.substringBefore('|').toLongOrNull() ?: 0L

    fun last(context: Context, prefix: String): Long {
        val list = synchronized(lock) { ArrayList(load(context.applicationContext)) }
        for (i in list.indices.reversed()) {
            if (list[i].substringAfter('|').startsWith(prefix)) return stamp(list[i])
        }
        return 0L
    }

    fun report(context: Context, maxChars: Int): String {
        val now = System.currentTimeMillis()
        val list = synchronized(lock) { ArrayList(load(context.applicationContext)) }
        val fmt = SimpleDateFormat("dd.MM HH:mm:ss", Locale.ROOT)
        val lines = ArrayList<String>()
        var size = 0
        for (i in list.indices.reversed()) {
            val at = stamp(list[i])
            if (now - at > RETAIN_MS) break
            val line = "${fmt.format(Date(at))} ${list[i].substringAfter('|')}"
            if (size + line.length + 1 > maxChars) break
            size += line.length + 1
            lines += line
        }
        return lines.asReversed().joinToString("\n")
    }
}
