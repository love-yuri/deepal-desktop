package dev.deepal.desktop.media

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.media.MediaMetadata
import android.media.Rating
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import dev.deepal.desktop.MediaNotificationService
import dev.deepal.desktop.Native
import dev.deepal.desktop.core.Channel
import dev.deepal.desktop.core.MediaKey
import dev.deepal.desktop.core.Task
import dev.deepal.desktop.core.Worker
import dev.deepal.desktop.core.Workers
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

private const val TAG = "MediaService"
private const val kResyncMs = 30_000L // 播放期间按此间隔重新同步一次进度
private const val kRetryMs = 5_000L // 尚未获得通知使用权时按此间隔重试
private const val kAfterCommandMs = 250L // 发出控制命令后多久补读一次
private const val kEstimateLimitMs = 6 * 60 * 60 * 1000L
private const val kArtEdge = 512
private const val kArtLimit = 300 * 1024
private const val kIconEdge = 256
private const val kToggle = 0
private const val kNext = 1
private const val kPrevious = 2
private const val kLike = 3
private const val kProtocol = 1 // 会话快照的协议版本，与 native 的 Reader 一致

/**
 * 媒体会话服务：读取系统正在播放的歌曲和传输能力，按字段编成一条快照上报。
 * 状态来自媒体会话的回调；只有播放进度每 30 秒重新同步一次，未获授权时每 5 秒重试一次。
 * 采样和命令在 io 线程串行执行，封面下载与解码在 art 线程。
 */
internal object MediaService {
    @Volatile private var active: Session? = null

    /** 开始监听媒体会话；未获得通知使用权时上报不可用状态，并等待授权。 */
    fun start(context: Context) {
        stop()
        val app = context.applicationContext
        val manager = app.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
        if (manager == null) {
            publishEmpty(-1)
            return
        }
        val session = Session(app, manager, ComponentName(app, MediaNotificationService::class.java))
        active = session
        session.begin()
    }

    /** 停止监听并清空 native 侧快照，避免停用后继续显示旧歌曲。 */
    fun stop() {
        val session = active
        active = null
        session?.close()
        publishEmpty(-1)
    }

    /** native 侧就绪后重发当前状态，补上启动竞态期间丢掉的上报。 */
    fun republish() {
        request()
    }

    /** 回到前台后重新核对授权和会话；从授权设置页返回时靠它恢复。 */
    fun resume() {
        request()
    }

    /** 下发传输控制命令；返回值只表示命令已排队，不表示播放器已执行。 */
    fun command(action: Int): Boolean {
        val session = active ?: return false
        Workers.run(Worker.Io) { session.command(action) }
        return true
    }

    /** 请求跳转到指定播放位置；返回值只表示请求已排队。 */
    fun seek(positionMs: Long): Boolean {
        val session = active ?: return false
        Workers.run(Worker.Io) { session.seek(positionMs) }
        return true
    }

    /** 会话可能变了：合并到 io 线程做一次读取。可以在任意线程调用。 */
    private fun request() {
        val session = active ?: return
        if (session.queued.compareAndSet(false, true)) {
            Workers.run(Worker.Io) {
                session.queued.set(false)
                session.sample()
            }
        }
    }

    /** 上报“没有可展示的会话”；permission 为 0 表示未授权，-1 表示尚未查询。 */
    private fun publishEmpty(permission: Int) {
        Native.publishBlob(Channel.MEDIA, MediaKey.SESSION, encode { stream ->
            stream.writeInt(kProtocol)
            stream.writeInt(permission)
            stream.writeInt(0)
            stream.writeInt(0)
            stream.writeLong(0L)
            stream.writeLong(0L)
            stream.writeFloat(0f)
            stream.writeLong(0L)
            stream.writeInt(-1)
            repeat(6) { writeText(stream, "") }
        })
    }

    /** 某个可展示会话的元数据和播放状态。 */
    private class Selected(
        val controller: MediaController,
        val metadata: MediaMetadata?,
        val playback: PlaybackState?,
        val packageName: String,
        val rank: Int
    )

