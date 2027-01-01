package dev.deepal.desktop.amap.carlink

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * 手机互联的面板与提示，叠在托管的高德主界面之上：高德的界面窗口是桌面之下的子窗口，
 * 叠加层跟着它一起显示在卡片矩形里，触摸由桌面转发到高德视图树后到达这里。
 */
internal class CarLinkUi {
    private companion object {
        const val kDim = 0x99000000.toInt() // 蒙层颜色
        const val kCard = 0xFFFFFFFF.toInt() // 面板底色
        const val kInk = 0xFF1C1C1E.toInt() // 主文字颜色
        const val kMuted = 0xFF6E6E73.toInt() // 次要文字颜色
        const val kAccent = 0xFF337DFE.toInt() // 高德蓝
        const val kBannerMillis = 4000L // 提示条停留时间
    }

    private val main = Handler(Looper.getMainLooper()) // 界面线程
    private var host: Activity? = null // 面板所属的托管界面
    private var panel: FrameLayout? = null // 面板根视图（含蒙层）
    private var banner: TextView? = null // 顶部提示条
    private var title: TextView? = null // 面板标题
    private var avatar: ImageView? = null // 用户头像
    private var qrImage: ImageView? = null // 二维码
    private var statusText: TextView? = null // 状态文字
    private var actionButton: Button? = null // 主按钮：刷新/重试/退出登录
    private val hideBanner = Runnable {
        val current = banner ?: return@Runnable
        current.animate().alpha(0f).withEndAction {
            if (banner === current) {
                remove(current)
                banner = null
            }
        }
    }

    /** 托管界面已就绪：记下宿主，之后的面板都叠在它上面。 */
    fun attach(activity: Activity) {
        detach()
        host = activity
    }

    /** 托管界面已销毁：撤下所有视图。 */
    fun detach() {
        main.removeCallbacks(hideBanner)
        banner?.let { remove(it) }
        banner = null
        dismiss()
        host = null
    }

