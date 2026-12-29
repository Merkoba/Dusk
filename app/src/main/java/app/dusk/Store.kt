package app.dusk

import android.util.AtomicFile
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; coerceInputValues = true }
enum class Sort(val label: String) { HOT("Hot"), NEW("New"), ACTIVE("Active"), MEDIA("Most media") }

@Serializable
data class Prefs(
    val boards: List<String> = emptyList(),
    val adult: Boolean = false,
    val sort: Sort = Sort.HOT,
    val wall: Boolean = false,
    val black: Boolean = false,
    val textScale: Float = 1f,
    val columns: Int = 3,
    val slideSeconds: Int = 5,
    val muted: Boolean = true,
    val wifiOnlyFull: Boolean = true,
    val blurThumbs: Boolean = false,
    val folder: String? = null,
    val folderName: String? = null,
    val perBoard: Boolean = true,
    val perThread: Boolean = false,
    val originalNames: Boolean = true,
    val mutedWords: List<String> = emptyList(),
)

@Serializable
data class Visit(
    val board: String, val no: Long, val title: String, val thumb: String? = null,
    val lastRead: Long = 0, val at: Long = 0, val position: Long = 0,
    val replies: Int = 0, val latest: Int = 0, val gone: Boolean = false,
) {
    val key get() = "$board/$no"
    val unread get() = (latest - replies).coerceAtLeast(0)
}

@Serializable
data class Library(
    val history: List<Visit> = emptyList(),
    val saved: List<String> = emptyList(),
    val hidden: List<String> = emptyList(),
    val downloaded: List<String> = emptyList(),
    val savedVisits: List<Visit> = emptyList(),
) {
    fun visit(key: String) = savedVisits.firstOrNull { it.key == key } ?: history.firstOrNull { it.key == key }

    fun put(v: Visit, toTop: Boolean = true): Library {
        val rest = history.filter { it.key != v.key }

        return copy(
            history = if (toTop) (listOf(v) + rest).take(300) else history.map { if (it.key == v.key) v else it },
            savedVisits = savedVisits.map { if (it.key == v.key) v else it },
        )
    }

    fun toggleSaved(v: Visit) = if (v.key in saved)
        copy(saved = saved - v.key, savedVisits = savedVisits.filter { it.key != v.key })
    else copy(saved = listOf(v.key) + saved, savedVisits = listOf(v) + savedVisits)
}

/** A value kept in memory and written to disk in the background, newest state wins. */
class Store<T>(file: File, private val serializer: KSerializer<T>, default: T, scope: CoroutineScope) {
    private val atomic = AtomicFile(file)

    private val state = MutableStateFlow(
        runCatching { json.decodeFromString(serializer, atomic.readFully().decodeToString()) }.getOrDefault(default)
    )

    private val dirty = Channel<Unit>(Channel.CONFLATED)
    val flow = state.asStateFlow()
    val value get() = state.value

    init {
        scope.launch(Dispatchers.IO) {
            for (x in dirty) {
                val out = runCatching { atomic.startWrite() }.getOrNull() ?: continue

                try {
                    out.write(json.encodeToString(serializer, state.value).encodeToByteArray())
                    atomic.finishWrite(out)
                } catch (e: Exception) { atomic.failWrite(out) }

                delay(300)
            }
        }
    }

    fun update(f: (T) -> T) { state.update(f); dirty.trySend(Unit) }
}
