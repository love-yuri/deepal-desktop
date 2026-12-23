// 智驾与巡航状态服务。这些属性的枚举含义待实车验证：这里只保存平台上报的整数，不做解释，
// 界面在含义确认之前不绑定它们。原值日志由 Kotlin 层在回调里记录。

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

};

DriveAssistService &drive_assist();

} // namespace deepal

namespace deepal {

DriveAssistService &drive_assist() {
  return *yuri::injector->get_required_service<DriveAssistService>();
}

} // namespace deepal