    /** 收到手机推送的地点时在卡片顶部提示。 */
    fun banner(text: String) {
        val activity = host ?: return
        val decor = activity.window.decorView as? ViewGroup ?: return
        main.removeCallbacks(hideBanner)
        banner?.let { remove(it) }
        val view = TextView(activity).apply {
            setText(text)
            setTextColor(Color.WHITE)
            textSize = 16f
            setPadding(dp(activity, 20), dp(activity, 12), dp(activity, 20), dp(activity, 12))
            background = round(activity, 0xE0222222.toInt(), 22f)
            elevation = dp(activity, 4).toFloat()
        }
        banner = view
        decor.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            topMargin = dp(activity, 24)
        })
        main.postDelayed(hideBanner, kBannerMillis)
    }

    /**
     * 显示扫码面板。
     * @param bitmap 二维码；为空表示还没拿到
     * @param status 面板文字
     * @param action 主按钮文字；为空时不显示
     */
    fun showQr(bitmap: Bitmap?, status: String, action: String) {
        val activity = host ?: return
        val (root, _) = panel(activity)
        title?.text = "车机端登录"
        avatar?.visibility = View.GONE
        qrImage?.apply {
            setImageBitmap(bitmap)
            if (bitmap != null) {
                visibility = View.VISIBLE
            } else {
                visibility = View.GONE
            }
        }
        statusText?.text = status
        actionButton?.apply {
            text = action
            visibility = if (action.isEmpty()) View.GONE else View.VISIBLE
            setOnClickListener { CarLink.show() }
        }
        root.visibility = View.VISIBLE
    }

    /** 显示已登录的用户详情。 */
    fun showAccount(uid: String, nickname: String, username: String, mobile: String, receiving: Boolean) {
        val activity = host ?: return
        val (root, _) = panel(activity)
        title?.text = "用户详情"
        avatar?.visibility = View.VISIBLE
        qrImage?.setImageDrawable(null)
        qrImage?.visibility = View.GONE
        val name = listOf(nickname, username).firstOrNull { it.isNotEmpty() } ?: "高德账号"
        val lines = ArrayList<String>()
        lines.add(name)
        if (mobile.isNotEmpty()) {
            lines.add("手机号：$mobile")
        }
        if (uid.isNotEmpty()) {
            lines.add("UID：$uid")
        }
        lines.add(if (receiving) "已登录，正在接收手机发送的地点。" else "已登录，推送服务连接中…")
        statusText?.text = lines.joinToString("\n")
        actionButton?.apply {
            text = "退出登录"
            visibility = View.VISIBLE
            setOnClickListener {
                CarLink.dismissPanel()
                CarLink.logout()
            }
        }
        root.visibility = View.VISIBLE
    }

    /** 关闭后释放二维码、头像与面板视图，重新打开时按当前状态创建。 */
    fun dismiss() {
        panel?.let { remove(it) }
        panel = null
        title = null
        avatar = null
        qrImage = null
        statusText = null
        actionButton = null
    }

    /** 面板当前是否显示。 */
    fun isShowing(): Boolean = panel?.visibility == View.VISIBLE

    /** 取出或创建面板根视图与卡片；返回（根视图，卡片）。 */
    private fun panel(activity: Activity): Pair<FrameLayout, LinearLayout> {
        panel?.let { root -> return root to root.getChildAt(1) as LinearLayout }
        val density = dp(activity, 1).toFloat()
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(activity, 28), dp(activity, 24), dp(activity, 28), dp(activity, 20))
            background = round(activity, kCard, 24f)
            elevation = 8f * density
        }
        val heading = TextView(activity).apply {
            text = "用户详情"
            setTextColor(kInk)
            textSize = 20f
            gravity = Gravity.CENTER
        }
        card.addView(heading, LinearLayout.LayoutParams(-1, -2))
        val avatarView = ImageView(activity).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            val id = activity.resources.getIdentifier("auth_default_avatar", "drawable", activity.packageName)
            setImageResource(if (id != 0) id else android.R.drawable.ic_menu_myplaces)
            visibility = View.GONE
        }
        card.addView(avatarView, LinearLayout.LayoutParams(dp(activity, 72), dp(activity, 72)).apply { topMargin = dp(activity, 18) })
        val qr = ImageView(activity).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            visibility = View.GONE
        }
        card.addView(qr, LinearLayout.LayoutParams(dp(activity, 240), dp(activity, 240)).apply { topMargin = dp(activity, 18) })
        val status = TextView(activity).apply {
            setTextColor(kMuted)
            textSize = 15f
            gravity = Gravity.CENTER
            lineHeight = dp(activity, 22)
        }
        card.addView(status, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(activity, 16) })
        val action = Button(activity).apply {
            setTextColor(Color.WHITE)
            textSize = 15f
            backgroundTintList = android.content.res.ColorStateList.valueOf(kAccent)
            stateListAnimator = null
        }
        card.addView(action, LinearLayout.LayoutParams(-1, dp(activity, 46)).apply { topMargin = dp(activity, 18) })
        card.addView(Button(activity).apply {
            text = "关闭"
            setTextColor(kMuted)
            textSize = 15f
            setOnClickListener { CarLink.dismissPanel() }
        }, LinearLayout.LayoutParams(-1, dp(activity, 40)))
        val root = FrameLayout(activity).apply {
            setBackgroundColor(kDim)
            isClickable = true
            visibility = View.GONE
        }
        root.addView(View(activity), FrameLayout.LayoutParams(-1, -1))
        root.addView(card, FrameLayout.LayoutParams(dp(activity, 360), -2).apply { gravity = Gravity.CENTER })
        (activity.window.decorView as ViewGroup).addView(root, ViewGroup.LayoutParams(-1, -1))
        panel = root
        title = heading
        avatar = avatarView
        qrImage = qr
        statusText = status
        actionButton = action
        return root to card
    }

    private fun remove(view: View) {
        (view.parent as? ViewGroup)?.removeView(view)
    }

    private fun round(activity: Activity, color: Int, radius: Float): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(activity, radius.toInt()).toFloat()
    }

    private fun dp(activity: Activity, value: Int): Int = (value * android.content.res.Resources.getSystem().displayMetrics.density + 0.5f).toInt()
}
