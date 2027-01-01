// 时长与间隔：动画时长、界面低频刷新、等待平台回报的超时。

export module deepal.constants.timing;

import std;

export namespace deepal {

// 界面低频刷新与提示
inline constexpr std::chrono::milliseconds kClockTick { 1000 };     // 时钟、播放进度等每秒界面刷新
inline constexpr std::chrono::milliseconds kToastDuration { 1800 }; // 轻提示停留时间
inline constexpr std::chrono::milliseconds kTurnPairDelay { 40 };   // 等待左右两路回调配对
inline constexpr std::chrono::milliseconds kTurnLinger { 550 };     // 熄灭后只保留灯位
inline constexpr std::chrono::milliseconds kHazardPhase { 400 };    // 双路持续点亮时的闪烁半周期
inline constexpr std::chrono::milliseconds kPowerLinger { 1300 };   // 跨过充放电灯约一秒的灭灯期
inline constexpr std::chrono::milliseconds kClimateConfirmTimeout { 2000 }; // 空调调节等待车辆读回
inline constexpr std::chrono::seconds kWifiConnectTimeout { 35 }; // 发出连接请求后等待平台结果

// 动画时长，单位 ms
inline constexpr float kPressScaleDuration = 160.f;  // 按钮按压缩放
inline constexpr float kModalDuration = 210.f;       // 弹层与设置页水滴展开或收起的单位时长
inline constexpr float kSettleDuration = 460.f;      // 卡片吸附到新布局
inline constexpr float kSlideDuration = 420.f;       // 换位时其他卡片的滑移
inline constexpr float kSnapDurationMin = 220.f;     // 应用分页吸附的最短时长
inline constexpr float kSnapDurationPerPage = 180.f; // 每翻一页增加的吸附时长
inline constexpr float kSnapDurationMax = 460.f;     // 应用分页吸附的最长时长
inline constexpr float kPageDotDuration = 360.f;     // 页码圆点的弹性滑动

} // namespace deepal
