export module deepal.sheets;

import std;
import yuri.ui;
import deepal.controls;
import deepal.bar_state;
import deepal.vehicle_data;
import deepal.climate;

using namespace yuri::ui;
using layout::Alignment;

export namespace deepal {

/** 常驻栏共用的模态面板。数据只取自平台快照，控制和状态显示相互独立。 */
class ControlSheets final : public Widget {
public:
  explicit ControlSheets(Widget *parent);

private:
  dsl::Create apps();
  dsl::Create climate();
  dsl::Create diagnostics();
};

} // namespace deepal

namespace deepal {

ControlSheets::ControlSheets(Widget *parent) : Widget(parent) {
  const auto &sheet = bar_state().sheet;
  const auto title = sheet.map([](const Sheet current) {
    constexpr std::string_view kNames[] = {"通知", "驾驶员资料", "空调控制", "媒体音量", "蓝牙电话", "全部应用", "车辆调试"};
    return std::string(kNames[static_cast<int>(current)]);
  });
  const auto message = [](const Sheet current, const std::string_view text) {
    return label(text, 30).height(60).content_align(Alignment::CenterLeft).visible(bar_state().sheet == current);
  };
  const auto width = sheet.map([](const Sheet current) {
    if (current == Sheet::Debug || current == Sheet::Climate) return 1380.f;
    return 740.f;
  });
  dsl::Layers()(
    dsl::Border().width(width).center().radius(style::kSheetRadius).padding(48, 36).background(style::surface())(
      dsl::VBox(22)(
        dsl::HBox().height(88)(
          label(title, style::kTitle, style::kInk, style::kInkDark, true).content_align(Alignment::CenterLeft),
          close_button([] { desktop().command("@dismiss"); })
        ),
        message(Sheet::Notifications, "通知服务尚未接入"),
        message(Sheet::Profile, "驾驶员资料尚未接入"),
        message(Sheet::Phone, "蓝牙电话尚未连接"),
        message(Sheet::Volume, "请使用车机音量键调节媒体音量"),
        diagnostics(), climate(), apps()
      )
    )
  ).mount(this);
}

/** 诊断面板与车辆卡片使用同一份采样结果。 */
dsl::Create ControlSheets::diagnostics() {
  const auto item = [](const std::string_view name, auto read) {
    return dsl::VBox(6).center()(
      label(name, style::kCaption, style::kSecondary, style::kSecondaryDark).height(38),
      label(desktop().vehicle.map(read), 38, style::kInk, style::kInkDark, true).height(58)
    );
  };
  const auto info = desktop().vehicle.map([](const VehicleData &v) {
    return "车况    " + (v.diagnostic.empty() ? std::string("等待车机服务") : v.diagnostic);
  });
  return dsl::VBox(16).visible(bar_state().sheet == Sheet::Debug)(
    dsl::Grid(5).spacing(16).height(112)(
      item("动力电池", [](const VehicleData &v) { return v.battery < 0 ? "--" : std::format("{}%", v.battery); }),
      item("剩余续航", [](const VehicleData &v) { return v.range_km < 0 ? "--" : std::format("{} km", v.range_km); }),
      item("挡位", [](const VehicleData &v) { return v.gear.empty() ? std::string("--") : v.gear; }),
      item("车外温度", [](const VehicleData &v) { return v.outside ? std::format("{}°C", *v.outside) : "--"; }),
      item("门锁 / 大灯", [](const VehicleData &v) {
        return std::format("{} / {}", v.locked < 0 ? "--" : v.locked ? "锁" : "解锁", v.lamps < 0 ? "--" : v.lamps ? "开" : "关");
      })
    ),
    label(info, style::kCaption, style::kSecondary, style::kSecondaryDark).height(46).content_align(Alignment::CenterLeft),
    dsl::Border().height(2).background(style::rule()),
    label("空调控制", 34, style::kInk, style::kInkDark, true).height(56).content_align(Alignment::CenterLeft)
  ).take();
}

/** 两个入口复用读回值与指令通道，不在本地切换状态。 */
dsl::Create ControlSheets::climate() {
  const auto &state = bar_state().climate;
  const auto stepper = [&](std::string_view key, std::string_view name, int ClimateData::*field) {
    const auto text = state.map([field](const ClimateData &data) {
      const auto value = data.*field;
      if (value < 0) return std::string("--");
      return field == &ClimateData::fan ? std::format("{} 档", value) : temperature(value);
    });
    const auto available = state.map([field](const ClimateData &data) { return data.*field >= 0; });
    const auto step = [key, &available](int direction) {
      return tap([key, direction] { bar_state().control(key, direction); },
        dsl::Border().fixed_size(76, 76).radius(38).center().background(style::surface())(
          icon(direction < 0 ? "minus" : "plus", 38, style::kLink, style::kLinkDark).center()
            .opacity(available.map([](bool ok) { return ok ? 1.f : .5f; }))), 47.f).fixed_size(94, 94).enabled(available);
    };
    return dsl::Border().padding(12)(
      dsl::VBox().center()(
        label(name, 26, style::kSecondary, style::kSecondaryDark).height(42),
        dsl::HBox(8).height(94)(step(-1), label(text, 38).font(desktop_font(38, true, false)).width(164), step(1))
      )
    );
  };
  const auto toggle = [&](std::string_view key, std::string_view name, int ClimateData::*field) {
    const auto text = state.map([field, name](const ClimateData &data) {
      if (data.*field < 0) return std::string(name);
      return std::format("{}   {}", name, data.*field ? "开" : "关");
    });
    const auto background = combine(state, desktop().dark, [field](const ClimateData &data, bool dark) {
      return data.*field == 1 ? style::kPrimary : dark ? 0x1ebec8deu : 0x1a516b8fu;
    });
    const auto ink = combine(state, desktop().dark, [field](const ClimateData &data, bool dark) {
      if (data.*field < 0) return dark ? style::kSecondaryDark : style::kSecondary;
      return data.*field == 1 ? 0xffffffffu : dark ? style::kInkDark : style::kInk;
    });
    return tap([key] { bar_state().control(key); }, dsl::Border().radius(50).background(background)(label(text, 28).color(ink)), 50.f)
      .enabled(state.map([field](const ClimateData &data) { return data.*field >= 0; }));
  };
  const auto info = state.map([](const ClimateData &v) {
    return "空调    " + (v.diagnostic.empty() ? std::string("等待读取车辆状态") : v.diagnostic);
  });
  const auto active = bar_state().sheet.map([](const Sheet s) { return s == Sheet::Climate || s == Sheet::Debug; });
  return dsl::VBox(20).visible(active)(
    dsl::Border().radius(32).background(style::fill()).height(184)(dsl::Grid(3).spacing(16)(
      stepper("driver", "主驾温度", &ClimateData::driver), stepper("fan", "风量", &ClimateData::fan),
      stepper("passenger", "副驾温度", &ClimateData::passenger)
    )),
    dsl::Grid(5).spacing(14).height(100)(
      toggle("power", "电源", &ClimateData::power), toggle("ac", "A/C", &ClimateData::ac),
      toggle("recirc", "内循环", &ClimateData::recirc), toggle("front", "前挡除霜", &ClimateData::front),
      toggle("rear", "后窗除霜", &ClimateData::rear)
    ),
    label(info, style::kCaption, style::kSecondary, style::kSecondaryDark).height(52).content_align(Alignment::CenterLeft)
  ).take();
}

dsl::Create ControlSheets::apps() {
  const auto row = [](const std::string_view text, std::function<void()> action) {
    return tap(std::move(action), dsl::Border().radius(24).background(tone(0x1a516b8f, 0x1ebec8de))(label(text, 30))).height(88);
  };
  const auto command = [](const std::string_view key) {
    return [key] { bar_state().close(); desktop().command(std::string(key)); };
  };
  return dsl::VBox(14).visible(bar_state().sheet == Sheet::Apps)(
    row("车辆控制", command("@vehicle")), row("打开导航", command("@map")), row("播放队列", command("@music")),
    row("蓝牙电话", [] { bar_state().open(Sheet::Phone); }), row("双区空调", [] { bar_state().open(Sheet::Climate); })
  ).take();
}

} // namespace deepal
