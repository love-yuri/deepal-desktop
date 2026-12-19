export module deepal.music;

import std;
import yuri.ui;
import yuri.core;
import yuri.graphics;
import deepal.controls;
import deepal.vehicle_data;

export namespace deepal {

/** 音乐面板：桌面端为本地播放演示，Android 端只提供打开系统音乐应用的入口。 */
class Music : public yuri::ui::Widget {
public:
  /**
   * 创建音乐面板并挂载界面。
   * @param parent 父控件
   */
  explicit Music(yuri::ui::Widget *parent);

  /** 推进播放进度并处理自动切歌，由宿主每秒调用；Android 不推进进度。 */
  void tick();

  /** 打开播放队列浮层；Android 改为唤起系统音乐应用。 */
  void show_queue();

protected:
#ifndef __ANDROID__
  /** 布置背景、头部、封面、信息区和播放控制。 */
  void layout_children() override;
#endif

private:
#ifndef __ANDROID__
  /** 单首歌曲的静态信息。 */
  struct Song {
    std::string title;       // 歌曲标题
    std::string artist;      // 歌手名
    std::string cover;       // 封面资源名
    int duration_seconds {}; // 总时长，单位秒
  };

  /** 随交互整体写入的播放状态。 */
  struct Player {
    std::size_t current = 0;          // 当前歌曲下标
    bool playing = true;              // 是否正在播放
    bool shuffle = false;             // 是否随机播放
    std::vector<unsigned char> liked; // 各歌曲是否已收藏

    /** 比较播放状态。 */
    bool operator==(const Player &) const = default;
  };

  /** 创建背景、头部、封面、信息区、传输行和队列浮层。 */
  void build();

  /**
   * 发出提示文字。
   * @param text 提示内容
   */
  void toast(std::string text) const;

  /** 切换当前歌曲的收藏状态。 */
  void toggle_favorite();

  /** 切换列表循环与随机播放。 */
  void toggle_shuffle();

  /** 切换播放与暂停。 */
  void toggle_play();

  /**
   * 切换到指定歌曲并从头播放。
   * @param index 目标歌曲下标
   */
  void select_song(std::size_t index);

  /** 切换到下一首。 */
  void next_song();

  /** 进度回到开头，已不足三秒时切换到上一首。 */
  void previous_song();

  /**
   * 按进度比例跳转播放位置。
   * @param progress 0 到 1 的进度比例
   */
  void seek(float progress);

  /**
   * 写入已播放秒数并同步进度比例。
   * @param seconds 已播放秒数
   */
  void set_elapsed(int seconds);

  /** 关闭播放队列浮层。 */
  void close_queue();

  /**
   * 修改播放状态并通知界面。
   * @tparam Change 修改函数类型
   * @param change 接收可写播放状态的函数
   */
  template <typename Change>
  void edit_player(Change &&change);

  /**
   * 创建播放队列中的一行。
   * @param song 歌曲信息
   * @param index 队列下标
   * @return 行节点的创建函数
   */
  [[nodiscard]] yuri::ui::dsl::Create make_queue_row(const Song &song, std::size_t index);

  const std::vector<Song> songs_;                      // 模拟曲库
  yuri::ui::Property<Player> player_;                  // 播放状态
  yuri::ui::Property<int> elapsed_;                    // 已播放秒数
  yuri::ui::Property<float> progress_;                 // 播放进度比例
  yuri::ui::Property<bool> queue_open_ { false };      // 播放队列浮层是否打开
  yuri::ui::Property<bool> wide_ { false };            // 是否使用宽布局
  yuri::ui::Widget *background_ = nullptr;             // 渐变背景
  yuri::ui::Widget *header_ = nullptr;                 // 应用名与收藏行
  yuri::ui::Widget *cover_shadow_ = nullptr;           // 封面投影
  yuri::ui::Widget *cover_ = nullptr;                  // 当前封面
  yuri::ui::Widget *info_ = nullptr;                   // 歌名、歌手与进度
  yuri::ui::Widget *transport_ = nullptr;              // 传输按钮行
  std::chrono::steady_clock::time_point origin_ {};    // 播放计时起点
  std::chrono::steady_clock::time_point seek_hold_ {}; // 拖动进度后暂停推进的截止时刻
  bool has_origin_ = false;                            // 是否已建立计时起点
#endif
};

} // namespace deepal

