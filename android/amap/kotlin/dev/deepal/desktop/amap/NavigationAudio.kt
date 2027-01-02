package dev.deepal.desktop.amap

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaPlayer
import dev.deepal.desktop.shell.HostedNavi

/** 仅由内置高德的播报播放器调用。音量、静音和输出设备由车机音频策略选择。 */
internal object NavigationAudio {
    private val defaultPrompt = AudioAttributes.Builder().build()
    private val guidance = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    /** 高德可能在合成语音过程中切换采样率并重建音轨，保留原来的格式、缓冲区和通话路由。 */
    @JvmStatic
    fun createTrack(stream: Int, sampleRate: Int, channels: Int, encoding: Int, bufferSize: Int, mode: Int): AudioTrack {
        val attributes = if (stream == AudioManager.STREAM_MUSIC) {
            guidance
        } else {
            AudioAttributes.Builder().setLegacyStreamType(stream).build()
        }
        val format = AudioFormat.Builder()
            .setSampleRate(sampleRate)
            .setChannelMask(channels)
            .setEncoding(encoding)
            .build()
        return AudioTrack(attributes, format, bufferSize, mode, AudioManager.AUDIO_SESSION_ID_GENERATE)
    }

    /** 高德 17.06 的 AudioPlayerTask 类型 1、2、3 分别是本地文件、assets 和 raw 资源。 */
    @JvmStatic
    fun configurePrompt(player: MediaPlayer, type: Int) {
        // 同一个 MediaPlayer 会被复用，下一条非导航任务要恢复默认用途。
        val navigating = type in 1..3 && HostedNavi.isInNavigation()
        player.setAudioAttributes(if (navigating) guidance else defaultPrompt)
    }
}
