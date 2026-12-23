package dev.deepal.desktop

import android.graphics.SurfaceTexture

/**
 * Kotlin 向 native 上报状态的唯一入口。
 * 按 (channel, key) 分发到 native 对应服务的属性；channel 与 key 的数值见 core.Channels。
 * 所有函数都可以在任意线程调用，native 侧会切到 UI 线程。
 */
internal object Native {
    /** 上报一个整数状态。 */
    external fun publishInt(channel: Int, key: Int, value: Int)

    /** 上报一个单精度浮点状态。 */
    external fun publishFloat(channel: Int, key: Int, value: Float)

    /** 上报一组需要保持一致的整数，例如一轮空调读回。 */
    external fun publishInts(channel: Int, key: Int, values: IntArray)

    /** 上报一段文字。 */
    external fun publishText(channel: Int, key: Int, value: String)

    /** 上报一条二进制消息，例如媒体会话快照、封面或 Wi-Fi 快照。 */
    external fun publishBlob(channel: Int, key: Int, value: ByteArray)

    /**
     * 分屏卡片的一帧通知。这是事件而不是状态，所以单独一个入口。
     * @param slot 导航为 0，选中的应用为 1
     * @param token 输出面的编号，用来隔离应用切换前的旧回调
     * @param texture 新的输出面；为空表示这不是一次输出面更换
     * @param event 0 新输出面，1 有新帧，2 请求复查画面
     */
    external fun postFrame(slot: Int, token: Long, texture: SurfaceTexture?, event: Int)

    /**
     * 卡片虚拟屏输出尺寸与可见区域。原厂导航窄卡输出全宽，桌面只绘制左侧卡片宽度。
     * @param slot 导航为 0，选中的应用为 1
     * @param displayWidth 虚拟屏实际输出宽度
     * @param displayHeight 虚拟屏实际输出高度
     * @param visibleWidth 卡片可见区域宽度
     * @param visibleHeight 卡片可见区域高度
     */
    external fun cardViewport(slot: Int, displayWidth: Int, displayHeight: Int, visibleWidth: Int, visibleHeight: Int)
}
