package dev.deepal.desktop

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
import android.os.SystemClock
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.util.Log
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

private const val kMediaTag = "AndroidMedia"
private const val kMediaPollMs = 500L
private const val kMediaEstimateLimitMs = 6 * 60 * 60 * 1000L
private const val kMediaArtEdge = 512
private const val kMediaArtLimit = 300 * 1024
private const val kMediaIconEdge = 256
private const val kMediaToggle = 0
private const val kMediaNext = 1
private const val kMediaPrevious = 2
private const val kMediaLike = 3

/** 系统只要求声明监听服务即可授予读取媒体会话的资格，实际读取在 AndroidMedia 中完成。 */
class MediaNotificationService : NotificationListenerService()

/** 读取系统媒体会话，把当前播放的歌曲信息和传输能力发布给原生音乐卡片。 */
object AndroidMedia {
    private val worker = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "deepal-media").apply { isDaemon = true }
    }
    private val artWorker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "deepal-media-art").apply { isDaemon = true }
    }
    @Volatile private var active: Session? = null

    /** 原生缓存写入入口，参数顺序与 media_data.cppm 一致。 */
    private external fun publish(
        permission: Int,
        available: Boolean,
        title: String,
        artist: String,
        album: String,
        appName: String,
        packageName: String,
        playing: Boolean,
        durationMs: Long,
        positionMs: Long,
        speed: Float,
        actions: Long,
        ratingHeart: Int,
        artKey: String,
        art: ByteArray?
    )

    /** 开始读取媒体会话；未获得通知使用权时只发布不可用状态。 */
    fun start(context: Context) {
        stop()
        val app = context.applicationContext
        val manager = app.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
        if (manager == null) {
            publish(-1, false, "", "", "", "", "", false, 0L, 0L, 0f, 0L, -1, "", null)
            return
        }
        val session = Session(app, manager, ComponentName(app, MediaNotificationService::class.java))
        active = session
        session.poll = worker.scheduleWithFixedDelay(session::sample, 0, kMediaPollMs, TimeUnit.MILLISECONDS)
    }

    /** 停止读取并清空原生快照，避免停用后继续显示旧歌曲。 */
    fun stop() {
        val session = active
        active = null
        session?.poll?.cancel(false)
        publish(-1, false, "", "", "", "", "", false, 0L, 0L, 0f, 0L, -1, "", null)
        worker.execute { session?.release() }
    }

    /** 下发传输控制命令；返回值只表示命令已排队，不表示播放器已执行。 */
    fun command(action: Int): Boolean {
        val session = active ?: return false
        worker.execute { session.command(action) }
        return true
    }

    /** 请求跳转到指定播放位置；返回值只表示请求已排队。 */
    fun seek(positionMs: Long): Boolean {
        val session = active ?: return false
        worker.execute { session.seek(positionMs) }
        return true
    }

    private fun after(delayMs: Long, action: () -> Unit) {
        worker.schedule(action, delayMs, TimeUnit.MILLISECONDS)
    }

    /** 某个可展示会话的元数据和播放状态。 */
    private data class Selected(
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
        var poll: ScheduledFuture<*>? = null
        @Volatile private var controller: MediaController? = null
        private var lastTrackKey = ""
        private var lastArtKey = ""
        private var lastArt: ByteArray? = null
        private var pendingArt: Future<ByteArray?>? = null
        private var lastAppPackage = ""
        private var lastAppName = ""

        /** 释放会话缓存；只改工作线程字段，不接触界面。 */
        fun release() {
            pendingArt?.cancel(true)
            pendingArt = null
            controller = null
            lastTrackKey = ""
            lastArtKey = ""
            lastArt = null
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

        /** 周期读取活跃会话；权限检查通过后，读取失败按暂无会话处理。 */
        fun sample() {
            if (AndroidMedia.active !== this) return
            var granted = false
            try {
                if (!accessGranted()) {
                    clear(0)
                    return
                }
                granted = true
                val sessions = try {
                    manager.getActiveSessions(listener)
                } catch (_: SecurityException) {
                    clear(0)
                    return
                }
                val chosen = choose(sessions)
                if (chosen == null) {
                    clear(1)
                    return
                }
                publishSession(chosen)
            } catch (error: Throwable) {
                Log.w(kMediaTag, "读取媒体会话失败", error)
                clear(if (granted) 1 else 0)
            }
        }

        /** 清空界面快照；读取权限或会话消失后不能继续沿用上一首的数据。 */
        private fun clear(permission: Int) {
            release()
            AndroidMedia.publish(permission, false, "", "", "", "", "", false, 0L, 0L, 0f, 0L, -1, "", null)
        }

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
                    val bytes = encodeArt(bitmap, bitmap.hasAlpha(), kMediaArtEdge, kMediaArtLimit) ?: continue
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
            while (longest > 0 && longest / sample > kMediaArtEdge) sample *= 2
            val options = BitmapFactory.Options().apply { inSampleSize = sample }
            return app.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        }

        /** 没有专辑图时使用播放应用图标，仍只展示设备上的真实图像。 */
        private fun appIcon(packageName: String): ByteArray? = runCatching {
            val manager = app.packageManager
            val info = manager.getApplicationInfo(packageName, 0)
            val size = kMediaIconEdge
            val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val drawable = info.loadIcon(manager)
            drawable.setBounds(0, 0, size, size)
            drawable.draw(Canvas(bitmap))
            encodeArt(bitmap, png = true, maxEdge = kMediaIconEdge, maxBytes = kMediaArtLimit).also { bitmap.recycle() }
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
                elapsed in 0..kMediaEstimateLimitMs) {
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
                val embedded = encodeArt(art, art?.hasAlpha() == true, kMediaArtEdge, kMediaArtLimit)
                lastArt = embedded ?: appIcon(chosen.packageName)
                lastArtKey = "$trackKey|local"
                val needHd = preferred != null && (art == null || minOf(art.width, art.height) < MediaArt.EDGE)
                if (needHd || (embedded == null && urls.isNotEmpty())) {
                    val fallback = if (embedded == null) urls else emptyList()
                    pendingArt = artWorker.submit<ByteArray?> { loadArt(preferred, fallback) }
                }
            }
            // 只取当前歌曲的结果，下载期间媒体控制和状态轮询照常运行。
            val request = pendingArt
            if (request != null && request.isDone) {
                pendingArt = null
                runCatching { request.get() }.getOrNull()?.let { bytes ->
                    lastArt = bytes
                    lastArtKey = "$trackKey|uri"
                }
            }
            controller = chosen.controller
            AndroidMedia.publish(
                1, true, title, artist, album, appName, chosen.packageName, playing, duration, position, speed,
                actions, rating, lastArtKey, lastArt
            )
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

        /** 控制命令只下发，不本地修改界面状态，结果由下一轮读取确认。 */
        fun command(action: Int) {
            if (AndroidMedia.active !== this) return
            try {
                val target = controller ?: resolveController() ?: return
                when (action) {
                    kMediaToggle -> {
                        val state = target.playbackState?.state
                        if (state == PlaybackState.STATE_PLAYING || state == PlaybackState.STATE_BUFFERING ||
                            state == PlaybackState.STATE_CONNECTING) {
                            target.transportControls.pause()
                        } else {
                            target.transportControls.play()
                        }
                    }
                    kMediaNext -> target.transportControls.skipToNext()
                    kMediaPrevious -> target.transportControls.skipToPrevious()
                    kMediaLike -> toggleLike(target)
                }
            } catch (error: Throwable) {
                Log.w(kMediaTag, "媒体控制失败", error)
            }
            AndroidMedia.after(250L) { if (AndroidMedia.active === this) sample() }
        }

        /** 请求跳转后立即补读一次状态，回到界面仍需等原生刷新。 */
        fun seek(positionMs: Long) {
            if (AndroidMedia.active !== this) return
            try {
                val target = controller ?: resolveController() ?: return
                target.transportControls.seekTo(positionMs.coerceAtLeast(0L))
            } catch (error: Throwable) {
                Log.w(kMediaTag, "媒体跳转失败", error)
            }
            AndroidMedia.after(250L) { if (AndroidMedia.active === this) sample() }
        }
    }
}
