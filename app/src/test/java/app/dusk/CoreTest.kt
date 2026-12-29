package app.dusk

import org.junit.Assert.*
import org.junit.Test

class CoreTest {
    @Test fun parsesMarkup() {
        val s = Comment.parse("""<a href="#p12" class="quotelink">&gt;&gt;12</a><br><span class="quote">&gt;be &amp; me</span><br><s>secret</s> see https://exa<wbr>mple.com/a?b=1. <a href="/g/thread/5#p7" class="quotelink">&gt;&gt;7</a>""")
        assertEquals(listOf(Kind.QUOTE, Kind.TEXT, Kind.GREEN, Kind.TEXT, Kind.SPOILER, Kind.TEXT, Kind.LINK, Kind.TEXT, Kind.CROSS), s.map { it.kind })
        assertEquals("12", s[0].target); assertEquals(">be & me", s[2].text)
        assertEquals("https://example.com/a?b=1", s[6].target); assertEquals("g/5/7", s[8].target)
    }

    @Test fun linksBareAddresses() {
        fun links(s: String) = Comment.parse(s).filter { it.kind == Kind.LINK }.map { it.target }
        assertEquals(listOf("https://www.a.com/b", "https://c.io/d"), links("see www.a.com/b, or c.io/d."))
        assertEquals(emptyList<String>(), links("me@x.com/ and file.txt and/or 3.5/4"))
    }

    @Test fun survivesBrokenMarkup() { assertEquals("a<b", Comment.plain("a<b")); assertEquals("x", Comment.plain("<b><i>x</b></s>")); assertEquals("&#99999999;", Comment.unescape("&#99999999;")) }
    private fun q(n: Int) = """<a href="#p$n" class="quotelink">&gt;&gt;$n</a><br>"""

    @Test fun linksConversation() {
        val c = converse("g", listOf(Post(1, com = "hello"), Post(2, com = q(1) + "one"), Post(3, com = q(1) + "two " + q(2)), Post(4, com = "spam")), listOf("SPAM"))
        assertEquals(3, c.replies.size)
        assertEquals(listOf(2L, 3L), c.byNo[1]!!.answeredBy)
        assertEquals(listOf(1L), c.byNo[3]!!.answers)
        assertEquals("one", c.byNo[2]!!.body.joinToString("") { it.text })
    }

    @Test fun hotFeedMixesBoards() {
        fun t(b: String, no: Long, r: Int) = Topic(b, Post(no, com = "t$no", time = 0, replies = r))
        val all = mapOf("big" to (1L..9).map { t("big", it, 100 + it.toInt()) }, "small" to listOf(t("small", 20, 1), t("small", 21, 1), t("small", 22, 30)))
        assertEquals("small/22", arrange(all, listOf("big", "small"), null, "", Sort.HOT, emptyList(), emptySet(), 3600).first().key)
        assertEquals(1, arrange(all, listOf("big", "small"), "small", "t20", Sort.NEW, emptyList(), emptySet(), 3600).size)
    }

    @Test fun hidingKeepsTheOrder() {
        val all = mapOf("g" to (1L..40).map { Topic("g", Post(it, com = "t$it", time = it * 500, replies = (it * 37 % 90).toInt())) })
        fun keys(hidden: Set<String>) = arrange(all, listOf("g"), null, "", Sort.HOT, emptyList(), hidden, 30_000).map { it.key }
        assertEquals(keys(emptySet()) - "g/7", keys(setOf("g/7")))
    }

    @Test fun boardLinksAndDuplicates() {
        assertEquals("https://boards.4chan.org/s/", Comment.parse("""<a href="//boards.4chan.org/s/" class="quotelink">&gt;&gt;&gt;/s/</a>""")[0].target)
        assertEquals("https://boards.4chan.org/x/catalog", Comment.parse("""<a href="/x/catalog">c</a>""")[0].target)
        assertEquals(2, converse("x", listOf(Post(1), Post(2), Post(2))).replies.size)
    }

    @Test fun apiSurvivesGarbage() = kotlinx.coroutines.runBlocking {
        val dir = java.nio.file.Files.createTempDirectory("dusk").toFile()
        var body = "<html>Please log in</html>"

        val http = okhttp3.OkHttpClient.Builder().addInterceptor { c ->
            okhttp3.Response.Builder().request(c.request()).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
                .body(okhttp3.ResponseBody.create(null, body)).build()
        }.build()

        val api = Api(http, java.io.File(dir, "a"), java.io.File(dir, "b"))
        try { api.thread("x", 1); fail() } catch (e: java.io.IOException) { }
        java.io.File(dir, "a/x_thread_1.json").writeText("""{"posts":[{"no":1""")
        body = """{"posts":[{"no":1,"com":"hi"}]}"""
        val r = api.thread("x", 1)
        assertEquals("hi", r.data[0].com); assertFalse(r.offline)
    }

    @Test fun safeFileNames() {
        val m = Media("wg", 9, 1, "a/b: c?", 5, ".jpg", "../..\\evil:name", 1, 1, 1, "", false)
        assertEquals("evil name.jpg", Downloads.fileName(m, Prefs()))
        assertEquals(listOf("wg", "9 a b c"), Downloads.path(m, Prefs(perThread = true)))
        assertEquals("5.jpg", Downloads.fileName(m, Prefs(originalNames = false)))
    }

    @Test fun libraryCountsUnread() {
        val v = Visit("g", 1, "t", replies = 5, latest = 8)
        val l = Library().put(v).toggleSaved(v)
        assertEquals(3, l.visit("g/1")!!.unread); assertTrue(l.toggleSaved(v).saved.isEmpty())
    }

    /** Every real thread and catalog given on the command line must parse without surprises. */
    @Test fun realData() {
        val dir = java.io.File(System.getenv("DUSK_DATA") ?: return)

        dir.listFiles()!!.filter { it.name.startsWith("t") && it.extension == "json" }.forEach {
            val c = converse("g", json.decodeFromString<ThreadPage>(it.readText()).posts)
            assertTrue(c.media.isNotEmpty()); assertTrue(c.best.isNotEmpty())
            assertFalse(c.replies.any { r -> r.body.any { s -> s.text.contains("</") || s.text.contains("&gt;") } })
        }

        val t0 = System.nanoTime()

        json.decodeFromString<List<CatalogPage>>(java.io.File(dir, "c.json").readText()).flatMap { it.threads }.map { Topic("g", it) }.also { assertTrue(it.size > 50) }
            .let { arrange(mapOf("g" to it), listOf("g"), null, "", Sort.HOT, listOf("zz"), emptySet()) }

        val ms = (System.nanoTime() - t0) / 1_000_000
        println("catalog to feed: $ms ms"); assertTrue("feed took $ms ms", ms < 1000)
    }
}
