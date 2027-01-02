export module deepal.views.map_settings;

import std;
import yuri.ui;
import deepal.app.shell_state;
import deepal.controls;
import deepal.services.appearance;
import deepal.services.map_host;

using namespace yuri::ui;
using layout::Alignment;
using layout::Insets;

export namespace deepal {

constexpr float kMapSettingsWidth = 960.f; // 高德设置面板宽度，与三屏中间卡片对齐
constexpr float kMapLogoutWidth = 840.f;   // 手机高德退出确认面板宽度

/**
 * 创建地图首页右上角的齿轮，供预览和托管地图共用。
 * @return 带触摸反馈的设置入口
 */
dsl::ButtonNode map_settings_button();

/**
 * 创建高德账号与地图偏好两组入口。
 * @return 控制面板的正文
 */
dsl::Create map_settings_panel();

/**
 * 展示高德底图点选的地点。
 * @return 按内容宽度居中的地点卡片
 */
dsl::Create map_point_panel();

/**
 * 创建手机高德退出确认页，与设置列表共用一个弹层。
 * @return 带取消和退出按钮的面板正文
 */
dsl::Create map_logout_panel();

} // namespace deepal

namespace deepal {

constexpr auto kLogoutText = 0xffa61e33u;     // 日间退出操作文字
constexpr auto kLogoutTextDark = 0xffff9aaau; // 夜间退出操作文字
constexpr float kActionGap = 20.f;            // 确认页两个操作之间的留白
constexpr float kActionWidth =
  (kMapLogoutWidth - 96.f - kActionGap) / 2; // 等分扣除左右内边距后的可用宽度

/**
 * 点击后交给高德处理登录状态、车辆数据和偏好，不在桌面复制一份状态。
 * @param setting 对应的高德设置
 * @param symbol 左侧图标
 * @param title 操作名称
 * @param detail 右侧功能说明
 * @return 整行可点按的设置入口
 */
dsl::ButtonNode map_setting_row(
  const MapSetting setting,
  const std::string_view symbol,
  const std::string_view title,
  const std::string_view detail
) {
  return tap(
           [setting, title] {
             shell().request(ShellAction::Dismiss);
             if (!map().open_setting(setting)) {
               shell().notify(std::format("{}暂不可用", title));
             }
           },
           dsl::HBox(24).padding(Insets(28, 0))(
             icon(symbol, 44, style::kLink, style::kLinkDark).vcenter().flex(0),
             label(title, style::kBody).content_align(Alignment::CenterLeft).flex(1),
             label(detail, style::kCaption, style::kSecondary, style::kSecondaryDark).flex(0),
             icon("right", 30, style::kSecondary, style::kSecondaryDark).vcenter().flex(0)
           ),
           28.f
  )
    .height(108)
    .flex(0);
}

/**
 * 分开账号资料和退出操作，点击资料不会触发退出。
 * @return 仅在手机高德已登录时显示的账号行
 */
dsl::Create signed_in_row() {
  return dsl::HBox()
    .height(108)
    .flex(0)
    .visible(map().phone_logged_in)(
      map_setting_row(MapSetting::PhoneAccount, "handset", "手机高德账号", "已登录").flex(1),
      dsl::Border().fixed_size(2, 48).vcenter().background(style::rule()).flex(0),
      tap(
        [] {
          shell().open(Sheet::MapLogout);
        },
        label("退出登录", 30, kLogoutText, kLogoutTextDark, true),
        28.f
      )
        .fixed_size(204, 108)
        .flex(0)
    )
    .take();
}

/**
 * 从行标题起绘制组内分隔线。
 * @return 不占用按钮热区的细线
 */
dsl::Create map_setting_rule() {
  return dsl::Border()
    .background(style::rule())
    .height(2)
    .flex(0)
    .margin(Insets(96, 0, 28, 0))
    .take();
}

dsl::ButtonNode map_settings_button() {
  return tap(
           [] {
             shell().open(Sheet::MapSettings);
           },
           icon("mapGear", 56).center(),
           44.f
  )
    .fixed_size(style::kHit, style::kHit)
    .align(Alignment::TopRight)
    .margin(Insets(0, 16, 16, 0));
}

/**
 * 选中状态以高德写入后的回读为准。
 * @param setting 高德原生外观选项
 * @param title 按钮名称
 * @return 带选中标识的日夜模式按钮
 */
dsl::ButtonNode map_mode_button(const MapSetting setting, const std::string_view title) {
  const auto selected = map().appearance == setting;
  return tap(
           [setting] {
             shell().request(ShellAction::Dismiss);
             if (!map().open_setting(setting)) {
               shell().notify("高德外观设置暂不可用");
             }
           },
           dsl::Layers()(
             dsl::Border().radius(44).background(style::surface()).visible(selected),
             dsl::HBox(10).center()(
               dsl::Border()
                 .radius(8)
                 .fixed_size(16, 16)
                 .vcenter()
                 .background(tone(style::kLink, style::kLinkDark))
                 .visible(selected),
               label(title, 28, style::kInk, style::kInkDark, true).vcenter()
             )
           ),
           44.f
  )
    .height(88)
    .flex(1);
}

dsl::Create map_settings_panel() {
  return dsl::VBox(22)
    .visible(shell().sheet == Sheet::MapSettings)(
      dsl::Border()
        .radius(28)
        .background(style::fill())
        .padding(Insets(28, 12, 12, 12))(dsl::HBox(24).height(88)(
          icon("sun", 44, style::kLink, style::kLinkDark).vcenter().flex(0),
          label("地图外观", style::kBody).content_align(Alignment::CenterLeft).flex(1),
          dsl::HBox(4).width(552).flex(0)(
            map_mode_button(MapSetting::Day, "日间"),
            map_mode_button(MapSetting::Night, "夜间"),
            map_mode_button(MapSetting::System, "跟随系统")
          )
        )),
      dsl::Border().radius(28).background(style::fill())(dsl::VBox()(
        map_setting_row(MapSetting::PhoneAccount, "handset", "手机高德地图登录", "收藏与历史记录")
          .visible(!map().phone_logged_in),
        signed_in_row(),
        map_setting_rule(),
        map_setting_row(MapSetting::CarAccount, "headUnit", "车机高德登录", "接收手机发送的地点")
      )),
      dsl::Border().radius(28).background(style::fill())(dsl::VBox()(
        map_setting_row(MapSetting::Plate, "plate", "车牌设置", "添加或管理车辆"),
        map_setting_rule(),
        map_setting_row(MapSetting::Skin, "shirt", "皮肤设置", "地图主题与车标"),
        map_setting_rule(),
        map_setting_row(MapSetting::Voice, "waveform", "语音设置", "导航语音包"),
        map_setting_rule(),
        map_setting_row(MapSetting::Layers, "mapLayers", "地图设置", "地图模式与显示内容")
      ))
    )
    .take();
}

dsl::Create map_point_panel() {
  const auto &place = map();
  const auto dark =
    combine(place.appearance, appearance().dark, [](const MapSetting mode, const bool system) {
      return mode == MapSetting::Night || (mode == MapSetting::System && system);
    });
  const auto color = [&dark](const auto day, const auto night) {
    return dark.map([day, night](const bool value) {
      return value ? night : day;
    });
  };
  const auto ink = color(style::kInk, style::kInkDark);
  const auto secondary = color(style::kSecondary, style::kSecondaryDark);
  const auto action = color(0xffffffffu, style::kInk);
  const auto hours = place.point_hours.map([](const std::string &text) {
    return "营业时间  " + text;
  });
  const auto navigate = [] {
    if (map().navigate_to_point()) {
      shell().request(ShellAction::Dismiss);
    } else {
      shell().notify("该地点暂时无法导航");
    }
  };
  return dsl::Border()
    .visible(shell().sheet == Sheet::MapPoint)
    .center()
    .min_width(620)
    .max_width(860)
    .radius(style::kSheetRadius)
    .padding(Insets(40, 22, 40, 38))
    .border(0x446e829e, 2)
    .background(color(0xfaffffffu, 0xf525282eu))(dsl::VBox(14)(
      dsl::HBox(18).height(88).flex(0)(
        label_colored(place.point_name, 40, ink, true).content_align(Alignment::CenterLeft).flex(1),
        tap(
          [] {
            shell().request(ShellAction::Dismiss);
          },
          dsl::Image()
            .source(ink.map([](const auto tint) {
              return image("icons/close", tint);
            }))
            .fixed_size(38, 38)
            .center(),
          44.f
        )
          .fixed_size(style::kHit, style::kHit)
          .flex(0)
          .margin(Insets(0, 0, -20, 0))
      ),
      dsl::Border()
        .radius(12)
        .height(48)
        .flex(0)
        .padding(14, 0)
        .align(Alignment::CenterLeft)
        .max_width(480)
        .background(color(0xffe4efffu, 0xff293e5cu))
        .visible(place.point_category.map([](const std::string &text) {
          return !text.empty();
        }))(label_colored(place.point_category, 26, color(style::kLink, style::kLinkDark), true)),
      label_colored(place.point_address, 32, ink)
        .height(52)
        .flex(0)
        .content_align(Alignment::CenterLeft),
      label_colored(hours, 28, secondary).height(46).flex(0).content_align(Alignment::CenterLeft),
      dsl::HBox(20).height(98).flex(0).margin(Insets(0, 18, 0, 0))(
        dsl::VBox(4).vcenter().flex(1)(
          label_colored("直线距离", 24, secondary).height(36).content_align(Alignment::CenterLeft),
          label_colored(place.point_distance, 32, ink, true)
            .height(46)
            .content_align(Alignment::CenterLeft)
        ),
        tap(
          navigate,
          dsl::Border().radius(49).background(color(style::kPrimary, 0xfff4f7ffu))(
            dsl::HBox(14).center()(
              dsl::Image()
                .source(action.map([](const auto tint) {
                  return image("icons/locate", tint);
                }))
                .fixed_size(38, 38)
                .vcenter()
                .visible(place.point_routable),
              label_colored(
                place.point_routable.map([](const bool valid) {
                  return std::string(valid ? "开始导航" : "导航不可用");
                }),
                32,
                action,
                true
              )
                .vcenter()
            )
          ),
          49.f
        )
          .width(320)
          .flex(0)
          .enabled(place.point_routable)
      )
    ))
    .take();
}

dsl::Create map_logout_panel() {
  const auto line = [](const std::string_view text) {
    return label(text, 28, style::kSecondary, style::kSecondaryDark)
      .height(44)
      .content_align(Alignment::CenterLeft);
  };
  return dsl::VBox(28)
    .visible(shell().sheet == Sheet::MapLogout)(
      dsl::VBox()(
        line("再次查看部分地点详情时，可能需要重新登录。"), line("车机高德账号不受影响。")
      ),
      dsl::HBox(kActionGap)
        .height(96)
        .flex(0)(
          tap(
            [] {
              shell().open(Sheet::MapSettings);
            },
            dsl::Border().radius(28).background(style::fill())(
              label("取消", style::kBody, style::kInk, style::kInkDark, true)
            ),
            28.f
          )
            .width(kActionWidth)
            .flex(0),
          tap(
            [] {
              shell().request(ShellAction::Dismiss);
              if (!map().open_setting(MapSetting::PhoneLogout)) {
                shell().notify("退出登录暂不可用");
              }
            },
            dsl::Border().radius(28).background(style::fill())(
              label("退出登录", style::kBody, kLogoutText, kLogoutTextDark, true)
            ),
            28.f
          )
            .width(kActionWidth)
            .flex(0)
        )
    )
    .take();
}

} // namespace deepal
