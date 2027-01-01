// 智驾与巡航状态服务。九个属性的枚举含义待实车验证：这里只保存平台上报的原始整数，不做解释。
// 仪表图标和 IVS 通道分别提供智驾状态、道路限速与巡航设定速度。
// 原值日志由 Kotlin 层在回调里记录。

export module deepal.vehicle_control.drive_assist;

import std;
import yuri.core;
import yuri.ui;

export namespace deepal {

using yuri::ui::Property;

/** 智驾与巡航状态。数值 -1 表示平台没有上报或该属性不可用。 */
class DriveAssistService {
public:
  Property<int> acc_work_mode { -1 };         // ACC_WORK_MODE
  Property<int> iacc_work_mode { -1 };        // IACC_WORK_MODE
  Property<int> acc_iacchwa_mode { -1 };      // ACC_IACCHWA_MODE
  Property<int> ads_status_info { -1 };       // ADS_STATUS_INFO
  Property<int> drive_assist_feedback { -1 }; // DRIVE_ASSIST_STATUS_FEEDBACK
  Property<int> cruise_indicate { -1 };       // CRUISE_INDICATE
  Property<int> target_cruise_speed { -1 };   // TAR_CRUISE_SPD
  Property<int> ads_auto_drive_state { -1 };  // ADS_AUTODRIVESTATE
  Property<int> ads_nda_status { -1 };        // ADS_NDA_STATUS
  Property<int> smart_mode { -1 };            // 智驾模式：-1 未知，0 未激活，1 ACC，2 IACC，3 NCA
  Property<int> smart_tone { 0 };             // 智驾色调：0 中性，1 激活，2 提醒
  Property<int> speed_limit_kph { -1 };       // 仪表道路限速，0 表示原厂明确隐藏数字
  Property<int> cruise_kph { -1 };            // 仪表巡航设定速度，单位 km/h

  /** 初始化辅助驾驶状态，Windows 预览默认未激活。 */
  DriveAssistService();
};

DriveAssistService &drive_assist();

} // namespace deepal

namespace deepal {

DriveAssistService::DriveAssistService() {
#ifdef _WIN32
  smart_mode = 0;
  smart_tone = 0;
#endif
}

DriveAssistService &drive_assist() {
  return *yuri::injector->get_required_service<DriveAssistService>();
}

} // namespace deepal
