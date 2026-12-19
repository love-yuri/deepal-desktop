export module deepal.navigation;

import std;
import yuri.graphics;
import yuri.ui;
import deepal.controls;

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
  void set_embedded(const bool embedded) { embedded_ = embedded; }

private:
  Property<bool> embedded_; // 系统导航窗口状态
#ifdef _WIN32
  /** 创建转向提示。 */
  dsl::Create turn_card();

  /** 创建预计到达与结束导航按钮。 */
  dsl::Create directions();

  /** 创建地图预览工具。 */
  dsl::Create tools();

  /** 为窄面板上的拖柄让出空间。 */
  void layout_children() override;

  Widget *turn_ = nullptr;      // 转向卡片
  Property<bool> route_ {true}; // 是否显示路线
  Property<float> zoom_ {1.f};  // 预览倍率
  bool north_ = false;          // 指南针方向
#endif
};

} // namespace deepal

namespace deepal {

#ifdef _WIN32
/** 按底图纵横比居中裁切，定位图标随底图缩放移动。 */
class MapPreview final : public Widget {
public:
  /**
   * 绑定主题和缩放比例。
   * @param zoom 预览倍率
   * @param parent 导航面板
   */
  MapPreview(Property<float> &zoom, Widget *parent);

  /** 排列预览图片与定位图标。 */
  void layout_children() override;

private:
  Widget *map_ = nullptr;    // Windows 预览图
  Widget *marker_ = nullptr; // 定位箭头
  float zoom_ = 1.f;         // 当前倍率
};

MapPreview::MapPreview(Property<float> &zoom, Widget *parent) : Widget(parent) {
  map_ = dsl::mount_into(*this, dsl::Image().source(desktop().dark.map([](const bool dark) {
    return image(dark ? "map-dark" : "map-light");
  })));
  marker_ = dsl::mount_into(*this, dsl::Layers()(
    dsl::Border().background(0xffffffff).radius(48),
    dsl::Border().background(0xff115fcc).radius(43).fixed_size(86, 86).center(),
    icon("pointer", 96)
  ));
  bind(zoom, [this](const float value) {
    zoom_ = value;
    mark_layout_dirty();
  });
}

void MapPreview::layout_children() {
  const float scale = zoom_ * std::max(width() / 960, height() / 1044);
  const float left = (width() - 960 * scale) / 2;
  const float top = (height() - 1044 * scale) / 2;
  map_->apply_layout_geometry(yuri::graphics::Rect::make_xywh(left, top, 960 * scale, 1044 * scale));
  marker_->apply_layout_geometry(yuri::graphics::Rect::make_xywh(left + 512 * scale - 48, top + 674 * scale - 48, 96, 96));
  Widget::layout_children();
}

/** 预览地图的浮动卡片样式。 */
auto floating_card() {
  return dsl::Border().radius(30).background(tone(0xffffffff, 0xff222428));
}

dsl::Create Navigation::turn_card() {
  return tap([] { desktop().command("目的地：杭州东站"); },
    dsl::Border().radius(30).background(tone(0xff173355, 0xff154887)).padding(26, 24)(
      dsl::HBox(21)(
        icon("turn", 94).vcenter(),
        dsl::VBox()(
          dsl::HBox(6).height(82).flex(0)(
            label("600", 64, 0xffffffff, 0xffffffff, true).flex(0),
            label("米", 34, 0xffffffff, 0xffffffff).margin(Insets(0, 22, 0, 0)).flex(0)
          ),
          label("右转进入新业路", 32, 0xffffffff, 0xffffffff).content_align(Alignment::CenterLeft)
        )
      )
    )
  ).fixed_size(404, 184).align(Alignment::TopLeft).visible(route_).ref(turn_).take();
}

dsl::Create Navigation::directions() {
  return dsl::Layers().align(Alignment::BottomLeft).margin(Insets(32, 0, 0, 36))(
    floating_card().fixed_size(396, 144).visible(route_)(
      dsl::HBox()(
        tap([] { desktop().command("目的地：杭州东站"); }, dsl::VBox().padding(Insets(32, 30, 0, 18))(
          label("18 分钟", 38, 0xff171834, 0xfff4f7ff, true).content_align(Alignment::CenterLeft),
          label("9.6 公里 · 09:59 到达", 25, 0xff475364, 0xffc6d1df).content_align(Alignment::CenterLeft)
        )),
        dsl::Border().background(tone(0x1f1c3047, 0x33dceaff)).fixed_size(2, 100).vcenter(),
        tap([this] { route_ = false; }, icon("close", 38, 0xff171834, 0xfff4f7ff).center()).fixed_size(116, 144)
      )
    ),
    tap([this] { route_ = true; }, floating_card()(label("导航至杭州东站", 32, 0xff2173ed, 0xff77baff)))
      .visible(!route_).fixed_size(340, 96)
  ).take();
}

dsl::Create Navigation::tools() {
  const auto zoom = [this](const std::string_view name, const float step) {
    return tap([this, step] { zoom_ = std::clamp(zoom_.get() + step, .8f, 1.8f); },
               icon(name, 34, 0xff171834, 0xfff4f7ff).center()).fixed_size(88, 87);
  };
  return dsl::VBox(22).align(Alignment::BottomRight).margin(Insets(0, 0, 32, 36))(
    floating_card().fixed_size(88, 176)(dsl::VBox()(
      zoom("plus", .1f),
      dsl::Border().background(tone(0x1f1c3047, 0x33dceaff)).fixed_size(52, 2).hcenter(),
      zoom("minus", -.1f)
    )),
    floating_card().fixed_size(88, 88)(tap([this] { zoom_ = 1.f; north_ = false; }, icon("locate", 40, 0xff104ea6, 0xff9bceff).center()))
  ).take();
}

void Navigation::layout_children() {
  turn_->set_margin(Insets(30, width() <= 850 ? 68.f : 45.f, 0, 0));
  Widget::layout_children();
}
#endif

Navigation::Navigation(Widget *parent) : Widget(parent) {
  dsl::Layers()(
    dsl::Border().background(tone(0xffeaf0f6, 0xff262e3e)),
#ifdef _WIN32
    dsl::Component<MapPreview>(std::ref(zoom_)),
    turn_card(), directions(), tools(),
    floating_card().fixed_size(88, 88).radius(44).margin(Insets(0, 44, 32, 0)).align(Alignment::TopRight)(
      tap([this] {
        north_ = !north_;
        desktop().command(north_ ? "正北朝上" : "车头朝上");
      }, icon("compass", 54).center())
    )
#else
    dsl::VBox(20).center().visible(!embedded_)(
      icon("locate", 72, 0xff2173ed, 0xff3791ff).hcenter(),
      label("高德地图", 40, 0xff171834, 0xfff4f7ff, true).height(62),
      label("地图未嵌入，可在独立窗口中打开导航", 24, 0xff475364, 0xffc6d1df).height(44),
      tap([] { desktop().command("@map"); }, dsl::Border().radius(30).background(tone(0xffffffff, 0xff222428))(
        label("打开导航", 30, 0xff2173ed, 0xff77baff, true)
      )).fixed_size(300, 98).hcenter()
    )
#endif
  ).mount(this);
}

} // namespace deepal
