package dev.deepal.desktop.amap.carlink

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import android.util.Log

private const val kLogTag = "CarLinkService" // 日志标签

/**
 * 手机推送路线的引擎服务，运行在独立的 :carlink 进程里。GBL 引擎是随 CarUI 带入的高德车机版原生代码，
 * 从未在车机上验证过；它即使崩溃也只结束这个进程，桌面与高德不受影响，主进程会重新绑定并重启引擎。
 * 进程间用 Messenger 传递消息，约定见 CarLinkProtocol。
 */
class CarLinkService : Service() {
    override fun onBind(intent: Intent): IBinder = EngineSession.bind(applicationContext)

    override fun onDestroy() {
        EngineSession.disconnect()
        super.onDestroy()
    }
}

/** GBL 是进程级引擎。解绑让系统缓存或回收进程，重新绑定存活的进程时不再创建引擎和工作线程。 */
private object EngineSession {
    private val main = Handler(Looper.getMainLooper()) // 服务线程
    private val clients = ArrayList<Messenger>() // 已连接的主进程，通常只有一个
    private lateinit var engine: CarLinkEngine // 引擎驱动

    /** 主进程发来的消息。 */
    private val incoming = Handler(Looper.getMainLooper()) { message ->
        message.replyTo?.let { remember(it) }
        val data = message.data
        when (message.what) {
            CarLinkProtocol.START -> engine.start()
            CarLinkProtocol.SET_ADIU -> engine.setAdiu(data.getString(CarLinkProtocol.KEY_ADIU) ?: "")
            CarLinkProtocol.REQUEST_QR -> engine.requestQr()
            CarLinkProtocol.LOGOUT -> engine.logout()
            else -> Log.w(kLogTag, "未知消息 ${message.what}")
        }
        true
    }

    fun bind(applicationContext: android.content.Context): IBinder {
        if (!::engine.isInitialized) initialize(applicationContext)
        return Messenger(incoming).binder
    }

    fun disconnect() {
        clients.clear()
    }

    private fun initialize(applicationContext: android.content.Context) {
        Log.i(kLogTag, "引擎进程启动 ${android.os.Process.myPid()}")
        engine = CarLinkEngine(applicationContext, object : CarLinkCallbacks {
            override fun onState(
                loggedIn: Boolean,
                uid: String,
                nickname: String,
                username: String,
                mobile: String,
                receiving: Boolean,
                issue: String,
            ) {
                main.post {
                    broadcast(CarLinkProtocol.STATE) {
                        it.putBoolean(CarLinkProtocol.KEY_LOGGED_IN, loggedIn)
                        it.putString(CarLinkProtocol.KEY_UID, uid)
                        it.putString(CarLinkProtocol.KEY_NICKNAME, nickname)
                        it.putString(CarLinkProtocol.KEY_USERNAME, username)
                        it.putString(CarLinkProtocol.KEY_MOBILE, mobile)
                        it.putBoolean(CarLinkProtocol.KEY_RECEIVING, receiving)
                        it.putString(CarLinkProtocol.KEY_ISSUE, issue)
                    }
                }
            }

            override fun onQr(data: ByteArray, timeoutSeconds: Int) {
                main.post {
                    broadcast(CarLinkProtocol.QR) {
                        it.putByteArray(CarLinkProtocol.KEY_CONTENT, data)
                        it.putInt(CarLinkProtocol.KEY_TIMEOUT, timeoutSeconds)
                    }
                }
            }

            override fun onQrFailed(message: String) {
                main.post {
                    broadcast(CarLinkProtocol.QR_FAILED) { it.putString(CarLinkProtocol.KEY_MESSAGE, message) }
                }
            }

            override fun onPlan(plan: CarLinkPlan) {
                main.post { broadcast(CarLinkProtocol.PLAN, plan.toBundle()) }
            }
        })
    }

    /** 记住回信地址。 */
    private fun remember(client: Messenger) {
        if (clients.none { it.binder == client.binder }) {
            clients.add(client)
        }
    }

    /** 向所有已连接的主进程发消息；对方已不在时从列表移除。 */
    private fun broadcast(what: Int, fill: (Bundle) -> Unit) {
        broadcast(what, Bundle().also(fill))
    }

    private fun broadcast(what: Int, data: Bundle) {
        val dead = ArrayList<Messenger>()
        for (client in clients) {
            try {
                client.send(Message.obtain(null, what).apply { this.data = data })
            } catch (error: RemoteException) {
                dead.add(client)
            }
        }
        clients.removeAll(dead)
    }
}
