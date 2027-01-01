export module deepal.views.navigation;

import std;
import yuri.graphics;
import yuri.ui;
import deepal.controls;
import deepal.app.shell_state;
import deepal.services.appearance;
import deepal.views.map_settings;

using namespace yuri::ui;
using layout::Alignment;
using layout::Insets;

export namespace deepal {

/** 系统导航入口。地图预览仅随桌面端编译。 */
class Navigation final : public Widget {
public:
  /**
   * 挂载导航控件。
   * @param parent 父控件
   */
  explicit Navigation(Widget *parent);

  /**
   * 系统地图接管画面时隐藏启动入口。
   * @param embedded 是否已嵌入
   */
  void set_embedded(const bool embedded) {
    embedded_ = embedded;
  }

#ifdef _WIN32
  /** 回到首页或切换布局时共用定位按钮的锚点，保留驾车引导的原有视角。 */
  void request_location() {
    if (!route_.get()) {
      anchor_ = 2.f / 3.f;
    }
  }
#endif

private:
  Property<bool> embedded_; // 系统导航窗口状态
#ifdef _WIN32
  /**
   * 创建下一转向和车道指引。
   * @return 顶部提示卡
   */
  dsl::Create turn_card();

  /**
   * 绘制离线预览的分段路况和当前位置。
   * @return 带车标和终点旗的行程条
   */
  dsl::Create traffic_strip();

  /**
   * 创建行程摘要、结束和全览操作。
   * @return 底部操作栏
   */
  dsl::Create directions();

  /** 让两块信息栏随卡片居中，避开顶部分屏拖柄。 */
  void layout_children() override;

  Property<bool> route_ { true };       // 预览路线是否开启
  Property<bool> overview_ { false };   // 全览与跟随共用一个车标锚点
  Property<float> anchor_ { .72f };     // 车标在两栏之间的纵向比例
  Property<float> panel_width_ { 960 }; // 地图面板宽度，行程条和转向栏分别限宽
#endif
};

} // namespace deepal

namespace deepal {

#ifdef _WIN32
/** 仅在 Windows 预览静态底图，缩放和换位均以车标为中心。 */
class MapPreview final : public Widget {
public:
  /**
   * 绑定主题、预览路线和全览状态。
   * @param route 是否正在预览路线
   * @param overview 全览状态
   * @param anchor 车标在可用区域中的纵向比例
   * @param parent 导航面板
   */
  MapPreview(
    Property<bool> &route,
    Property<bool> &overview,
    Property<float> &anchor,
    Widget *parent
  );

  /** 排列预览图片与定位图标。 */
  void layout_children() override;

private:
  // 跟随模式需覆盖 2560 × 1440 满屏，车标高度为 2/3 或 0.72。全览需要更广的范围。
  static constexpr int kFollowWidth = static_cast<int>(kDesignWidth);
  static constexpr int kFollowHeight = 1536;
  static constexpr int kFollowX = kFollowWidth / 2; // 裁切后车标横坐标
  static constexpr int kFollowY = 1040;             // 上方留 1040，下方留 496

  /**
   * 跟随时只保留可见区域的原始像素和缩小层。
   * @param dark 是否使用夜间底图
   * @param full 视口是否超出跟随范围
   * @return 对应范围的预览底图
   */
  static yuri::graphics::ImagePtr background(bool dark, bool full);

