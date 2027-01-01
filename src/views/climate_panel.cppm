// 双区空调面板。每项读数、可调状态和说明文字都逐项绑定空调服务；
// 点按只请求一步，界面先显示预测值，车辆读回后由服务确认或回退。

export module deepal.views.climate_panel;

import std;
import yuri.core;
import yuri.ui;
import yuri.graphics;
import deepal.controls;
import deepal.app.shell_state;
import deepal.services.appearance;
import deepal.vehicle_control.hvac;
import deepal.vehicle_control.vehicle_state;

using namespace yuri::ui;
using layout::Alignment;

export namespace deepal {
dsl::Create climate_status();
dsl::Create climate_panel();
}

namespace deepal {

using yuri::graphics::Color;

/** 调温、调风都只请求一步。是否可调和显示值均来自空调服务。 */
dsl::Create climate_step(std::string_view key, HvacField field, int delta) {
  auto &state = hvac();
  const auto enabled = state.adjustable(field);
  const bool warmer = field != HvacField::Fan && delta > 0;
  const auto day = warmer ? 0xffb23136u : style::kLink;
  const auto night = warmer ? 0xffffa49du : style::kLinkDark;
  const auto opacity = state.adjustable(field).map([](const bool can) {
    return can ? 1.f : .35f;
  });
  const std::string_view symbol = delta < 0 ? "minus" : "plus";
  auto glyph = icon(symbol, 46, day, night).center().opacity(opacity).take();
  auto body = dsl::Border().radius(50).background(tone(0x1a516b8f, 0x1ebec8de))(std::move(glyph));
  return tap([key, delta] { hvac().adjust(key, delta); }, std::move(body), 50)
    .fixed_size(100, 100).enabled(enabled).take();
}

dsl::Create temperature_zone(std::string_view key, std::string_view zone, HvacField field) {
  auto &state = hvac();
  const auto caption = combine(state.value(field), state.adjustable(field), [zone](const int value, const bool can) {
    if (value < 0) {
      return std::format("{} · 不可用", zone);
    }
    return can ? std::string(zone) : std::format("{} · 只读", zone);
  });
  const auto degrees = state.value(field).map([](const int half) {
    return temperature(half);
  });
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
  const auto intensity = combine(hvac().power, hvac().fan, [](const int power, const int fan) {
    if (power != 1 || fan <= 0) {
      return 0.f;
    }
    return .48f + .065f * std::min(8, fan);
  });
  const auto airflow = intensity.map([](const float opacity) {
    return opacity > 0.f ? image("airflow") : yuri::graphics::ImagePtr {};
  });
  return dsl::Layers()
    .fixed_size(1100, 440)(
      dsl::Image().source(image("cabin")), dsl::Image().source(airflow).opacity(intensity)
    )
    .take();
}

dsl::Create fan_control() {
  auto &state = hvac();
  const auto value = combine(state.fan, state.adjustable(HvacField::Fan), [](const int fan, const bool can) {
    if (fan < 0) {
      return std::string("风量不可用");
    }
    return std::format("风量  {} 档{}", fan, can ? "" : " · 只读");
  });
  // L06 有八档。未知或其他车机上超出刻度的读数仅显示文字。
  std::vector<dsl::Create> bars;
  for (int i = 1; i <= 8; ++i) {
    const auto color = combine(state.fan, appearance().dark, [i](const int fan, const bool dark) {
      if (i <= fan) {
        return dark ? style::kLinkDark : style::kPrimary;
      }
      return dark ? Color(0x44dceaffu) : Color(0x301c3047u);
    });
    bars.push_back(dsl::Border().background(color).radius(6).fixed_size(24, 12.f + i * 5.f)
      .valignment(layout::VerticalAlignment::Bottom).take());
  }
  return dsl::HBox(32).hcenter().height(100)(
    climate_step("fan", HvacField::Fan, -1),
    dsl::HBox(16).flex(0)(
      icon("fan", 50, style::kInk, style::kInkDark).vcenter(),
      label(value, style::kBody).flex(0)
    ),
    dsl::HBox(12).fixed_size(276, 52).vcenter()
      .visible(state.fan.map([](const int fan) { return fan >= 0 && fan <= 8; }))(std::move(bars)),
    climate_step("fan", HvacField::Fan, 1)
  ).take();
}

dsl::Create climate_switch(std::string_view key, std::string_view name, std::string_view symbol, HvacField field) {
  auto &state = hvac();
  const auto &value = state.value(field);
  const auto can = state.adjustable(field);
  const auto text = combine(value, can, [field](const int value, const bool can) {
    if (value < 0) {
      return std::string("不可用");
    }
    const char *status = field == HvacField::Recirc
      ? (value == 2 ? "自动" : value == 1 ? "内循环" : "外循环")
      : (value == 1 ? "已开启" : "已关闭");
    return can ? std::string(status) : std::format("{} · 只读", status);
  });
  // 可调状态和主题一起参与颜色计算。
  const auto tone_inputs = combine(can, appearance().dark, [](const bool can, const bool dark) {
    return std::pair { can, dark };
  });
  const auto background = combine(value, tone_inputs, [](const int value, const std::pair<bool, bool> inputs) {
    if (!inputs.first) {
      return Color(0);
    }
    if (value == 1) {
      return style::kPrimary;
    }
    return inputs.second ? Color(0x1ebec8deu) : Color(0x1a516b8fu);
  });
  const auto ink = combine(value, tone_inputs, [](const int value, const std::pair<bool, bool> inputs) {
    if (!inputs.first) {
      return inputs.second ? style::kSecondaryDark : style::kSecondary;
    }
    if (value == 1) {
      return Color(0xffffffffu);
    }
    return inputs.second ? style::kInkDark : style::kInk;
  });
  const auto glyph = ink.map([symbol](Color color) {
    return image(std::format("icons/{}", symbol), color);
  });
  return tap([key] { hvac().adjust(key); },
    dsl::Border().radius(32).background(background)(
      dsl::HBox(24).center()(
        dsl::Image().source(glyph).fixed_size(60, 60).vcenter(),
        dsl::VBox(2).center()(
          label_colored(name, style::kBody, ink, true).height(48).content_align(Alignment::CenterLeft),
          label_colored(text, style::kCaption, ink).height(44).content_align(Alignment::CenterLeft)
        )
      )
    )).enabled(can).take();
}

} // namespace deepal

