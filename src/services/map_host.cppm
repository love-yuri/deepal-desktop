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

/** 托管高德的设置操作，编号与 Kotlin 的 MapSetting 一致。 */
enum class MapSetting : int {
  PhoneAccount = 1,
  CarAccount = 2,
  Plate = 3,
  Skin = 4,
  Voice = 5,
  Layers = 6,
  PhoneLogout = 7,
  Day = 8,
  Night = 9,
  System = 10,
};

/** 系统地图窗口桥。launch() 只应由 UI 线程调用。 */
class MapService {
public:
  /** 系统地图是否已嵌入分屏卡片；由平台在实际出画或窗口移除时上报。 */
  Property<bool> embedded { false };
  Property<bool> home_visible { false }; // 托管高德首页在前台且没有被其他页面覆盖
  Property<bool> phone_logged_in { false }; // 仅手机高德确认已登录时显示退出入口
  Property<MapSetting> appearance { MapSetting::System }; // 高德实际保存的外观选项
  int point_request = 0;                                  // 点击导航时回传，防止旧卡片启动新地点
  Property<std::string> point_name;         // 本次点选的地点名称
  Property<std::string> point_address;      // 地址缺失时显示点选坐标
  Property<std::string> point_hours;        // 高德提供的营业时间
  Property<std::string> point_category;     // 高德提供的地点分类
  Property<std::string> point_distance;     // 与当前位置的直线距离
  Property<bool> point_routable { false };  // 选点坐标是否有效

  /**
   * 请求高德直接导航到当前选点。
   * @return 宿主是否接收了请求
   */
  [[nodiscard]] bool navigate_to_point() const;

  /**
   * 请求在独立任务中打开导航。
   * @return 找到可启动的导航应用时为 true
   */
  bool launch();

  /**
   * 请求当前托管会话执行高德设置操作。
   * @param setting 目标设置项
   * @return 宿主是否接收了请求，实际结果由高德返回
   */
  [[nodiscard]] bool open_setting(MapSetting setting) const;

  /** 平台上报系统窗口的可见状态。 */
  void publish_embedded(bool visible) {
    embedded = visible;
  }

};

MapService &map();

} // namespace deepal

namespace deepal {

bool MapService::navigate_to_point() const {
#ifdef __ANDROID__
  const jvalue arg { .i = point_request };
  return embedded.get() && home_visible.get() && point_routable.get()
         && invoke_host("navigateToPoint", "(I)Z", &arg);
#else
  return false;
#endif
}

bool MapService::launch() {
#ifdef __ANDROID__
  return invoke_host("launchMap", "()Z", nullptr);
#else
  return false;
#endif
}

bool MapService::open_setting(const MapSetting setting) const {
#ifdef __ANDROID__
  const jvalue arg { .i = static_cast<jint>(setting) };
  return embedded.get() && home_visible.get() && invoke_host("openMapSetting", "(I)Z", &arg);
#else
  return false;
#endif
}

MapService &map() {
  return *yuri::injector->get_required_service<MapService>();
}

} // namespace deepal
