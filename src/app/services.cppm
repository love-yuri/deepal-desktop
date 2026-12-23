// 组合根：按依赖顺序直接构造并登记全部单例服务。
// 服务的初始化在各自构造函数里完成、清理在析构函数里完成；服务对象归注入容器所有，退出时随容器自动析构。
// 直接 new 让构造顺序显式可见，之前的服务先登记，后续服务构造时即可通过注入取得。

export module deepal.app.services;

import yuri.core;
import deepal.app.shell_state;
import deepal.services.appearance;
import deepal.services.apps;
import deepal.services.connectivity;
import deepal.services.map_host;
import deepal.services.media;
import deepal.services.settings;
import deepal.services.wifi;
import deepal.vehicle_control.drive_assist;
import deepal.vehicle_control.hvac;
import deepal.vehicle_control.seat;
import deepal.vehicle_control.vehicle_state;
#ifdef __ANDROID__
import deepal.app.platform;
#endif

export namespace deepal {

/** 按依赖顺序构造全部服务并登记到注入容器。 */
void register_services();

} // namespace deepal

namespace deepal {

void register_services() {
  // 顺序即依赖顺序；每个服务构造时完成自己的初始化并登记，析构时取消自己的定时任务与订阅。
  yuri::injector->add_singleton<AppearanceService>(new AppearanceService());
  yuri::injector->add_singleton<ConnectivityService>(new ConnectivityService());
  yuri::injector->add_singleton<VehicleStateService>(new VehicleStateService());
  yuri::injector->add_singleton<DriveAssistService>(new DriveAssistService());
  yuri::injector->add_singleton<HvacService>(new HvacService());
  yuri::injector->add_singleton<SeatService>(new SeatService());
  yuri::injector->add_singleton<MediaService>(new MediaService());
  yuri::injector->add_singleton<WifiService>(new WifiService());
  yuri::injector->add_singleton<AppService>(new AppService());
  yuri::injector->add_singleton<MapService>(new MapService());
  yuri::injector->add_singleton<SettingsService>(new SettingsService());
  yuri::injector->add_singleton<ShellState>(new ShellState());
#ifdef __ANDROID__
  // 服务全部构造完成后通知平台：Kotlin 各服务重发当前状态，补上启动竞态期间丢掉的上报。
  invoke_host("onNativeReady", "()Z", nullptr);
#endif
}

} // namespace deepal