namespace deepal {

/** 控制页只保留不可用原因或车外温度。 */
dsl::Create climate_status() {
  const auto outside = vehicle().outside.map([](const std::optional<int> &value) {
    return value ? std::format("车外  {}°C", *value) : std::string();
  });
  const auto message = combine(
    hvac().writable,
    combine(hvac().diagnostic, outside, [](const std::string &diagnostic, const std::string &outside) {
      return std::pair { diagnostic, outside };
    }),
    [](const unsigned writable, const std::pair<std::string, std::string> &parts) {
      if (writable == 0) {
        return parts.first.empty() ? std::string("正在读取空调状态") : parts.first;
      }
      return parts.second;
    }
  );
  return label(message, style::kCaption, style::kSecondary, style::kSecondaryDark)
    .width(1200).margin(layout::Insets(0, 0, 32, 0)).content_align(Alignment::CenterRight)
    .visible(shell().sheet == Sheet::Climate).take();
}

dsl::Create climate_panel() {
  return dsl::VBox(24)(
           dsl::HBox().height(440)(
             temperature_zone("driver", "主驾", HvacField::Driver),
             cabin_view(),
             temperature_zone("passenger", "副驾", HvacField::Passenger)
           ),
           fan_control(),
           dsl::Grid(5).spacing(20).height(144)(
             climate_switch("power", "空调电源", "power", HvacField::Power),
             climate_switch("ac", "A/C", "snowflake", HvacField::Ac),
             climate_switch("recirc", "空气循环", "recirc", HvacField::Recirc),
             climate_switch("front", "前挡除霜", "defrost", HvacField::Front),
             climate_switch("rear", "后窗除霜", "rearDefrost", HvacField::Rear)
           )
  )
    .take();
}

} // namespace deepal