    private class Session(
        private val app: Context,
        private val manager: MediaSessionManager,
        private val listener: ComponentName
    ) {
        val queued = AtomicBoolean(false) // 已有一次读取在排队
        @Volatile private var controller: MediaController? = null
        private var lastTrackKey = ""
        private var lastArtKey = ""
        private var lastArt: ByteArray? = null
        private var sentArtKey = "" // 已交给 native 的封面键，相同键不重复上传
        private var pendingArt: Future<ByteArray?>? = null
        private var lastAppPackage = ""
        private var lastAppName = ""
        private var resync: Task? = null // 播放期间的进度同步
        private var retry: Task? = null // 未获授权时的重试
        @Volatile private var live = true
        private var watching: MediaController? = null // 已挂回调的会话

        /** 系统会话列表变化时重新读取；回调在主线程，只负责转交。 */
        private val sessions = MediaSessionManager.OnActiveSessionsChangedListener { request() }

        /** 当前会话的元数据、播放状态或会话本身变化时重新读取。 */
        private val changes = object : MediaController.Callback() {
            override fun onMetadataChanged(metadata: MediaMetadata?) = request()
            override fun onPlaybackStateChanged(state: PlaybackState?) = request()
            override fun onSessionDestroyed() = request()
        }

        /** 注册会话列表回调；没有通知使用权时由 SecurityException 报告，之后靠重试等待授权。 */
        fun begin() {
            try {
                manager.addOnActiveSessionsChangedListener(sessions, listener)
            } catch (_: SecurityException) {
                // 未授权：publish 时会带出 permission=0，重试任务负责等授权。
            } catch (error: Throwable) {
                Log.w(TAG, "监听媒体会话失败", error)
            }
            sample()
        }

        /** 释放回调；只改 io 线程上的字段，不接触界面。 */
        fun close() {
            live = false
            runCatching { manager.removeOnActiveSessionsChangedListener(sessions) }
            Workers.run(Worker.Io) {
                resync?.cancel()
                retry?.cancel()
                release()
            }
        }

        /** 判断系统是否已把本应用的通知监听服务加入允许列表。 */
        private fun accessGranted(): Boolean {
            return try {
                val enabled = Settings.Secure.getString(app.contentResolver, "enabled_notification_listeners")
                    ?: return false
                enabled.split(':').any { ComponentName.unflattenFromString(it) == listener }
            } catch (_: Throwable) {
                false
            }
        }

        /** 读取当前会话并上报；读取失败按暂无会话处理。 */
        fun sample() {
            if (!live) return
            var granted = false
            try {
                granted = accessGranted()
                if (granted) {
                    // 授权后不再需要重试；之后靠会话回调驱动。
                    retry?.cancel()
                    retry = null
                } else {
                    clear(0)
                    return
                }
                val chosen = choose(manager.getActiveSessions(listener)) ?: run {
                    clear(1)
                    return
                }
                watch(chosen)
                publishSession(chosen)
            } catch (error: Throwable) {
                Log.w(TAG, "读取媒体会话失败", error)
                clear(if (granted) 1 else 0)
            }
        }

        /**
         * 清空 native 侧快照；读取权限或会话消失后不能继续沿用上一首的数据。
         * 未授权时没有系统回调可依赖，改为低频重试，直到用户授权。
         */
        private fun clear(permission: Int) {
            release()
            publishEmpty(permission)
            if (permission == 0 && retry == null) {
                retry = Workers.every(kRetryMs, on = Worker.Io) { sample() }
            }
        }

        /** 释放会话缓存；只改 io 线程上的字段，不接触界面。 */
        private fun release() {
            watching?.let { runCatching { it.unregisterCallback(changes) } }
            watching = null
            controller = null
            pendingArt?.cancel(true)
            pendingArt = null
            lastTrackKey = ""
            lastArtKey = ""
            lastArt = null
            sentArtKey = ""
            resync?.cancel()
            resync = null
        }

        /** 给选中的会话挂上回调；会话换了就换回调。回调投递到主线程，只负责转交。 */
        private fun watch(chosen: Selected) {
            if (watching === chosen.controller) return
            watching?.let { runCatching { it.unregisterCallback(changes) } }
            watching = chosen.controller
            chosen.controller.registerCallback(changes, Handler(Looper.getMainLooper()))
        }

        /** 在活跃会话里选出最值得展示的一个：正在播放的优先，其次是暂停的，再是只有标题的。 */
        private fun choose(sessions: List<MediaController>): Selected? {
            val candidates = ArrayList<Selected>()
            for (source in sessions) {
                try {
                    val packageName = source.packageName ?: continue
                    if (packageName == app.packageName) continue
                    val metadata = source.metadata
                    val playback = source.playbackState
                    val state = playback?.state ?: PlaybackState.STATE_NONE
                    val hasTitle = text(metadata, MediaMetadata.METADATA_KEY_TITLE, MediaMetadata.METADATA_KEY_DISPLAY_TITLE).isNotEmpty()
                    val rank = when {
                        state == PlaybackState.STATE_PLAYING || state == PlaybackState.STATE_BUFFERING ||
                            state == PlaybackState.STATE_CONNECTING -> 3
                        state == PlaybackState.STATE_PAUSED -> 2
                        hasTitle -> 1
                        else -> 0
                    }
                    if (rank > 0) candidates += Selected(source, metadata, playback, packageName, rank)
                } catch (_: Throwable) {
                    // 单个失效会话不影响其他来源。
                }
            }
            return candidates.maxWithOrNull(
                compareBy<Selected> { it.rank }
                    .thenBy { it.playback?.lastPositionUpdateTime ?: 0L }
                    .thenBy { if (isSystemPackage(it.packageName)) 0 else 1 }
            )
        }

        private fun isSystemPackage(packageName: String): Boolean {
            val target = packageName.lowercase(Locale.ROOT)
            return target == "android" || target.startsWith("com.android.") || target.startsWith("com.tinnove.")
        }

        private fun text(metadata: MediaMetadata?, vararg keys: String): String {
            if (metadata == null) return ""
            for (key in keys) {
                val value = runCatching { metadata.getText(key)?.toString() }.getOrNull()
                if (!value.isNullOrBlank()) return value
            }
            return ""
        }

        private fun ratingState(metadata: MediaMetadata?): Int {
            val rating = metadata?.getRating(MediaMetadata.METADATA_KEY_USER_RATING) ?: return -1
            return if (rating.ratingStyle == Rating.RATING_HEART) {
                if (rating.hasHeart()) 1 else 0
            } else {
                -1
            }
        }

        private fun albumArt(metadata: MediaMetadata?): Bitmap? {
            if (metadata == null) return null
            return runCatching {
                metadata.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                    ?: metadata.getBitmap(MediaMetadata.METADATA_KEY_ART)
                    ?: metadata.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
            }.getOrNull()
        }

        private fun artUrls(metadata: MediaMetadata?): List<String> {
            if (metadata == null) return emptyList()
            return listOf(
                MediaMetadata.METADATA_KEY_ALBUM_ART_URI,
                MediaMetadata.METADATA_KEY_ART_URI,
                MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI
            ).mapNotNull { key ->
                runCatching { metadata.getString(key) }.getOrNull()?.takeIf { it.isNotBlank() }
            }.distinct()
        }

        /** 高清图失败时保留会话位图。只有没有位图时才继续读取原始 URI。 */
        private fun loadArt(preferred: String?, fallback: List<String>): ByteArray? {
            for (value in (listOfNotNull(preferred) + fallback).distinct()) {
                if (Thread.currentThread().isInterrupted) return null
                val bitmap = if (value.startsWith("https://")) {
                    remoteArt(value)
                } else {
                    runCatching { decodeUri(Uri.parse(value)) }.getOrNull()
                } ?: continue
                try {
                    if (value == preferred && fallback.isEmpty() &&
                        minOf(bitmap.width, bitmap.height) < MediaArt.EDGE) continue
                    val bytes = encodeArt(bitmap, bitmap.hasAlpha(), kArtEdge, kArtLimit) ?: continue
                    return bytes
                } finally {
                    bitmap.recycle()
                }
            }
            return null
        }

        private fun remoteArt(value: String): Bitmap? = runCatching {
            val connection = URL(value).openConnection() as HttpURLConnection
            connection.connectTimeout = 3_000
            connection.readTimeout = 3_000
            connection.instanceFollowRedirects = true
            connection.useCaches = false
            connection.setRequestProperty("User-Agent", "Mozilla/5.0")
            try {
                connection.inputStream.use { BitmapFactory.decodeStream(it) }
            } finally {
                connection.disconnect()
            }
        }.getOrNull()

        private fun decodeUri(uri: Uri): Bitmap? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            app.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            val longest = maxOf(bounds.outWidth, bounds.outHeight)
            while (longest > 0 && longest / sample > kArtEdge) sample *= 2
            val options = BitmapFactory.Options().apply { inSampleSize = sample }
            return app.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        }

