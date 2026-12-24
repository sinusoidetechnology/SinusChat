package pl.sinusoide.sinuschat.util

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import com.bumptech.glide.Glide
import com.bumptech.glide.GlideBuilder
import com.bumptech.glide.Priority
import com.bumptech.glide.Registry
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.Options
import com.bumptech.glide.load.ResourceDecoder
import com.bumptech.glide.load.data.DataFetcher
import com.bumptech.glide.load.engine.Resource
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPool
import com.bumptech.glide.load.engine.cache.DiskCacheAdapter
import com.bumptech.glide.load.model.GlideUrl
import com.bumptech.glide.load.model.ModelLoader
import com.bumptech.glide.load.model.ModelLoaderFactory
import com.bumptech.glide.load.model.MultiModelLoaderFactory
import com.bumptech.glide.load.resource.bitmap.BitmapResource
import com.bumptech.glide.load.resource.bitmap.VideoDecoder
import com.bumptech.glide.request.target.Target
import com.bumptech.glide.signature.ObjectKey
import okhttp3.Call
import okhttp3.Request
import okhttp3.ResponseBody
import pl.sinusoide.sinuschat.network.ApiClient
import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlin.math.roundToInt

@Suppress("DEPRECATION")
class TorGlideModule : com.bumptech.glide.module.GlideModule {

    override fun applyOptions(context: Context, builder: GlideBuilder) {
        builder.setDiskCache(DiskCacheAdapter.Factory())
    }

    override fun registerComponents(context: Context, glide: Glide, registry: Registry) {
        registry.replace(GlideUrl::class.java, InputStream::class.java, Factory(context.applicationContext))
        registry.prepend(File::class.java, InputStream::class.java, Pictures { it })
        registry.prepend(Uri::class.java, InputStream::class.java, Pictures { MediaIo.localFile(it) })
        registry.prepend(File::class.java, SealedVideo::class.java, Videos { it })
        registry.prepend(Uri::class.java, SealedVideo::class.java, Videos { MediaIo.localFile(it) })
        registry.prepend(SealedVideo::class.java, Bitmap::class.java, Frames(glide.bitmapPool))
    }

    class SealedVideo(val file: File)

    private open class Sealed<M : Any, D : Any>(
        private val type: Class<D>, private val video: Boolean, private val file: (M) -> File?, private val open: (File) -> D
    ) : ModelLoaderFactory<M, D>, ModelLoader<M, D> {

        override fun build(multiFactory: MultiModelLoaderFactory): ModelLoader<M, D> = this
        override fun teardown() {}

        override fun handles(model: M): Boolean {
            val f = file(model) ?: return false
            return MediaManager.isVideo(f.name) == video && MediaIo.isSealed(f)
        }

        override fun buildLoadData(model: M, width: Int, height: Int, options: Options): ModelLoader.LoadData<D>? {
            val f = file(model) ?: return null
            return ModelLoader.LoadData(ObjectKey(f), object : DataFetcher<D> {
                private var data: D? = null
                override fun loadData(priority: Priority, callback: DataFetcher.DataCallback<in D>) {
                    try {
                        callback.onDataReady(open(f).also { data = it })
                    } catch (e: Exception) {
                        callback.onLoadFailed(e)
                    }
                }
                override fun cleanup() { try { (data as? InputStream)?.close() } catch (_: Exception) {} }
                override fun cancel() {}
                override fun getDataClass(): Class<D> = type
                override fun getDataSource(): DataSource = DataSource.LOCAL
            })
        }
    }

    private class Pictures<M : Any>(file: (M) -> File?) :
        Sealed<M, InputStream>(InputStream::class.java, false, file, { MediaIo.open(it) })

    private class Videos<M : Any>(file: (M) -> File?) :
        Sealed<M, SealedVideo>(SealedVideo::class.java, true, file, { SealedVideo(it) })

    private class Frames(private val pool: BitmapPool) : ResourceDecoder<SealedVideo, Bitmap> {

        override fun handles(source: SealedVideo, options: Options) = true

        override fun decode(source: SealedVideo, width: Int, height: Int, options: Options): Resource<Bitmap>? {
            val at = options.get(VideoDecoder.TARGET_FRAME) ?: VideoDecoder.DEFAULT_FRAME
            val how = options.get(VideoDecoder.FRAME_OPTION) ?: MediaMetadataRetriever.OPTION_CLOSEST_SYNC
            val reader = MediaMetadataRetriever()
            try {
                MediaIo.attach(reader, source.file)
                val frame = scaled(reader, at, how, width, height) ?: reader.getFrameAtTime(at, how)
                return BitmapResource.obtain(frame ?: throw IOException("Film bez obrazu"), pool)
            } catch (e: RuntimeException) {
                throw IOException(e)
            } finally {
                try { reader.release() } catch (_: Exception) {}
            }
        }

        private fun scaled(reader: MediaMetadataRetriever, at: Long, how: Int, width: Int, height: Int): Bitmap? {
            if (Build.VERSION.SDK_INT < 27 || width == Target.SIZE_ORIGINAL || height == Target.SIZE_ORIGINAL) return null
            return try {
                val number = { key: Int -> reader.extractMetadata(key)?.toIntOrNull() ?: 0 }
                var w = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                var h = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                if (number(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) % 180 != 0) w = h.also { h = w }
                val scale = maxOf(width.toFloat() / w, height.toFloat() / h)
                if (w <= 0 || h <= 0 || scale >= 1f) null
                else reader.getScaledFrameAtTime(at, how, (w * scale).roundToInt(), (h * scale).roundToInt())
            } catch (_: Exception) { null }
        }
    }

    private class Factory(private val ctx: Context) : ModelLoaderFactory<GlideUrl, InputStream> {
        override fun build(multiFactory: MultiModelLoaderFactory): ModelLoader<GlideUrl, InputStream> = Loader(ctx)
        override fun teardown() {}
    }

    private class Loader(private val ctx: Context) : ModelLoader<GlideUrl, InputStream> {
        override fun buildLoadData(model: GlideUrl, width: Int, height: Int, options: Options) =
            ModelLoader.LoadData(model, Fetcher(ctx, model))
        override fun handles(model: GlideUrl) = true
    }

    private class Fetcher(private val ctx: Context, private val url: GlideUrl) : DataFetcher<InputStream> {
        @Volatile private var call: Call? = null
        private var body: ResponseBody? = null

        override fun loadData(priority: Priority, callback: DataFetcher.DataCallback<in InputStream>) {
            val req = Request.Builder().url(url.toStringUrl())
                .apply { url.headers.forEach { (k, v) -> header(k, v) } }
                .build()
            val c = ApiClient.httpClient(ctx).newCall(req)
            call = c
            try {
                val resp = c.execute()
                val b = resp.body
                if (!resp.isSuccessful || b == null) {
                    resp.close()
                    callback.onLoadFailed(IOException("HTTP ${resp.code}"))
                    return
                }
                body = b
                callback.onDataReady(b.byteStream())
            } catch (e: Exception) {
                callback.onLoadFailed(e)
            }
        }

        override fun cleanup() { try { body?.close() } catch (_: Exception) {} }
        override fun cancel() { call?.cancel() }
        override fun getDataClass(): Class<InputStream> = InputStream::class.java
        override fun getDataSource(): DataSource = DataSource.REMOTE
    }
}
