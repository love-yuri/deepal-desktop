export module deepal.views.vehicle;

import yuri.ui;
import yuri.graphics;
import deepal.controls;
import deepal.views.sr_view;

using namespace yuri::ui;

export namespace deepal {

/** 车辆卡片。常驻栏的边距只限制仪表和手势，三维画面延伸到两栏下方。 */
class Vehicle final : public Widget {
public:
  /**
   * 在分屏安全区挂载 SR 视口。
   * @param parent 分屏容器
   */
  explicit Vehicle(Widget *parent) : Widget(parent) {
    dsl::mount_into(*this, dsl::Border().background(tone(0xfff1f6fd, 0xff222b38)));
    dsl::mount_into(*this, dsl::Component<SrView>());
  }

  /** 分屏与全屏共用同一视口，避免重新创建场景。 */
  void layout_children() override {
    const auto bars = margin();
    children_.front()->apply_layout_geometry(
      yuri::graphics::Rect::make_xywh(0, -bars.top, width(), height() + bars.top + bars.bottom)
    );
    children_.back()->apply_layout_geometry(local_bounds());
    Widget::layout_children();
  }
};

} // namespace deepal
