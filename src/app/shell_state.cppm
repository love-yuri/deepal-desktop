// 桌面壳层状态：控制面板开关、性能浮窗、轻提示，以及跨面板的动作请求。
// 只保存界面自身的状态；车辆、空调等数据在 vehicle_control 的服务里。

export module deepal.app.shell_state;

import std;
import yuri.core;
import yuri.ui;
import deepal.constants.timing;
import deepal.app.scheduler;
import deepal.services.apps;
import deepal.services.wifi;

export namespace deepal {

using yuri::Signal;
using yuri::ui::Property;

/** 控制面板（弹层）的内容。 */
enum class Sheet {
  Notifications,
  Profile,
  Climate,
  Volume,
  Phone,
  Apps,
  Wifi,
  MapSettings,
  MapLogout,
  Energy,
  MapPoint
};

/** 跨面板动作。面板只发出请求，由主窗决定如何执行。 */
enum class ShellAction {
  Dismiss,        // 关闭最上层的弹层或浮窗
  ExitDesktop,    // 结束本次桌面任务
  Home,           // 退出应用卡片，回到此前的布局
  ShowVehicle,    // 车辆信息全屏
  OpenMap,        // 独立打开导航
  OpenMusic,      // 打开音乐：车机打开音乐应用，桌面预览显示播放队列
  LaunchMusicApp, // 直接打开系统音乐应用；没有可打开的应用时显示全部应用
  MediaAccess,    // 打开通知使用权设置
  OpenSeats,      // 打开原厂座椅设置
};

/** 桌面壳层状态。所有属性在 UI 线程读写。 */
class ShellState {
public:
  Property<Sheet> sheet { Sheet::Notifications }; // 控制面板当前内容
  Property<bool> modal { false };                 // 控制面板是否打开
  Property<bool> settings { false };              // 设置页是否打开
  Property<bool> performance { false };           // 性能浮窗是否显示
  Property<std::string> toast;                    // 轻提示文字，空串时不显示

  /** 跨面板动作请求，UI 线程发射。 */
  Signal<ShellAction> actions;
  /** 请求把应用放到分屏卡片，UI 线程发射。 */
  Signal<const AppEntry &> open_app;

  /** 打开或替换控制面板。 */
  void open(Sheet target);

  /** 请求一个跨面板动作。 */
  void request(ShellAction action) {
    actions.emit(action);
  }

  /** 显示轻提示；新提示替换旧的并重新计时。 */
  void notify(std::string message);

private:
  Scheduler::Handle toast_timer_; // 当前轻提示的关闭任务
};

ShellState &shell();

} // namespace deepal

namespace deepal {

void ShellState::open(const Sheet target) {
  // 打开 Wi-Fi 面板的同时刷新一次扫描和当前连接。
  if (target == Sheet::Wifi) {
    wifi().refresh();
  }
  sheet = target;
  modal = true;
}

void ShellState::notify(std::string message) {
  toast = std::move(message);
  toast_timer_ = scheduler().after(kToastDuration, [clear = toast.setter()] {
    clear(std::string());
  });
}

ShellState &shell() {
  return *yuri::injector->get_required_service<ShellState>();
}

} // namespace deepal
