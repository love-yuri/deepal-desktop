// 连接与记录状态：Wi-Fi、蓝牙音频、蜂窝制式与信号、行车记录仪。
// Android 通过系统回调上报，Windows 预览使用模拟数据。

export module deepal.services.connectivity;

import std;
import yuri.core;
import yuri.ui;

export namespace deepal {

using yuri::ui::Property;

/** 顶栏显示所需的连接状态，每项一个 Property。 */
class ConnectivityService {
public:
  Property<bool> wifi { false };         // 已连接 Wi-Fi
  Property<bool> bluetooth { false };    // 已接入蓝牙音频，而不是仅打开了蓝牙开关
  Property<int> generation { 0 };        // 蜂窝网络制式：2–5，0 表示没有可显示的网络
  Property<int> bars { 0 };              // 蜂窝信号格数 0–4
  Property<int> recording { -1 };        // 行车记录仪：1 录制中，0 未录制，-1 未知

  /** 初始化连接状态。 */
  ConnectivityService();

  /** 平台上报一轮连接状态，仅在值变化时通知。 */
  void publish(bool wifi_on, bool bluetooth_on, int network, int signal, int recording_on);
};

ConnectivityService &connectivity();

} // namespace deepal

namespace deepal {

void ConnectivityService::publish(
  const bool wifi_on, const bool bluetooth_on, const int network, const int signal, const int recording_on
) {
  wifi = wifi_on;
  bluetooth = bluetooth_on;
  generation = network;
  bars = signal;
  recording = recording_on;
}

ConnectivityService::ConnectivityService() {
#ifdef _WIN32
  publish(true, true, 5, 4, 1);
#endif
}

ConnectivityService &connectivity() {
  return *yuri::injector->get_required_service<ConnectivityService>();
}

} // namespace deepal
