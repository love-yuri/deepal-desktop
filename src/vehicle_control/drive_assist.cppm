// 智驾与巡航状态服务。九个属性的枚举含义待实车验证：这里只保存平台上报的原始整数，不做解释。
// 另两项由原厂仪表 WarningIcon 解码：当前智驾模式与激活/提醒色调，供顶栏状态显示。
// 原值日志由 Kotlin 层在回调里记录。

export module deepal.vehicle_control.drive_assist;

import std;
import yuri.core;
import yuri.ui;

export namespace deepal {

using yuri::ui::Property;

/** 智驾与巡航属性的原值；-1 表示平台没有上报或该属性不可用。 */
class DriveAssistService {
public:
  Property<int> acc_work_mode { -1 };          // ACC_WORK_MODE
  Property<int> iacc_work_mode { -1 };         // IACC_WORK_MODE
  Property<int> acc_iacchwa_mode { -1 };       // ACC_IACCHWA_MODE
  Property<int> ads_status_info { -1 };        // ADS_STATUS_INFO
  Property<int> drive_assist_feedback { -1 };  // DRIVE_ASSIST_STATUS_FEEDBACK
  Property<int> cruise_indicate { -1 };        // CRUISE_INDICATE
  Property<int> target_cruise_speed { -1 };    // TAR_CRUISE_SPD
  Property<int> ads_auto_drive_state { -1 };   // ADS_AUTODRIVESTATE
  Property<int> ads_nda_status { -1 };         // ADS_NDA_STATUS
  Property<int> smart_mode { -1 };             // 智驾模式：-1 未知，0 未激活，1 ACC，2 IACC，3 NCA
  Property<int> smart_tone { 0 };              // 智驾色调：0 中性，1 激活，2 提醒

  /** 创建服务；Windows 预览使用设计稿状态。 */
  DriveAssistService();
};

DriveAssistService &drive_assist();

} // namespace deepal

namespace deepal {

DriveAssistService::DriveAssistService() {
#ifdef _WIN32
  // 预览沿用设计稿的未激活状态；这些初值不编入车机 APK。
  smart_mode = 0;
  smart_tone = 0;
#endif
}

DriveAssistService &drive_assist() {
  return *yuri::injector->get_required_service<DriveAssistService>();
}

} // namespace deepal
