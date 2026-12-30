export module deepal.views.split;

import std;
import deepal.constants.layout;

export namespace deepal {

enum Panel { Garage, Map, Player };
enum class Mode { Triple, WideLeft, WideRight, Full };

struct Frame {
  float left = kOuterMargin; // 左侧设计坐标
  float width = 0; // 面板宽度

  /** 获取拖动中心。 */
  float center() const {
    return left + width / 2;
  }
};

using Frames = std::array<Frame, 3>;

struct Layout {
  std::vector<Panel> panels { Garage, Map, Player }; // 从左到右的可见面板，默认三分屏
  Mode mode = Mode::Triple;                          // 当前吸附状态

  /** 获取吸附后各面板位置。 */
  Frames frames() const;
};

/** 设计坐标中的分屏几何；预览不修改已提交的顺序。 */
class Split {
public:
  /** 当前已提交布局。 */
  const Layout &current() const {
    return current_;
  }

  /**
   * 提交新布局，保留暂时不可见的窗口位置。
   * @param layout 新布局
   */
  void commit(Layout layout);

  /**
   * 根据菜单生成目标布局。
   * @param panel 选中面板
   * @param mode 布局类型
   */
  Layout select(Panel panel, Mode mode) const;

  /**
   * 拖动分隔条，依次压缩相邻面板。
   * @param slot 分隔条左侧序号
   * @param delta 水平拖动距离
   * @param preview 输出预览位置
   */
  Layout resize(int slot, float delta, Frames &preview) const;

  /**
   * 按最近的中心点插入面板。
   * @param slot 被拖动的序号
   * @param delta 水平拖动距离
   * @param preview 输出预览位置
   */
  Layout reorder(int slot, float delta, Frames &preview) const;

private:
  std::array<Panel, 3> order_ { Garage, Map, Player }; // 含收起窗口的完整顺序
  Layout current_;                                     // 当前布局
};

} // namespace deepal

namespace deepal {

Frames Layout::frames() const {
  // “右侧大窗”保留左侧一张卡片（744），右侧面板占另外两格（960 + 24 + 744）。
  constexpr float kWidths[][3] = {
    { 744, 960, 744 }, { 1648, 824 }, { 744, 1728 }, { kDesignWidth }
  };
  Frames result {};
  float left = mode == Mode::Full ? 0.f : kOuterMargin;
  for (std::size_t index = 0; index < panels.size(); ++index) {
    const auto width = kWidths[static_cast<int>(mode)][index];
    result[panels[index]] = { left, width };
    left += width + kPanelGap;
  }
  return result;
}

void Split::commit(Layout layout) {
  auto next = layout.panels.begin();
  for (auto &panel : order_) {
    if (std::ranges::find(layout.panels, panel) != layout.panels.end()) panel = *next++;
  }
  current_ = std::move(layout);
}

Layout Split::select(const Panel panel, const Mode mode) const {
  if (mode == Mode::Triple) return { { order_.begin(), order_.end() }, mode };
  if (mode == Mode::Full) return { { panel }, mode };
  const auto &panels = current_.panels;
  const auto found = std::ranges::find_if(panels, [panel](const Panel other) {
    return other != panel;
  });
  const auto neighbor =
    found != panels.end() ? *found : (order_[0] == panel ? order_[1] : order_[0]);
  if (mode == Mode::WideLeft) return { { panel, neighbor }, mode };
  return { { neighbor, panel }, mode };
}

Layout Split::resize(const int slot, const float delta, Frames &preview) const {
  preview = current_.frames();
  const auto &panels = current_.panels;
  const auto left = panels[slot];
  const auto right = panels[slot + 1];
  const auto divider = preview[right].left - 44 + delta;
  const int step = delta > 0 ? 1 : -1;
  const int grow = delta > 0 ? slot : slot + 1;
  float remaining = std::abs(delta);
  for (int index = grow + step; index >= 0 && index < static_cast<int>(panels.size());
       index += step) {
    auto &width = preview[panels[index]].width;
    const auto amount = std::min(width, remaining);
    preview[panels[grow]].width += amount;
    width -= amount;
    remaining -= amount;
  }
  float origin = kOuterMargin;
  for (const auto panel : panels) {
    preview[panel].left = origin;
    origin += preview[panel].width + kPanelGap;
  }
  if (divider < kSpan * .08f) return { { right }, Mode::Full };
  if (divider > kSpan * .92f) return { { left }, Mode::Full };
  if (panels.size() == 2) return { panels, divider > kSpan / 2 ? Mode::WideLeft : Mode::WideRight };
  if (std::abs(delta) < 125) return current_;
  auto result = current_;
  std::erase(result.panels, delta < 0 ? left : right);
  result.mode = slot == 0 ? Mode::WideLeft : Mode::WideRight;
  return result;
}

Layout Split::reorder(const int slot, const float delta, Frames &preview) const {
  const auto frames = current_.frames();
  auto result = current_;
  auto &panels = result.panels;
  const auto moving = panels[slot];
  auto frame = frames[moving];
  const auto center = frame.center() + delta;
  const auto nearest = std::ranges::min_element(panels, {}, [&](const Panel panel) {
    return std::abs(frames[panel].center() - center);
  });
  const auto target = nearest - panels.begin();
  panels.erase(panels.begin() + slot);
  panels.insert(panels.begin() + target, moving);
  preview = result.frames();
  frame.left = std::clamp(frame.left + delta, -58.f, 2618.f - frame.width);
  preview[moving] = frame;
  return result;
}

} // namespace deepal
