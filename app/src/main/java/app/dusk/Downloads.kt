package app.dusk

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.MediaStore
import androidx.work.*
import coil3.SingletonImageLoader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit

data class Progress(val total: Int = 0, val done: Int = 0, val failed: Int = 0, val waiting: Boolean = false, val error: String? = null) {
    val active get() = done + failed < total
}

object Downloads {
    private const val TAG = "media"

    /** Android 8 and 9 have no shared Downloads folder without a broad permission, so a folder must be picked. */
    fun needsFolder(p: Prefs) = p.folder == null && Build.VERSION.SDK_INT < 29

    /** Queues everything not saved yet and returns how many were queued. */
    fun enqueue(app: App, items: List<Media>, again: Boolean = false): Int {
        val have = app.library.value.downloaded.toHashSet()
        val todo = items.distinctBy { it.key }.filter { again || it.key !in have }
        val wm = WorkManager.getInstance(app)

        for (m in todo) wm.enqueueUniqueWork(
            "dl:${m.key}", ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<DownloadWorker>()
                .setInputData(workDataOf("m" to json.encodeToString(Media.serializer(), m.copy(caption = ""))))
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
                .addTag(TAG).build()
        )

        return todo.size
    }

    fun progress(ctx: Context): Flow<Progress> = WorkManager.getInstance(ctx).getWorkInfosByTagFlow(TAG).map { l ->
        Progress(
            l.size, l.count { it.state == WorkInfo.State.SUCCEEDED },
            l.count { it.state == WorkInfo.State.FAILED || it.state == WorkInfo.State.CANCELLED },
            l.none { it.state == WorkInfo.State.RUNNING },
            l.firstNotNullOfOrNull { it.outputData.getString("error") },
        )
    }

    fun clearFinished(ctx: Context) { WorkManager.getInstance(ctx).pruneWork() }
    fun cancel(ctx: Context) { WorkManager.getInstance(ctx).cancelAllWorkByTag(TAG) }
    fun clean(s: String) = s.replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), " ").replace(Regex("\\s+"), " ").trim(' ', '.')

    fun path(m: Media, p: Prefs) = buildList {
        if (p.perBoard) add(m.board)
        if (p.perThread) add(clean("${m.thread} ${m.title}").take(60).trim(' ', '.'))
    }

    fun fileName(m: Media, p: Prefs) =
        (if (p.originalNames) clean(m.filename).take(100).ifEmpty { "${m.tim}" } else "${m.tim}") + m.ext

    fun mime(ext: String) = when (ext) {
        ".webm" -> "video/webm"; ".mp4" -> "video/mp4"; ".png" -> "image/png"
        ".gif" -> "image/gif"; ".webp" -> "image/webp"; else -> "image/jpeg"
    }
}

class DownloadWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    companion object {
        private val slots = Semaphore(3)
        private val folders = Mutex()
    }

    override suspend fun doWork(): Result = slots.withPermit {
        withContext(Dispatchers.IO) {
            val app = applicationContext as App
            val m = json.decodeFromString(Media.serializer(), inputData.getString("m")!!)
            val prefs = app.prefs.value

            try {
                val target = try { create(m, prefs) } catch (e: CancellationException) { throw e } catch (e: Exception) {
                    return@withContext fail("Can't write to the download folder. Pick it again in Settings.")
                }

                try {
                    open(app, m) { input ->
                        (applicationContext.contentResolver.openOutputStream(target, "w") ?: throw IOException("No output"))
                            .use { input.copyTo(it, 1 shl 16) }
                    }

                    if (prefs.folder == null && Build.VERSION.SDK_INT >= 29) applicationContext.contentResolver.update(
                        target, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                } catch (e: Throwable) {
                    runCatching { // never leave half a file behind
                        if (prefs.folder != null) DocumentsContract.deleteDocument(applicationContext.contentResolver, target)
                        else applicationContext.contentResolver.delete(target, null, null)
                    }

                    throw e
                }

                app.library.update { it.copy(downloaded = (listOf(m.key) + (it.downloaded - m.key)).take(5000)) }
                Result.success()
            } catch (e: GoneException) {
                fail("The file was removed from the site.")
            } catch (e: IOException) {
                if (runAttemptCount < 8) Result.retry() else fail(e.message ?: "Network problem")
            }
        }
    }

    private fun fail(why: String) = Result.failure(workDataOf("error" to why))

    /** Uses the copy already viewed when there is one, otherwise the network. */
    private fun open(app: App, m: Media, sink: (InputStream) -> Unit) {
        if (!m.isVideo) SingletonImageLoader.get(app).diskCache?.openSnapshot(m.url)?.use { s ->
            val f = s.data.toFile()
            if (f.length() == m.size) return f.inputStream().use(sink)
        }

        app.http.newCall(Request.Builder().url(m.url).build()).execute().use { r ->
            if (r.code == 404) throw GoneException()
            if (!r.isSuccessful) throw IOException("Server answered ${r.code}")
            r.body!!.byteStream().use(sink)
        }
    }

    /** Android gives up numbering after 32 files called "image.jpg", so fall back to a name that is always unique. */
    private suspend fun create(m: Media, p: Prefs): Uri = try { create(m, p, Downloads.fileName(m, p)) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { create(m, p, "${m.tim}${m.ext}") }

    private suspend fun create(m: Media, p: Prefs, name: String): Uri {
        val cr = applicationContext.contentResolver
        val path = Downloads.path(m, p)

        if (p.folder == null) {
            check(Build.VERSION.SDK_INT >= 29)

            return cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, Downloads.mime(m.ext))
                put(MediaStore.MediaColumns.RELATIVE_PATH, (listOf(Environment.DIRECTORY_DOWNLOADS, "Dusk") + path).joinToString("/"))
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            })!!
        }

        val tree = Uri.parse(p.folder)

        // One at a time, or parallel downloads would each create their own copy of a new folder.
        val dir = folders.withLock {
            path.fold(DocumentsContract.getTreeDocumentId(tree)) { parent, child ->
                find(tree, parent, child) ?: DocumentsContract.getDocumentId(DocumentsContract.createDocument(
                    cr, DocumentsContract.buildDocumentUriUsingTree(tree, parent), Document.MIME_TYPE_DIR, child)!!)
            }
        }

        return DocumentsContract.createDocument(cr, DocumentsContract.buildDocumentUriUsingTree(tree, dir), Downloads.mime(m.ext), name)!!
    }

    private fun find(tree: Uri, parent: String, name: String): String? = applicationContext.contentResolver.query(
        DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent),
        arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE), null, null, null,
    )?.use { c ->
        while (c.moveToNext()) if (c.getString(1) == name && c.getString(2) == Document.MIME_TYPE_DIR) return c.getString(0)
        null
    }
}
