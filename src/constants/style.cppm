// 语义色、字号、圆角和触控尺寸令牌，取值沿用 design/tokens.css。
// 文字与图标分别取强调文字色和强调色；带主题的色值绑定在 deepal.controls 的 tone() 里生成。

export module deepal.constants.style;

import yuri.graphics.types;

export namespace deepal::style {

using yuri::graphics::Color;

// 文字
constexpr Color kInk = 0xff171834, kInkDark = 0xfff4f7ff;             // 主文字
constexpr Color kSecondary = 0xff475364, kSecondaryDark = 0xffc6d1df; // 次文字
constexpr Color kLink = 0xff104ea6, kLinkDark = 0xff9bceff;           // 链接与选中项文字

// 表面与强调
constexpr Color kPrimary = 0xff115fcc;                                // 强调色：播放、选中、主按钮
constexpr Color kSurface = 0xffffffff, kSurfaceDark = 0xff222428;    // 弹层与浮层底色

// 尺寸
constexpr float kSheetRadius = 42.f;                                // 弹层圆角
constexpr float kHit = 88.f;                                        // 标准触控区边长
constexpr float kTitle = 44.f, kBody = 32.f, kCaption = 26.f;       // 标题、正文、说明字号

} // namespace deepal::style
