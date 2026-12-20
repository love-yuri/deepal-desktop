export module deepal.climate_panel;

import std;
import yuri.core;
import yuri.platform;
import yuri.ui;
import yuri.graphics;
import deepal.controls;
import deepal.bar_state;
import deepal.vehicle_data;
import deepal.climate;
import deepal.app_host;

using namespace yuri::ui;
using layout::Alignment;

export namespace deepal {
dsl::Create climate_status();
dsl::Create climate_panel();
}

namespace deepal {

using ClimateField = int ClimateData::*;

/** 调温、调风都只请求一步。是否可写和值均取自同一轮车机采样。 */
dsl::Create climate_step(std::string_view key, ClimateField field, int delta) {
  const auto enabled = bar_state().climate.map([field](const ClimateData &v) { return v.can_change(field); });
  const bool warmer = field != &ClimateData::fan && delta > 0;
  const auto day = warmer ? 0xffb23136u : style::kLink;
  const auto night = warmer ? 0xffffa49du : style::kLinkDark;
  const auto opacity = bar_state().climate.map([field](const ClimateData &v) { return v.can_change(field) ? 1.f : .35f; });
  const std::string_view symbol = delta < 0 ? "minus" : "plus";
  auto glyph = icon(symbol, 46, day, night).center().opacity(opacity).take();
  auto body = dsl::Border().radius(50).background(tone(0x1a516b8f, 0x1ebec8de))(std::move(glyph));
  return tap([key, delta] { bar_state().control(key, delta); }, std::move(body), 50)
    .fixed_size(100, 100).enabled(enabled).take();
}

dsl::Create temperature_zone(std::string_view key, std::string_view zone, ClimateField field) {
  const auto &state = bar_state().climate;
  const auto caption = state.map([zone, field](const ClimateData &v) {
    if (v.*field < 0) return std::format("{} · 不可用", zone);
    return v.can_change(field) ? std::string(zone) : std::format("{} · 只读", zone);
  });
  const auto degrees = state.map([field](const ClimateData &v) { return temperature(v.*field); });
  return dsl::VBox(18).width(410).vcenter()(
    label(caption, style::kBody, style::kSecondary, style::kSecondaryDark).height(50),
    label(degrees, 112).font(desktop_font(112, false, true)).height(142),
    dsl::HBox(48).fixed_size(248, 100).hcenter()(
      climate_step(key, field, -1), climate_step(key, field, 1)
    )
  ).take();
}

/** 仅表示风机工作强度。没有风向或出风温度读数，不提供拖动风向或冷热判断。 */
dsl::Create cabin_view() {
  const auto intensity = bar_state().climate.map([](const ClimateData &v) {
    if (v.power != 1 || v.fan <= 0) return 0.f;
    return .48f + .065f * std::min(8, v.fan);
  });
  return dsl::Layers().fixed_size(1100, 440)(
    dsl::Image().source(image("cabin")),
    dsl::Image().source(image("airflow")).opacity(intensity)
  ).take();
}

dsl::Create fan_control() {
  const auto &state = bar_state().climate;
  const auto value = state.map([](const ClimateData &v) {
    if (v.fan < 0) return std::string("风量不可用");
    return std::format("风量  {} 档{}", v.fan, v.can_change(&ClimateData::fan) ? "" : " · 只读");
  });
  // L06 有八档。未知或其他车机上超出刻度的读数仅显示文字。
  std::vector<dsl::Create> bars;
  for (int i = 1; i <= 8; ++i) {
    const auto color = combine(state, desktop().dark, [i](const ClimateData &v, bool dark) {
      if (i <= v.fan) return dark ? style::kLinkDark : style::kPrimary;
      return dark ? 0x44dceaffu : 0x301c3047u;
    });
    bars.push_back(dsl::Border().background(color).radius(6).fixed_size(24, 12.f + i * 5.f)
      .valignment(layout::VerticalAlignment::Bottom).take());
  }
  return dsl::HBox(32).hcenter().height(100)(
    climate_step("fan", &ClimateData::fan, -1),
    dsl::HBox(16).flex(0)(
      icon("fan", 50, style::kInk, style::kInkDark).vcenter(),
      label(value, style::kBody).flex(0)
    ),
    dsl::HBox(12).fixed_size(276, 52).vcenter()
      .visible(state.map([](const ClimateData &v) { return v.fan >= 0 && v.fan <= 8; }))(std::move(bars)),
    climate_step("fan", &ClimateData::fan, 1)
  ).take();
}

dsl::Create climate_switch(std::string_view key, std::string_view name, std::string_view symbol, ClimateField field) {
  const auto &state = bar_state().climate;
  const auto text = state.map([field](const ClimateData &v) {
    const int value = v.*field;
    if (value < 0) return std::string("不可用");
    const char *status = field == &ClimateData::recirc
      ? (value == 2 ? "自动" : value == 1 ? "内循环" : "外循环")
      : (value == 1 ? "已开启" : "已关闭");
    return v.can_change(field) ? std::string(status) : std::format("{} · 只读", status);
  });
  const auto enabled = state.map([field](const ClimateData &v) { return v.can_change(field); });
  const auto background = combine(state, desktop().dark, [field](const ClimateData &v, bool dark) {
    if (!v.can_change(field)) return 0u;
    if (v.*field == 1) return style::kPrimary;
    return dark ? 0x1ebec8deu : 0x1a516b8fu;
  });
  const auto ink = combine(state, desktop().dark, [field](const ClimateData &v, bool dark) {
    if (!v.can_change(field)) return dark ? style::kSecondaryDark : style::kSecondary;
    if (v.*field == 1) return 0xffffffffu;
    return dark ? style::kInkDark : style::kInk;
  });
  const auto glyph = ink.map([symbol](yuri::graphics::Color color) {
    return image(std::format("icons/{}", symbol), color);
  });
  return tap([key] { bar_state().control(key); },
    dsl::Border().radius(32).background(background)(
      dsl::HBox(24).center()(
        dsl::Image().source(glyph).fixed_size(60, 60).vcenter(),
        dsl::VBox(2).center()(
          label_colored(name, style::kBody, ink, true).height(48).content_align(Alignment::CenterLeft),
          label_colored(text, style::kCaption, ink).height(44).content_align(Alignment::CenterLeft)
        )
      )
    )).enabled(enabled).take();
}

} // namespace deepal

