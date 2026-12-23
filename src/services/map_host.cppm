// 导航服务：系统地图窗口的嵌入状态和独立启动入口。
// 嵌入状态由平台上报，经 native_bridge 切到 UI 线程。

module;
#ifdef __ANDROID__
#include <android_native_app_glue.h>
#endif

export module deepal.services.map_host;

import std;
import yuri.core;
import yuri.ui;
import deepal.app.platform;

export namespace deepal {

using yuri::ui::Property;

/** 系统地图窗口桥。launch() 只应由 UI 线程调用。 */
class MapService {
public:
  /** 系统地图是否已嵌入分屏卡片；由平台在实际出画或窗口移除时上报。 */
  Property<bool> embedded { false };

  /**
   * 请求在独立任务中打开导航。
   * @return 找到可启动的导航应用时为 true
   */
  bool launch();

  /** 平台上报系统窗口的可见状态。 */
  void publish_embedded(bool visible) {
    embedded = visible;
  }

};

MapService &map();

} // namespace deepal

namespace deepal {

bool MapService::launch() {
#ifdef __ANDROID__
  return invoke_host("launchMap", "()Z", nullptr);
#else
  return false;
#endif
}

MapService &map() {
  return *yuri::injector->get_required_service<MapService>();
}

} // namespace deepal
