// 座椅服务。座椅的加热和通风状态目前没有可读的属性，设置交给原厂空调页面处理，
// 桌面不猜测座椅状态。

module;
#ifdef __ANDROID__
#include <jni.h>
#endif

export module deepal.vehicle_control.seat;

import std;
import yuri.core;
import deepal.app.platform;

export namespace deepal {


class SeatService {
public:
  /**
   * 打开原厂空调页面里的座椅设置。
   * @return 已交给原厂页面时为真；设备上没有该页面时为假
   */
  bool open_settings();

};

SeatService &seat();

} // namespace deepal

namespace deepal {

bool SeatService::open_settings() {
#ifdef __ANDROID__
  return invoke_host("openClimateSettings", "()Z", nullptr);
#else
  return false;
#endif
}

SeatService &seat() {
  return *yuri::injector->get_required_service<SeatService>();
}

} // namespace deepal