namespace deepal {

using namespace yuri::ui;
namespace dsl = yuri::ui::dsl;
using yuri::ui::layout::Alignment;
using yuri::ui::layout::HorizontalAlignment;
using yuri::ui::layout::Insets;
using yuri::ui::layout::VerticalAlignment;

constexpr std::uint32_t kLabelDay = 0xff171834u;         // 日间主文字色
constexpr std::uint32_t kLabelNight = 0xfff4f7ffu;       // 夜间主文字色
constexpr std::uint32_t kLabel2Day = 0xff475364u;        // 日间次文字色
constexpr std::uint32_t kLabel2Night = 0xffc6d1dfu;      // 夜间次文字色
constexpr std::uint32_t kPanelTopDay = 0xffd6e4dfu;      // 日间面板渐变上端
constexpr std::uint32_t kPanelBottomDay = 0xfff4f6efu;   // 日间面板渐变下端
constexpr std::uint32_t kPanelTopNight = 0xff334943u;    // 夜间面板渐变上端
constexpr std::uint32_t kPanelBottomNight = 0xff22282cu; // 夜间面板渐变下端
#ifndef __ANDROID__
constexpr float kWideWidth = 1100.f;     // 宽布局所需的最小面板宽度
constexpr float kWideHeight = 700.f;     // 宽布局所需的最小面板高度
constexpr int kStartSeconds = 86;        // 首曲初始播放秒数
constexpr int kStartDuration = 299;      // 首曲总时长，单位秒
constexpr int kSongCount = 4;            // 模拟曲库的歌曲数量
constexpr std::uint32_t kFavoriteDay = 0xffdc3856u;      // 日间收藏色
constexpr std::uint32_t kFavoriteNight = 0xffff7187u;    // 夜间收藏色
constexpr std::uint32_t kOnPlayDay = 0xfff4f6efu;        // 日间播放按钮图标色
constexpr std::uint32_t kOnPlayNight = 0xff22282cu;      // 夜间播放按钮图标色
constexpr std::uint32_t kPlayBgDay = 0xff171834u;        // 日间播放按钮背景色
constexpr std::uint32_t kPlayBgNight = 0xfff4f7ffu;      // 夜间播放按钮背景色
constexpr std::uint32_t kQueueBgDay = 0xf2ffffffu;       // 日间队列浮层背景色
constexpr std::uint32_t kQueueBgNight = 0xf2222428u;     // 夜间队列浮层背景色
constexpr std::uint32_t kQueueActiveDay = 0x1a2173edu;    // 日间队列当前项背景色
constexpr std::uint32_t kQueueActiveNight = 0x2a77baffu; // 夜间队列当前项背景色
constexpr std::uint32_t kOverlayDay = 0x660b1829u;       // 日间队列遮罩色
constexpr std::uint32_t kOverlayNight = 0x88000000u;     // 夜间队列遮罩色

/**
 * 格式化播放时间。
 * @param total_seconds 总秒数
 * @return mm:ss 文本
 */
[[nodiscard]] std::string format_time(const int total_seconds) {
  const int clamped = std::max(0, total_seconds);
  return std::format("{:02}:{:02}", clamped / 60, clamped % 60);
}

template <typename Change>
void Music::edit_player(Change &&change) {
  auto next = player_.get();
  std::invoke(std::forward<Change>(change), next);
  player_ = std::move(next);
}
#endif

Music::Music(yuri::ui::Widget *parent) :
  yuri::ui::Widget(parent)
#ifndef __ANDROID__
  ,
  songs_({
    Song { .title = "七里香", .artist = "周杰伦", .cover = "jasmine", .duration_seconds = 299 },
    Song { .title = "晴天", .artist = "周杰伦", .cover = "yeh", .duration_seconds = 269 },
    Song { .title = "搁浅", .artist = "周杰伦", .cover = "jasmine", .duration_seconds = 239 },
    Song { .title = "她的睫毛", .artist = "周杰伦", .cover = "yeh", .duration_seconds = 232 },
  }),
  player_(Player { .liked = std::vector<unsigned char>(kSongCount, 0) }),
  elapsed_(kStartSeconds),
  progress_(static_cast<float>(kStartSeconds) / static_cast<float>(kStartDuration))
#endif
{
#ifdef __ANDROID__
  const auto open = [this] { show_queue(); };
  dsl::Layers()(
    gradient(kPanelTopDay, kPanelBottomDay, kPanelTopNight, kPanelBottomNight),
    panel_entry("musicApp", "音乐", "打开音乐", open)
  ).mount(this);
#else
  build();
#endif
}

#ifndef __ANDROID__
void Music::build() {
  // 当前歌曲与播放状态的派生表达式，界面只订阅表达式，不临时读取状态
  const auto title = player_.map([this](const Player &player) { return songs_[player.current].title; });
  const auto artist = player_.map([this](const Player &player) { return songs_[player.current].artist; });
  const auto cover = player_.map([this](const Player &player) { return deepal::image(songs_[player.current].cover); });
  const auto total = player_.map([this](const Player &player) {
    return format_time(songs_[player.current].duration_seconds);
  });
  const auto is_liked = player_.map([](const Player &player) { return player.liked[player.current] != 0; });
  const auto is_playing = player_.map([](const Player &player) { return player.playing; });
  const auto is_shuffle = player_.map([](const Player &player) { return player.shuffle; });
  const auto elapsed = elapsed_.map([](const int seconds) { return format_time(seconds); });

  background_ = dsl::mount_into(*this, deepal::gradient(kPanelTopDay, kPanelBottomDay, kPanelTopNight, kPanelBottomNight));

  // 头部：应用图标与名称靠左，收藏按钮靠右
  header_ = dsl::mount_into(*this, dsl::HBox(13.f)(
    deepal::icon("music", 46.f).margin(Insets(0.f, 2.f, 0.f, 0.f)).valignment(VerticalAlignment::Center),
    deepal::label("QQ音乐", 30.f, kLabelDay, kLabelNight, true).margin(Insets(0.f, 2.f, 0.f, 0.f)).align(Alignment::CenterLeft),
    dsl::VBox().flex(1.f),
    deepal::tap([this] { toggle_favorite(); },
      dsl::When(is_liked).keep_alive().center()
        .then(deepal::icon("heartFilled", 40.f, kFavoriteDay, kFavoriteNight).center())
        .otherwise(deepal::icon("heart", 40.f, kLabelDay, kLabelNight).center()))
      .fixed_size(88.f, 88.f)));

  // 封面与投影由 layout_children 按面板尺寸定位，封面随当前歌曲切换
  cover_shadow_ = dsl::mount_into(*this, dsl::Image().image(deepal::image("cover-shadow")));
  cover_ = dsl::mount_into(*this, dsl::Image().radius(32.f).image(cover));

  // 信息区：歌名与歌手按宽窄布局切换字号，进度条固定在底部，剩余空间由弹性空白吸收
  info_ = dsl::mount_into(*this, dsl::VBox()(
    dsl::When(wide_).keep_alive().flex(0)
      .then(deepal::label(title, 64.f, kLabelDay, kLabelNight, true).height(88.f))
      .otherwise(deepal::label(title, 44.f, kLabelDay, kLabelNight, true).height(60.f)),
    dsl::When(wide_).keep_alive().flex(0)
      .then(deepal::label(artist, 38.f, kLabel2Day, kLabel2Night).height(50.f).margin(Insets(0.f, -4.f, 0.f, 0.f)))
      .otherwise(deepal::label(artist, 30.f, kLabel2Day, kLabel2Night).height(40.f).margin(Insets(0.f, 8.f, 0.f, 0.f))),
    dsl::VBox().flex(1.f),
    deepal::slider(progress_, [this](const float value) { seek(value); }).height(52.f).flex(0),
    dsl::HBox()(
      deepal::label(elapsed, 24.f, kLabel2Day, kLabel2Night).align(Alignment::CenterLeft),
      dsl::VBox().flex(1.f),
      deepal::label(total, 24.f, kLabel2Day, kLabel2Night).align(Alignment::CenterRight)).height(28.f).flex(0)));

  // 传输行：两侧伸缩空白让上一首、播放、下一首始终居中，播放模式与队列按钮贴两端
  transport_ = dsl::mount_into(*this, dsl::HBox()(
    deepal::tap([this] { toggle_shuffle(); },
      dsl::When(is_shuffle).keep_alive().center()
        .then(deepal::icon("shuffle", 40.f, kLabelDay, kLabelNight).center())
        .otherwise(deepal::icon("repeat", 40.f, kLabelDay, kLabelNight).center()))
      .fixed_size(88.f, 88.f).vcenter(),
    dsl::VBox().flex(1.f),
    deepal::tap([this] { previous_song(); }, deepal::icon("prev", 60.f, kLabelDay, kLabelNight).center())
      .fixed_size(88.f, 88.f).valignment(VerticalAlignment::Center).margin(Insets(0.f, 0.f, 24.f, 0.f)),
    deepal::tap([this] { toggle_play(); },
      dsl::Border().radius(58.f).background(deepal::tone(kPlayBgDay, kPlayBgNight))(
        dsl::When(is_playing).keep_alive().center()
          .then(deepal::icon("pause", 70.f, kOnPlayDay, kOnPlayNight).center())
          .otherwise(deepal::icon("play", 70.f, kOnPlayDay, kOnPlayNight).center())), 58.f)
      .fixed_size(116.f, 116.f).margin(Insets(24.f, 0.f, 24.f, 0.f)),
    deepal::tap([this] { next_song(); }, deepal::icon("next", 60.f, kLabelDay, kLabelNight).center())
      .fixed_size(88.f, 88.f).valignment(VerticalAlignment::Center).margin(Insets(24.f, 0.f, 0.f, 0.f)),
    dsl::VBox().flex(1.f),
    deepal::tap([this] { show_queue(); }, deepal::icon("queue", 40.f, kLabelDay, kLabelNight).center())
      .fixed_size(88.f, 88.f).vcenter()));

  const auto close = [this] { close_queue(); };
  dsl::Popup(queue_open_).placement(Placement::Cover).dismiss_on_escape().dismiss_on_focus_lost()
    .dismiss_on_outside_press().content(dsl::Layers()(
      backdrop(close, dsl::Border().radius(42).background(tone(kOverlayDay, kOverlayNight))),
      dsl::Border().radius(28).background(tone(kQueueBgDay, kQueueBgNight)).width(620).height(560)
        .align(Alignment::TopCenter).margin(Insets(32, 60)).padding(20)(
          dsl::VBox(16)(
            dsl::HBox().height(88).flex(0)(
              label("播放队列", 38, kLabelDay, kLabelNight, true).content_align(Alignment::CenterLeft).margin(Insets(12, 0)),
              tap(close, icon("close", 38, kLabelDay, kLabelNight).center()).fixed_size(88, 88)
            ),
            dsl::ScrollArea()(
              dsl::ForEach(std::vector<Song>(songs_)).key(&Song::title)
                .item([this](const Song &song, const std::size_t index) { return make_queue_row(song, index); })
            )
          )
        )
    )).install(*this);
}

yuri::ui::dsl::Create Music::make_queue_row(const Song &song, const std::size_t index) {
  // 当前项背景、标题前缀与加粗都由同一个“是否当前项”表达式驱动
  const auto is_current = player_.map([index](const Player &player) { return player.current == index; });
  const auto title = player_.map([this, index](const Player &player) {
    return player.current == index ? std::format("当前 · {}", songs_[index].title) : songs_[index].title;
  });
  const auto highlight = combine(deepal::tone(kQueueActiveDay, kQueueActiveNight), is_current,
    [](const yuri::graphics::Color color, const bool active) { return active ? color : yuri::graphics::colors::transparent; });
  return deepal::tap([this, index] { select_song(index); close_queue(); toast("开始播放"); },
    dsl::Border().radius(18.f).background(highlight)(
      dsl::HBox().padding(Insets(20.f, 0.f, 18.f, 0.f))(
        dsl::VBox().flex(0.f).vcenter()(
          dsl::When(is_current).keep_alive().halignment(HorizontalAlignment::Left)
            .then(deepal::label(title, 30.f, kLabelDay, kLabelNight, true).height(44.f).margin(Insets(0.f, 2.f, 0.f, 0.f)))
            .otherwise(deepal::label(title, 30.f, kLabelDay, kLabelNight).height(44.f).margin(Insets(0.f, 2.f, 0.f, 0.f))),
          deepal::label(song.artist, 22.f, kLabel2Day, kLabel2Night).height(32.f).halignment(HorizontalAlignment::Left)),
        dsl::VBox().flex(1.f),
        deepal::label(format_time(song.duration_seconds), 24.f, kLabel2Day, kLabel2Night).valignment(VerticalAlignment::Center).halignment(HorizontalAlignment::Right))), 18.f)
    .height(96.f).margin(Insets(4.f, 0.f, 4.f, 0.f)).take();
}

void Music::layout_children() {
  const float panel_width = Widget::width();
  const float panel_height = Widget::height();
  wide_ = panel_width >= kWideWidth && panel_height >= kWideHeight;
  const bool wide = wide_.get();

  background_->apply_layout_geometry(yuri::graphics::Rect::make_xywh(0.f, 0.f, panel_width, panel_height));
  header_->apply_layout_geometry(yuri::graphics::Rect::make_xywh(46.f, 30.f, std::max(0.f, panel_width - 72.f), 88.f));

  // 封面：窄布局在顶部居中，宽布局靠左垂直居中；投影按封面边长等比外扩
  const float cover_size = wide
    ? std::clamp(std::min(panel_width * 0.38f, panel_height - 220.f), 320.f, 740.f)
    : std::max(0.f, std::min(panel_width - 140.f, 435.f));
  const float cover_x = wide ? panel_width * 0.27f - cover_size * 0.5f : (panel_width - cover_size) * 0.5f;
  const float cover_y = wide ? panel_height * 0.5f - cover_size * 0.5f : 137.f;
  const float shadow_margin = cover_size * 52.f / 436.f;
  cover_shadow_->apply_layout_geometry(yuri::graphics::Rect::make_xywh(
    cover_x - shadow_margin, cover_y - shadow_margin, cover_size + shadow_margin * 2.f, cover_size + shadow_margin * 2.f));
  cover_->apply_layout_geometry(yuri::graphics::Rect::make_xywh(cover_x, cover_y, cover_size, cover_size));

  // 传输行：窄布局两端各留 42，宽布局与信息区同宽
  const float controls_width = std::min(panel_width * 0.42f, 840.f);
  transport_->apply_layout_geometry(yuri::graphics::Rect::make_xywh(
    wide ? panel_width * 0.52f : 42.f, wide ? panel_height - 366.f : panel_height - 178.f,
    wide ? controls_width : std::max(0.f, panel_width - 84.f), 116.f));

  // 信息区：从歌名中心上方半个行高到时间行底部，窄布局的纵向位置跟随封面底部
  const float cover_bottom = cover_y + cover_size;
  const float info_top = wide ? 326.f - 44.f : cover_bottom + 78.f - 30.f;
  const float info_bottom = wide ? 564.f + 54.f : cover_bottom + 217.f + 54.f;
  info_->apply_layout_geometry(yuri::graphics::Rect::make_xywh(
    wide ? panel_width * 0.52f : 66.f, info_top, wide ? controls_width : std::max(0.f, panel_width - 132.f),
    std::max(0.f, info_bottom - info_top)));

  Widget::layout_children();
}
#endif

void Music::tick() {
#ifndef __ANDROID__
  const auto now = std::chrono::steady_clock::now();
  // 暂停、没有歌曲或刚拖动过进度时不推进，只刷新计时起点
  if (!player_.get().playing || songs_.empty() || now < seek_hold_) {
    origin_ = now;
    return;
  }
  if (!has_origin_) {
    origin_ = now;
    has_origin_ = true;
    return;
  }
  const auto seconds = std::chrono::duration_cast<std::chrono::seconds>(now - origin_).count();
  if (seconds <= 0) return;
  origin_ += std::chrono::seconds(seconds);
  int elapsed = elapsed_.get() + static_cast<int>(seconds);
  // 一首播完立即切到下一首，剩余秒数计入新歌
  int duration = songs_[player_.get().current].duration_seconds;
  while (elapsed >= duration && duration > 0) {
    elapsed -= duration;
    next_song();
    duration = songs_[player_.get().current].duration_seconds;
  }
  set_elapsed(elapsed);
#endif
}

void Music::show_queue() {
#ifdef __ANDROID__
  if (deepal::desktop().command) deepal::desktop().command("@openMusic");
#else
  queue_open_ = true;
#endif
}

#ifndef __ANDROID__
void Music::toast(std::string text) const {
  if (deepal::desktop().command) deepal::desktop().command(std::move(text));
}

void Music::toggle_favorite() {
  bool liked = false;
  edit_player([&liked](Player &player) {
    auto &flag = player.liked[player.current];
    flag = flag == 0 ? 1 : 0;
    liked = flag != 0;
  });
  toast(liked ? "已收藏" : "已取消收藏");
}

void Music::toggle_shuffle() {
  bool shuffle = false;
  edit_player([&shuffle](Player &player) {
    player.shuffle = !player.shuffle;
    shuffle = player.shuffle;
  });
  toast(shuffle ? "随机播放" : "列表循环");
}

void Music::toggle_play() {
  bool playing = false;
  edit_player([&playing](Player &player) {
    player.playing = !player.playing;
    playing = player.playing;
  });
  has_origin_ = false;
  toast(playing ? "继续播放" : "已暂停");
}

void Music::select_song(const std::size_t index) {
  if (songs_.empty()) return;
  const auto target = index % songs_.size();
  edit_player([target](Player &player) {
    player.current = target;
    player.playing = true;
  });
  has_origin_ = false;
  elapsed_ = 0;
  progress_ = 0.f;
}

void Music::next_song() {
  if (songs_.empty()) return;
  const auto current = player_.get().current;
  auto target = (current + 1) % songs_.size();
  // 随机播放时跳过当前歌曲，步长取自单调时钟
  if (player_.get().shuffle && songs_.size() > 1) {
    const auto entropy = static_cast<std::uint64_t>(std::chrono::steady_clock::now().time_since_epoch().count());
    target = (current + 1 + entropy % (songs_.size() - 1)) % songs_.size();
  }
  select_song(target);
}

void Music::previous_song() {
  if (songs_.empty()) return;
  if (elapsed_.get() > 3) {
    set_elapsed(0);
    has_origin_ = false;
    return;
  }
  select_song((player_.get().current + songs_.size() - 1) % songs_.size());
}

void Music::seek(const float progress) {
  const auto duration = static_cast<float>(songs_[player_.get().current].duration_seconds);
  set_elapsed(static_cast<int>(std::lround(std::clamp(progress, 0.f, 1.f) * duration)));
  // 进度条只在拖动时回调，松手后短暂停止推进，避免圆点被播放进度拉回
  seek_hold_ = std::chrono::steady_clock::now() + std::chrono::milliseconds(1200);
  has_origin_ = false;
}

void Music::set_elapsed(const int seconds) {
  const int duration = songs_[player_.get().current].duration_seconds;
  const int clamped = std::clamp(seconds, 0, duration);
  elapsed_ = clamped;
  progress_ = duration <= 0 ? 0.f : static_cast<float>(clamped) / static_cast<float>(duration);
}

void Music::close_queue() {
  queue_open_ = false;
}
#endif

} // namespace deepal