  Property<bool> full_ { false }; // 超出跟随区域才需要完整底图
  Widget *map_ = nullptr;         // Windows 预览图
  Widget *path_ = nullptr;        // 与底图独立的路线图层
  Widget *marker_ = nullptr;      // 定位箭头
  float zoom_ = 1.f;              // 当前倍率
  float anchor_ = .72f;           // 车标纵向比例
};

yuri::graphics::ImagePtr MapPreview::background(const bool dark, const bool full) {
  const auto original = image(dark ? "map-dark" : "map-light");
  if (!original || full) {
    return original;
  }
  constexpr int kLeft = 1856 - kFollowX;
  constexpr int kTop = 1264 - kFollowY;
  if (original->width() < kLeft + kFollowWidth || original->height() < kTop + kFollowHeight) {
    return {};
  }
  const auto pixels = original->pixels();
  constexpr int kStride = kFollowWidth * 4;
  std::vector<std::uint8_t> cropped(kStride * kFollowHeight);
  for (int row = 0; row < kFollowHeight; ++row) {
    const auto offset = ((row + kTop) * original->width() + kLeft) * 4;
    std::copy_n(pixels.data() + offset, kStride, cropped.data() + row * kStride);
  }
  return yuri::graphics::Image::from_rgba(kFollowWidth, kFollowHeight, cropped);
}

MapPreview::MapPreview(
  Property<bool> &route,
  Property<bool> &overview,
  Property<float> &anchor,
  Widget *parent
) : Widget(parent) {
  bind(anchor, [this](const float value) {
    anchor_ = value;
    mark_layout_dirty();
  });
  map_ = dsl::mount_into(*this, dsl::Image().source(combine(appearance().dark, full_, background)));
  path_ = dsl::mount_into(
    *this, dsl::Image().visible(route).source(appearance().dark.map([](const bool dark) {
      return image(dark ? "map-route-dark" : "map-route-light");
    }))
  );
  marker_ = dsl::mount_into(
    *this,
    dsl::Layers()(
      dsl::Border().background(0xffffffff).radius(48),
      dsl::Border().background(0xff115fcc).radius(43).fixed_size(86, 86).center(),
      icon("pointer", 96)
    )
  );
  bind(overview, [this](const bool active) {
    zoom_ = active ? .68f : 1.f;
    mark_layout_dirty();
  });
}

void MapPreview::layout_children() {
  using yuri::graphics::Rect;
  // 预览底图的路线起点位于 (1856, 1264)，按车标锚点向外裁切。
  const float x = width() / 2;
  const float y = height() * anchor_;
  full_ = zoom_ < 1.f || width() > kFollowWidth || y > kFollowY
          || height() - y > kFollowHeight - kFollowY;
  map_->apply_layout_geometry(
    full_.get() ? Rect::make_xywh(x - 1856 * zoom_, y - 1264 * zoom_, 3712 * zoom_, 2048 * zoom_) :
                  Rect::make_xywh(x - kFollowX, y - kFollowY, kFollowWidth, kFollowHeight)
  );
  path_->apply_layout_geometry(
    Rect::make_xywh(x - 192 * zoom_, y - 1264 * zoom_, 640 * zoom_, 1312 * zoom_)
  );
  marker_->apply_layout_geometry(Rect::make_xywh(x - 48, y - 48, 96, 96));
  Widget::layout_children();
}

dsl::Create Navigation::turn_card() {
  return dsl::Border()
    .background(tone(style::kSurface, style::kSurfaceDark))
    .radius(30)
    .width(panel_width_.map([](const float width) {
      return std::clamp(width - 48.f, 0.f, 912.f);
    }))
    .height(202)
    .align(Alignment::TopCenter)
    .margin(Insets(0, 60, 0, 0))
    .visible(route_)(dsl::VBox()(
      tap(
        [] {
          shell().notify("600 米后右转进入新业路");
        },
        dsl::HBox(12).padding(Insets(36, 0))(
          icon("turn", 76, style::kInk, style::kInkDark).vcenter().margin(Insets(0, 0, 12, 0)),
          label("600", 68, style::kInk, style::kInkDark, true).flex(0),
          label("米", 32).flex(0),
          label("右转进入新业路", 36, style::kInk, style::kInkDark, true)
            .content_align(Alignment::CenterLeft)
            .margin(Insets(10, 0, 0, 0))
        ),
        30.f
      )
        .height(120)
        .flex(0),
      dsl::Border().height(2).flex(0).background(style::rule()).margin(Insets(32, 0)),
      dsl::HBox(18).fixed_size(332, 52).hcenter().margin(Insets(0, 12, 0, 16))(
        icon("laneLeft", 52, style::kSecondary, style::kSecondaryDark),
        icon("laneStraight", 52, style::kSecondary, style::kSecondaryDark),
        icon("laneStraight", 52, style::kSecondary, style::kSecondaryDark),
        icon("laneRight", 52, style::kLink, style::kLinkDark),
        icon("laneRight", 52, style::kLink, style::kLinkDark)
      )
    ))
    .take();
}

dsl::Create Navigation::traffic_strip() {
  // Windows 预览的行程进度为 24%，车标中心与灰色路段末端重合。
  constexpr int passed = 24; // 预览已驶路程的百分比
  const auto road = [](const int length, const auto day, const auto night, const float radius = 0) {
    return dsl::Border().width(0).flex(length).background(tone(day, night)).radius(radius);
  };
  return dsl::Layers()
    .height(32)
    .valignment(layout::VerticalAlignment::Top)
    .margin(Insets(20, 11, 20, 0))(
      // 进度行左右各留 20 px，轨道延伸到旗杆。
      dsl::HBox().height(10).vcenter().margin(Insets(0, 0, 28, 0))(
        road(passed, 0xff828b97, 0xff778493, 5),
        road(47 - passed, 0xff008463, 0xff56e5ac),
        road(6, 0xff935300, 0xffffbc42),
        road(6, 0xffc62630, 0xffff7575),
        road(4, 0xff980f35, 0xffff5179),
        road(5, 0xff935300, 0xffffbc42),
        road(32, 0xff008463, 0xff56e5ac)
      ),
      // 车宽 56 px，左移半个车身，让两侧弹性空间的总宽度与轨道相同。
      dsl::HBox().margin(Insets(-28, 0, 0, 0))(
        dsl::Border().width(0).flex(passed),
        dsl::Image().source(image("route-car")).fixed_size(56, 32).flex(0),
        dsl::Border().width(0).flex(100 - passed)
      ),
      dsl::Image().source(image("route-finish")).fixed_size(32, 32).align(Alignment::CenterRight)
    )
    .take();
}

/**
 * 绘制离线预览的到达电量。
 * @return 电量图标和预计值
 */
dsl::Create arrival_charge() {
  const auto ink = tone(style::kSecondary, style::kSecondaryDark);
  return dsl::HBox(7)
    .height(36)
    .hcenter()(
      dsl::HBox(2).fixed_size(41, 20).vcenter().flex(0)(
        dsl::Border().fixed_size(36, 20).radius(5).background(ink).padding(2)(
          dsl::Border()
            .background(tone(style::kSurface, style::kSurfaceDark))
            .radius(3)
            .padding(2)(dsl::Border()
                          .background(tone(0xff008463, 0xff56e5ac))
                          .width(20)
                          .radius(2)
                          .align(Alignment::CenterLeft)
                          .height(12))
        ),
        dsl::Border().background(ink).fixed_size(3, 8).radius(1.5f).vcenter()
      ),
      label("预计到达电量 71%", 26, style::kSecondary, style::kSecondaryDark).flex(0)
    )
    .take();
}

dsl::Create Navigation::directions() {
  const auto text_size = panel_width_.map([](const float width) {
    return width <= 850 ? 30.f : 34.f;
  });
  const auto surface = tone(style::kSurface, style::kSurfaceDark);
  return dsl::Border()
    .background(surface)
    .radius(panel_width_.map([](const float width) {
      return width > 960 ? 26.f : 0.f;
    }))
    .width(panel_width_.map([](const float width) {
      return std::min(width, 960.f);
    }))
    .height(152)
    .align(Alignment::BottomCenter)
    .visible(route_)(dsl::Layers()(
      // 宽屏只保留上方圆角，底边与可用区域齐平。
      dsl::Border().background(surface).height(26).valignment(layout::VerticalAlignment::Bottom),
      dsl::HBox()(
        tap(
          [this] {
            overview_ = false;
            route_ = false;
          },
          icon("close", 46, style::kInk, style::kInkDark).center()
        )
          .width(100)
          .flex(0),
        tap(
          [] {
            shell().notify("目的地：杭州东站");
          },
          dsl::VBox(6).height(88).vcenter().margin(Insets(0, 40, 0, 0))(
            dsl::HBox().height(46).hcenter()(
              label("9.6 公里", 34, 0xff008463, 0xff56e5ac, true).size(text_size).flex(0),
              label("　18 分钟　09:59 到达", 34, style::kInk, style::kInkDark, true)
                .size(text_size)
                .flex(0)
            ),
            arrival_charge()
          )
        ),
        tap(
          [this] {
            overview_ = !overview_.get();
          },
          dsl::Layers()(
            icon("overview", 46, style::kInk, style::kInkDark).center().visible(!overview_),
            icon("locate", 46, style::kLink, style::kLinkDark).center().visible(overview_)
          )
        )
          .width(100)
          .flex(0)
      ),
      traffic_strip()
    ))
    .take();
}

void Navigation::layout_children() {
  panel_width_ = width();
  Widget::layout_children();
}
#endif

Navigation::Navigation(Widget *parent) : Widget(parent) {
  dsl::Layers()(
    dsl::Border().background(tone(0xffeaf0f6, 0xff262e3e)),
#ifdef _WIN32
    dsl::Component<MapPreview>(std::ref(route_), std::ref(overview_), std::ref(anchor_)),
    map_settings_button().visible(!route_),
    turn_card(),
    directions(),
    tap(
      [this] {
        route_ = true;
      },
      dsl::Border().radius(30).background(tone(style::kSurface, style::kSurfaceDark))(
        dsl::HBox(18).hcenter()(
          icon("locate", 46, style::kLink, style::kLinkDark).vcenter(),
          label("导航至杭州东站", 30, style::kLink, style::kLinkDark)
        )
      ),
      30.f
    )
      .fixed_size(360, 96)
      .align(Alignment::BottomCenter)
      .margin(Insets(0, 0, 0, 24))
      .visible(!route_)
#else
    panel_entry(
      "mapApp",
      "导航",
      "打开导航",
      [] {
        shell().request(ShellAction::OpenMap);
      }
    ).visible(!embedded_)
#endif
  )
    .mount(this);
#ifdef _WIN32
  bind(route_, [this](const bool active) {
    if (active) {
      anchor_ = .72f;
    } else {
      request_location();
    }
  });
#endif
}

} // namespace deepal
