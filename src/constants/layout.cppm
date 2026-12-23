// 界面几何常量：设计尺寸、主窗分区、分屏卡片和控制面板的尺寸。数值取自 design/ 下的设计稿。

export module deepal.constants.layout;

export namespace deepal {

/** 车机内容区尺寸；Android 按物理像素 1:1 绘制，Windows 预览按此尺寸等比缩放。 */
inline constexpr float kDesignWidth = 2560.f;
inline constexpr float kDesignHeight = 1440.f;

// 主窗分区，从上到下：状态栏、分屏区、启动栏
inline constexpr float kTopBarHeight = 94.f;  // 顶部状态栏高度
inline constexpr float kDockHeight = 162.f;   // 底部常驻启动栏高度
inline constexpr float kDockAppSize = 96.f;   // 底栏应用图标的可见边长
inline constexpr float kDockAppGap = 54.f;    // 底栏应用图标间距
inline constexpr float kDockAppRadius = 26.f; // 底栏应用图标圆角
inline constexpr float kDockSettingsOffset = kDockAppSize + kDockAppGap; // 设置图标中心相对底栏中心的横向偏移

// 分屏卡片
inline constexpr float kOuterMargin = 32.f;   // 卡片到内容区左右边缘的距离
inline constexpr float kPanelGap = 24.f;      // 相邻卡片的间距
inline constexpr float kCardRadius = 42.f;    // 卡片圆角，触摸转发判定使用同一半径
// 去掉外边距后可分配给卡片的宽度
inline constexpr float kSpan = kDesignWidth - 2.f * kOuterMargin;

// 控制面板（弹层）宽度
inline constexpr float kSheetWidth = 740.f;         // 通知、驾驶员资料、音量、电话
inline constexpr float kAppsSheetWidth = 1680.f;    // 全部应用
inline constexpr float kWifiSheetWidth = 1720.f;    // Wi-Fi
inline constexpr float kClimateSheetWidth = 2016.f; // 双区空调

// 宽布局阈值：面板不小于该尺寸时切换为横向铺开的布局
inline constexpr float kWidePanelWidth = 1100.f;
inline constexpr float kWidePanelHeight = 700.f;

} // namespace deepal
