package app.shiru

import android.app.Application
import app.shiru.data.httpClient
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import okio.Path.Companion.toOkioPath

class ShiruApp : Application(), SingletonImageLoader.Factory {
    /** One client for the API and the images: one pool of connections to the server */
    val http by lazy { httpClient() }

    /**
     * Thumbnails stay in memory while the app runs (going back to a list shows them at
     * once, without flicker) and on disk for a later start: the server's thumbnails never
     * change, so they're never fetched twice.
     */
    override fun newImageLoader(context: PlatformContext): ImageLoader = ImageLoader.Builder(context)
        .components { add(OkHttpNetworkFetcherFactory(callFactory = { http })) }
        .memoryCache { MemoryCache.Builder().maxSizePercent(context, 0.25).build() }
        .diskCache {
            DiskCache.Builder()
                .directory(cacheDir.resolve("images").toOkioPath())
                .maxSizeBytes(150L * 1024 * 1024)
                .build()
        }
        .crossfade(120)
        .build()
}
