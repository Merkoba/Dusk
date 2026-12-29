package app.dusk

import android.app.Application
import android.net.ConnectivityManager
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import java.io.File

class App : Application(), SingletonImageLoader.Factory {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val http by lazy { OkHttpClient() }
    val prefs by lazy { Store(File(filesDir, "prefs.json"), Prefs.serializer(), Prefs(), scope) }
    val library by lazy { Store(File(filesDir, "library.json"), Library.serializer(), Library(), scope) }
    val api by lazy { Api(http, File(cacheDir, "api"), File(filesDir, "kept")) }
    val feed by lazy { Feed(this) }

    /** Recently open threads, so going back to one is instant. */
    val open = android.util.LruCache<String, Conversation>(12)

    @get:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    val video by lazy {
        CacheDataSource.Factory()
            .setCache(SimpleCache(File(cacheDir, "video"), LeastRecentlyUsedCacheEvictor(300L shl 20), StandaloneDatabaseProvider(this)))
            .setUpstreamDataSourceFactory(OkHttpDataSource.Factory(http))
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    override fun onCreate() {
        super.onCreate()
        scope.launch(Dispatchers.IO) { api.trim(); video }
    }

    val metered get() = getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered

    override fun newImageLoader(context: PlatformContext) = ImageLoader.Builder(context)
        .components { add(OkHttpNetworkFetcherFactory(callFactory = { http })) }
        .diskCache { DiskCache.Builder().directory(File(cacheDir, "images")).maxSizeBytes(400L shl 20).build() }
        .crossfade(150)
        .build()
}
