package app.dusk

import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** [gone]: the thread was deleted and this is our copy. [offline]: could not refresh, showing our copy. */
data class Fetched<T>(val data: T, val gone: Boolean = false, val offline: Boolean = false)

class GoneException : IOException("This thread is gone")

/**
 * Read-only API client. Follows the published rules: at most one request per second,
 * If-Modified-Since on repeats, and no thread or catalog refresh within 10 seconds.
 */
class Api(private val http: OkHttpClient, private val cache: File, private val kept: File) {
    private val gate = Mutex()
    private val urgent = AtomicInteger()
    private var last = 0L
    private val checked = ConcurrentHashMap<String, Long>()
    private val gone = ConcurrentHashMap.newKeySet<String>()
    init { cache.mkdirs(); kept.mkdirs() }
    suspend fun boards() = get("boards.json", 86_400_000, true) { json.decodeFromString<BoardsPage>(it).boards }

    suspend fun catalog(board: String, background: Boolean = false) = get("$board/catalog.json", 10_000, !background) {
        json.decodeFromString<List<CatalogPage>>(it).flatMap { p -> p.threads }.distinctBy { p -> p.no }
    }

    suspend fun thread(board: String, no: Long, background: Boolean = false) =
        get("$board/thread/$no.json", 10_000, !background) {
            json.decodeFromString<ThreadPage>(it).posts.also { p -> if (p.isEmpty()) throw IOException("Empty thread") }
        }

    /** Whatever is on disk right now, without touching the network. */
    suspend fun cachedCatalog(board: String): List<Post>? = withContext(Dispatchers.IO) {
        runCatching { json.decodeFromString<List<CatalogPage>>(file("$board/catalog.json").readText()).flatMap { it.threads }.distinctBy { it.no } }.getOrNull()
    }

    suspend fun cachedThread(board: String, no: Long): List<Post>? = withContext(Dispatchers.IO) {
        runCatching { json.decodeFromString<ThreadPage>(readable("$board/thread/$no.json")!!.readText()).posts }
            .getOrNull()?.takeIf { it.isNotEmpty() }
    }

    /** Copies a thread out of the disposable cache so it stays readable after it is deleted online. */
    suspend fun keep(board: String, no: Long, on: Boolean) = withContext(Dispatchers.IO) {
        val path = "$board/thread/$no.json"
        val dst = File(kept, name(path))
        runCatching { if (on) file(path).takeIf { it.exists() }?.copyTo(dst, true) else dst.delete() }
        Unit
    }

    fun trim() {
        val old = System.currentTimeMillis() - 45 * 86_400_000L
        cache.listFiles()?.forEach { if (it.name != "boards.json" && it.lastModified() < old) it.delete() }
    }

    private fun name(path: String) = path.replace('/', '_')
    private fun file(path: String) = File(cache, name(path))
    private fun readable(path: String) = listOf(file(path), File(kept, name(path))).firstOrNull { it.exists() }
    private class Copy<T>(val data: T, val modified: Long)

    private suspend fun <T> get(path: String, minAge: Long, isUrgent: Boolean, decode: (String) -> T): Fetched<T> =
        withContext(Dispatchers.IO) {
            // Login pages and half-written files are not JSON; treat them like any other failed load.
            fun parse(text: String): T = try { decode(text) } catch (e: IllegalArgumentException) { throw IOException("The site sent something unexpected", e) }

            val local = readable(path)?.let { f ->
                try { Copy(parse(f.readText()), f.lastModified()) } catch (e: IOException) { f.delete(); null }
            }

            val isGone = path in gone
            val fresh = isGone || System.currentTimeMillis() - (checked[path] ?: 0) < minAge
            if (fresh && local != null) return@withContext Fetched(local.data, gone = isGone)
            if (isUrgent) urgent.incrementAndGet()
            var counted = isUrgent

            try {
                // Background board loading steps aside whenever the reader is waiting for something.
                while (!isUrgent && urgent.get() > 0) delay(50)

                gate.withLock {
                    delay((last + 1000 - System.currentTimeMillis()).coerceIn(0, 1000))
                    last = System.currentTimeMillis()
                }

                if (counted) { urgent.decrementAndGet(); counted = false }
                val req = Request.Builder().url("https://a.4cdn.org/$path")
                if (local != null) req.header("If-Modified-Since", httpDate(local.modified))

                http.newCall(req.build()).execute().use { r ->
                    when {
                        r.code == 304 && local != null -> {
                            checked[path] = System.currentTimeMillis()
                            Fetched(local.data)
                        }
                        r.code == 404 -> {
                            gone += path
                            if (local == null) throw GoneException()
                            Fetched(local.data, gone = true)
                        }
                        !r.isSuccessful -> throw IOException("Server answered ${r.code}")
                        else -> {
                            val body = r.body!!.string()
                            val data = parse(body)
                            val f = file(path)
                            val tmp = File(cache, "${f.name}.${System.nanoTime()}.tmp")
                            tmp.writeText(body)
                            r.headers.getDate("Last-Modified")?.let { tmp.setLastModified(it.time) }
                            tmp.renameTo(f)
                            File(kept, name(path)).let { k -> if (k.exists()) f.copyTo(k, true) }
                            checked[path] = System.currentTimeMillis()
                            Fetched(data)
                        }
                    }
                }
            } catch (e: IOException) {
                if (e is GoneException || local == null) throw e
                Fetched(local.data, offline = true)
            } finally {
                if (counted) urgent.decrementAndGet()
            }
        }

    private fun httpDate(ms: Long) = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US)
        .apply { timeZone = TimeZone.getTimeZone("GMT") }.format(Date(ms))
}