namespace deepal {

/** 控制页只保留不可用原因或车外温度。 */
dsl::Create climate_status() {
  const auto message = combine(bar_state().climate, desktop().vehicle, [](const ClimateData &v, const VehicleData &car) {
    if (v.writable == 0)
      return v.diagnostic.empty() ? std::string("正在读取空调状态") : v.diagnostic;
    return car.outside ? std::format("车外  {}°C", *car.outside) : std::string();
  });
  return label(message, style::kCaption, style::kSecondary, style::kSecondaryDark)
    .width(1200).margin(layout::Insets(0, 0, 32, 0)).content_align(Alignment::CenterRight)
    .visible(bar_state().sheet == Sheet::Climate).take();
}

dsl::Create climate_panel() {
  return dsl::VBox(24).visible(bar_state().sheet == Sheet::Climate)(
    dsl::HBox().height(440)(
      temperature_zone("driver", "主驾", &ClimateData::driver),
      cabin_view(),
      temperature_zone("passenger", "副驾", &ClimateData::passenger)
    ),
    fan_control(),
    dsl::Grid(5).spacing(20).height(144)(
      climate_switch("power", "空调电源", "power", &ClimateData::power),
      climate_switch("ac", "A/C", "snowflake", &ClimateData::ac),
      climate_switch("recirc", "空气循环", "recirc", &ClimateData::recirc),
      climate_switch("front", "前挡除霜", "defrost", &ClimateData::front),
      climate_switch("rear", "后窗除霜", "rearDefrost", &ClimateData::rear)
    )
  ).take();
}

} // namespace deepal
