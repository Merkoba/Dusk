package app.dusk

import kotlinx.serialization.Serializable

@Serializable data class BoardsPage(val boards: List<Board>)
@Serializable data class Board(val board: String, val title: String, val ws_board: Int = 0)
@Serializable data class CatalogPage(val threads: List<Post> = emptyList())
@Serializable data class ThreadPage(val posts: List<Post> = emptyList())

@Serializable
data class Post(
    val no: Long,
    val resto: Long = 0,
    val time: Long = 0,
    val name: String = "",
    val trip: String = "",
    val capcode: String = "",
    val sub: String = "",
    val com: String = "",
    val tim: Long = 0,
    val ext: String = "",
    val filename: String = "",
    val fsize: Long = 0,
    val w: Int = 0,
    val h: Int = 0,
    val tn_w: Int = 0,
    val tn_h: Int = 0,
    val filedeleted: Int = 0,
    val spoiler: Int = 0,
    val replies: Int = 0,
    val images: Int = 0,
    val last_modified: Long = 0,
    val sticky: Int = 0,
    val closed: Int = 0,
    val archived: Int = 0,
) {
    val hasMedia get() = tim != 0L && filedeleted == 0 && ext in MEDIA
}

val VIDEO = setOf(".webm", ".mp4")
val MEDIA = VIDEO + setOf(".jpg", ".jpeg", ".png", ".gif", ".webp")

/** One picture or video, with enough context to show, save, and find its thread again. */
@Serializable
data class Media(
    val board: String, val thread: Long, val post: Long, val title: String,
    val tim: Long, val ext: String, val filename: String,
    val size: Long, val w: Int, val h: Int, val caption: String, val spoiler: Boolean,
) {
    val url get() = "https://i.4cdn.org/$board/$tim$ext"
    val thumb get() = "https://i.4cdn.org/$board/${tim}s.jpg"
    val isVideo get() = ext in VIDEO
    val key get() = "$board/$tim"
}

fun Post.media(board: String, thread: Long, title: String) = if (!hasMedia) null else Media(
    board, thread, no, title, tim, ext, Comment.plain(filename), fsize, w, h,
    Comment.plain(com).replace(Regex("(?m)^>>\\d+ *\\n?"), "").replace(Regex("\\n{2,}"), "\n").trim(), spoiler == 1,
)

fun Post.headline(): String = Comment.plain(sub).ifBlank {
    Comment.plain(com).lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() && !it.startsWith(">>") }?.take(120)
        ?: Comment.plain(filename).ifBlank { "Thread $no" }
}

fun fileSize(b: Long) = when {
    b >= 1 shl 20 -> "%.1f MB".format(b / 1048576.0)
    else -> "${(b / 1024).coerceAtLeast(1)} KB"
}

fun ago(sec: Long, now: Long = System.currentTimeMillis() / 1000): String {
    val d = (now - sec).coerceAtLeast(0)

    return when {
        d < 60 -> "now"
        d < 3600 -> "${d / 60}m"
        d < 86400 -> "${d / 3600}h"
        else -> "${d / 86400}d"
    }
}
