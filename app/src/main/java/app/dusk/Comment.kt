package app.dusk

enum class Kind { TEXT, GREEN, BOLD, SPOILER, CODE, DEAD, LINK, QUOTE, CROSS }

/** [target] is a URL for LINK, or "board/thread/post" (post only for QUOTE). */
data class Seg(val text: String, val kind: Kind, val target: String = "")

/** Turns the site's small HTML dialect into flat styled segments. */
object Comment {
    private val url = Regex("""(?:https?://|\bwww\.|(?<![\w@./-])(?:[a-zA-Z0-9-]+\.)+(?:com|org|net|io|gg|tv|me|co|edu|gov|app|dev|be|cc|to)/)[^\s<>"]*[^\s<>".,;:!?)\]']""")
    private val attr = Regex("""([\w-]+)\s*=\s*"([^"]*)"""")
    private val cross = Regex("""/(\w+)/thread/(\d+)(?:[^#]*#p(\d+))?""")

    fun parse(html: String, links: Boolean = true): List<Seg> {
        val out = ArrayList<Seg>()
        val stack = ArrayList<Triple<String, Kind, String>>()
        val text = StringBuilder()

        fun flush() {
            if (text.isEmpty()) return
            val top = stack.lastOrNull { it.second != Kind.TEXT }
            val kind = top?.second ?: Kind.TEXT
            val s = text.toString(); text.clear()

            if (links && '.' in s && (kind == Kind.TEXT || kind == Kind.GREEN)) {
                var last = 0

                for (m in url.findAll(s)) {
                    if (m.range.first > last) out += Seg(s.substring(last, m.range.first), kind)
                    out += Seg(m.value, Kind.LINK, if (m.value.startsWith("http")) m.value else "https://${m.value}")
                    last = m.range.last + 1
                }

                if (last < s.length) out += Seg(s.substring(last), kind)
            } else out += Seg(s, kind, top?.third.orEmpty())
        }

        var i = 0

        while (i < html.length) {
            val c = html[i]

            if (c == '<') {
                val end = html.indexOf('>', i)
                if (end < 0) { text.append(unescape(html.substring(i))); break }
                val raw = html.substring(i + 1, end)
                i = end + 1
                val name = raw.trimStart('/').takeWhile { it.isLetterOrDigit() }.lowercase()

                when {
                    name == "br" -> text.append('\n')
                    name == "wbr" -> Unit
                    raw.startsWith("/") -> {
                        flush()
                        val at = stack.indexOfLast { it.first == name }
                        if (at >= 0) while (stack.size > at) stack.removeAt(stack.size - 1)
                    }
                    else -> {
                        flush()
                        val a = attr.findAll(raw).associate { it.groupValues[1].lowercase() to unescape(it.groupValues[2]) }
                        val cls = a["class"].orEmpty()
                        val href = a["href"].orEmpty()

                        val (kind, target) = when {
                            name == "a" && href.startsWith("#p") -> Kind.QUOTE to href.drop(2)
                            name == "a" && cross.containsMatchIn(href) -> cross.find(href)!!.groupValues
                                .let { Kind.CROSS to "${it[1]}/${it[2]}/${it[3].ifEmpty { it[2] }}" }
                            name == "a" -> Kind.LINK to (when { href.startsWith("//") -> "https:$href"; href.startsWith("/") -> "https://boards.4chan.org$href"; else -> href })
                            name == "s" -> Kind.SPOILER to ""
                            name == "pre" -> Kind.CODE to ""
                            name == "b" || name == "strong" -> Kind.BOLD to ""
                            "deadlink" in cls -> Kind.DEAD to ""
                            "quote" in cls -> Kind.GREEN to ""
                            else -> Kind.TEXT to ""
                        }

                        stack += Triple(name, kind, target)
                    }
                }
            } else {
                val end = html.indexOf('<', i).let { if (it < 0) html.length else it }
                text.append(unescape(html.substring(i, end)))
                i = end
            }
        }

        flush()
        return out
    }

    fun plain(html: String): String =
        if ('<' !in html && '&' !in html) html else parse(html, links = false).joinToString("") { it.text }

    private val entity = Regex("&(#x?[0-9a-fA-F]+|[a-z]+);")
    private val named = mapOf("amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ")

    fun unescape(s: String): String = if ('&' !in s) s else entity.replace(s) { m ->
        val e = m.groupValues[1]

        val code = when {
            e.startsWith("#x") -> e.drop(2).toIntOrNull(16)
            e.startsWith("#") -> e.drop(1).toIntOrNull()
            else -> return@replace named[e] ?: m.value
        }

        if (code != null && Character.isValidCodePoint(code)) String(Character.toChars(code)) else m.value
    }
}

/** A post prepared for reading: who it answers, who answered it, and its body without the leading quote links. */
data class Reply(
    val post: Post, val index: Int, val body: List<Seg>, val answers: List<Long>,
    val answeredBy: List<Long>, val preview: String, val media: Media?,
) { val no get() = post.no }

class Conversation(val board: String, val no: Long, val title: String, val replies: List<Reply>) {
    val byNo = replies.associateBy { it.no }
    val media = replies.mapNotNull { it.media }.distinctBy { it.key }

    /** Posts that got people talking, most answered first. */
    val best = replies.drop(1).filter { it.answeredBy.size >= 2 }.sortedByDescending { it.answeredBy.size }
}

fun converse(board: String, all: List<Post>, muted: List<String> = emptyList()): Conversation {
    val posts = all.distinctBy { it.no }
    val op = posts.first()
    val title = op.headline()
    val shown = posts.filterIndexed { i, p -> i == 0 || !p.matches(muted) }
    val known = shown.mapTo(HashSet()) { it.no }
    val parsed = shown.map { Comment.parse(it.com) }
    val back = HashMap<Long, MutableList<Long>>()

    val quotes = parsed.mapIndexed { i, segs ->
        segs.filter { it.kind == Kind.QUOTE }.mapNotNull { it.target.toLongOrNull() }.filter { it in known }.distinct()
            .onEach { q -> if (q != shown[i].no) back.getOrPut(q) { ArrayList() } += shown[i].no }
    }

    return Conversation(board, op.no, title, shown.mapIndexed { i, p ->
        // Leading quote links become context cards above the text, so drop them from the body.
        var start = 0
        val lead = ArrayList<Long>()
        val segs = parsed[i]

        while (start < segs.size) {
            val s = segs[start]
            val q = s.target.toLongOrNull()

            if (s.kind == Kind.QUOTE && q in known) lead += q!!
            else if (!(s.kind == Kind.TEXT && s.text.isBlank())) break

            start++
        }

        val body = segs.drop(start).toMutableList()
        body.firstOrNull()?.let { if (it.kind == Kind.TEXT) body[0] = it.copy(text = it.text.trimStart()) }

        val preview = body.joinToString("") { it.text }.replace('\n', ' ').trim().take(140)
            .ifEmpty { if (p.hasMedia) (if (p.ext in VIDEO) "Video" else "Picture") else "" }

        Reply(p, i, body, lead.distinct(), back[p.no].orEmpty(), preview, p.media(board, op.no, title))
    })
}

fun Post.matches(words: List<String>): Boolean {
    if (words.isEmpty()) return false
    val text = Comment.plain(sub) + "\n" + Comment.plain(com)
    return words.any { it.isNotBlank() && text.contains(it, ignoreCase = true) }
}