        /** 没有专辑图时使用播放应用图标，仍只展示设备上的真实图像。 */
        private fun appIcon(packageName: String): ByteArray? = runCatching {
            val manager = app.packageManager
            val info = manager.getApplicationInfo(packageName, 0)
            val size = kIconEdge
            val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val drawable = info.loadIcon(manager)
            drawable.setBounds(0, 0, size, size)
            drawable.draw(Canvas(bitmap))
            encodeArt(bitmap, png = true, maxEdge = kIconEdge, maxBytes = kArtLimit).also { bitmap.recycle() }
        }.getOrNull()

        /** 压缩封面或应用图标；超过大小限制时逐级缩小，最后放弃封面。 */
        private fun encodeArt(bitmap: Bitmap?, png: Boolean, maxEdge: Int, maxBytes: Int): ByteArray? {
            if (bitmap == null || bitmap.width <= 0 || bitmap.height <= 0 || bitmap.isRecycled) return null
            val source = if (bitmap.config == Bitmap.Config.HARDWARE) {
                runCatching { bitmap.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull() ?: return null
            } else {
                bitmap
            }
            var edge = maxEdge
            var quality = 85
            try {
                repeat(4) {
                    val longest = maxOf(source.width, source.height)
                    val scaled = runCatching {
                        if (longest <= edge) {
                            source
                        } else {
                            val ratio = edge.toFloat() / longest
                            Bitmap.createScaledBitmap(
                                source,
                                maxOf(1, (source.width * ratio).roundToInt()),
                                maxOf(1, (source.height * ratio).roundToInt()),
                                true
                            )
                        }
                    }.getOrNull() ?: return null
                    val bytes = runCatching {
                        ByteArrayOutputStream().use { output ->
                            val format = if (png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
                            scaled.compress(format, quality, output)
                            output.toByteArray()
                        }
                    }.getOrNull()
                    if (scaled !== source) scaled.recycle()
                    if (bytes != null && bytes.isNotEmpty() && bytes.size <= maxBytes) return bytes
                    edge = maxOf(64, edge * 3 / 4)
                    quality = maxOf(50, quality - 10)
                }
                return null
            } finally {
                if (source !== bitmap) source.recycle()
            }
        }

        private fun appName(packageName: String): String {
            if (packageName == lastAppPackage) return lastAppName
            val label = runCatching {
                val info = app.packageManager.getApplicationInfo(packageName, 0)
                app.packageManager.getApplicationLabel(info).toString()
            }.getOrNull()?.takeIf { it.isNotBlank() } ?: packageName.ifBlank { "音乐" }
            lastAppPackage = packageName
            lastAppName = label
            return label
        }

        private fun publishSession(chosen: Selected) {
            val metadata = chosen.metadata
            val playback = chosen.playback
            val title = text(metadata, MediaMetadata.METADATA_KEY_TITLE, MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
            val artist = text(
                metadata,
                MediaMetadata.METADATA_KEY_ARTIST,
                MediaMetadata.METADATA_KEY_ALBUM_ARTIST,
                MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE
            )
            val album = text(metadata, MediaMetadata.METADATA_KEY_ALBUM)
            val duration = metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.coerceAtLeast(0L) ?: 0L
            val state = playback?.state ?: PlaybackState.STATE_NONE
            val playing = state == PlaybackState.STATE_PLAYING || state == PlaybackState.STATE_BUFFERING ||
                state == PlaybackState.STATE_CONNECTING
            val actions = playback?.actions ?: 0L
            val speed = playback?.playbackSpeed?.takeIf { it.isFinite() && it > 0f } ?: 0f
            var position = playback?.position?.coerceAtLeast(0L) ?: 0L
            val lastUpdate = playback?.lastPositionUpdateTime ?: 0L
            val elapsed = SystemClock.elapsedRealtime() - lastUpdate
            if (state == PlaybackState.STATE_PLAYING && speed > 0f && lastUpdate > 0L &&
                elapsed in 0..kEstimateLimitMs) {
                position += (elapsed * speed).toLong()
            }
            if (duration > 0L) position = position.coerceIn(0L, duration)
            val rating = ratingState(metadata)
            val appName = appName(chosen.packageName)
            val urls = artUrls(metadata)
            val preferred = MediaArt.preferredUrl(urls)
            val trackKey = listOf(
                chosen.packageName,
                title,
                artist,
                album,
                duration,
                metadata?.getString(MediaMetadata.METADATA_KEY_MEDIA_ID).orEmpty(),
                preferred.orEmpty()
            ).joinToString("|")
            if (trackKey != lastTrackKey) {
                pendingArt?.cancel(true)
                pendingArt = null
                lastTrackKey = trackKey
                val art = albumArt(metadata)
                val embedded = encodeArt(art, art?.hasAlpha() == true, kArtEdge, kArtLimit)
                lastArt = embedded ?: appIcon(chosen.packageName)
                lastArtKey = "$trackKey|local"
                val needHd = preferred != null && (art == null || minOf(art.width, art.height) < MediaArt.EDGE)
                if (needHd || (embedded == null && urls.isNotEmpty())) {
                    val fallback = if (embedded == null) urls else emptyList()
                    pendingArt = Workers.submit(Worker.Art) { loadArt(preferred, fallback) }
                }
            }
            // 只取当前歌曲的结果，下载期间媒体控制和状态回调照常运行。
            val request = pendingArt
            if (request != null && request.isDone) {
                pendingArt = null
                runCatching { request.get() }.getOrNull()?.let { bytes ->
                    lastArt = bytes
                    lastArtKey = "$trackKey|uri"
                }
            }
            controller = chosen.controller
            // 整份快照一次上报，歌名、状态和封面键来自同一首歌。
            val artKey = lastArtKey
            val art = lastArt
            Native.publishBlob(Channel.MEDIA, MediaKey.SESSION, encode { stream ->
                stream.writeInt(kProtocol)
                stream.writeInt(1)
                stream.writeInt(1)
                stream.writeInt(if (playing) 1 else 0)
                stream.writeLong(duration)
                stream.writeLong(position)
                stream.writeFloat(speed)
                stream.writeLong(actions)
                stream.writeInt(rating)
                writeText(stream, title)
                writeText(stream, artist)
                writeText(stream, album)
                writeText(stream, appName)
                writeText(stream, chosen.packageName)
                writeText(stream, artKey)
            })
            // 封面只在换歌或换图时上传一次，不随每次快照重复传输。
            if (art != null && art.isNotEmpty() && artKey != sentArtKey) {
                sentArtKey = artKey
                Native.publishBlob(Channel.MEDIA, MediaKey.ARTWORK, encode { stream ->
                    writeText(stream, artKey)
                    stream.write(art)
                })
            }
            // 播放中的进度由 native 自行推进，这里只做低频校准；暂停或没有会话时不需要。
            if (playing && resync == null) {
                resync = Workers.every(kResyncMs, on = Worker.Io) { sample() }
            } else if (!playing) {
                resync?.cancel()
                resync = null
            }
        }

        /** 解析当前可控制的会话；缓存失效时重新在活跃会话里选择。 */
        private fun resolveController(): MediaController? {
            if (!accessGranted()) return null
            val sessions = try {
                manager.getActiveSessions(listener)
            } catch (_: Throwable) {
                return null
            }
            return choose(sessions)?.controller
        }

        private fun toggleLike(target: MediaController) {
            val metadata = target.metadata
            val rating = metadata?.getRating(MediaMetadata.METADATA_KEY_USER_RATING)
            val liked = rating?.takeIf { it.ratingStyle == Rating.RATING_HEART }?.hasHeart() ?: false
            target.transportControls.setRating(Rating.newHeartRating(!liked))
        }

        /** 控制命令只下发，不本地修改界面状态，结果由会话回调确认。 */
        fun command(action: Int) {
            if (!live) return
            try {
                val target = controller ?: resolveController() ?: return
                when (action) {
                    kToggle -> {
                        val state = target.playbackState?.state
                        if (state == PlaybackState.STATE_PLAYING || state == PlaybackState.STATE_BUFFERING ||
                            state == PlaybackState.STATE_CONNECTING) {
                            target.transportControls.pause()
                        } else {
                            target.transportControls.play()
                        }
                    }
                    kNext -> target.transportControls.skipToNext()
                    kPrevious -> target.transportControls.skipToPrevious()
                    kLike -> toggleLike(target)
                }
            } catch (error: Throwable) {
                Log.w(TAG, "媒体控制失败", error)
            }
            // 会话不一定回调，稍后补读一次确认。
            Workers.after(kAfterCommandMs, Worker.Io) { sample() }
        }

        /** 请求跳转；结果由会话回调确认，稍后补读一次。 */
        fun seek(positionMs: Long) {
            if (!live) return
            try {
                val target = controller ?: resolveController() ?: return
                target.transportControls.seekTo(positionMs.coerceAtLeast(0L))
            } catch (error: Throwable) {
                Log.w(TAG, "媒体跳转失败", error)
            }
            Workers.after(kAfterCommandMs, Worker.Io) { sample() }
        }
    }
}

private fun encode(write: (DataOutputStream) -> Unit): ByteArray {
    val out = ByteArrayOutputStream()
    DataOutputStream(out).use(write)
    return out.toByteArray()
}

private fun writeText(stream: DataOutputStream, value: String) {
    val bytes = value.toByteArray(Charsets.UTF_8)
    stream.writeInt(bytes.size)
    stream.write(bytes)
}
