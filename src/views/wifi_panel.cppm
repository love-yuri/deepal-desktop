export module deepal.views.wifi_panel;

import std;
import yuri.core;
import yuri.graphics;
import yuri.ui;
import deepal.controls;
import deepal.app.shell_state;
import deepal.app.scheduler;
import deepal.constants.timing;
import deepal.services.appearance;
import deepal.services.wifi;

using namespace yuri::ui;
using yuri::graphics::Color;
using layout::Alignment;
using layout::Insets;

export namespace deepal {

/** 自绘 Wi-Fi 面板：当前连接、附近网络、密码键盘和重试反馈。 */
class WifiPanel final : public Widget {
public:
  /**
   * 挂载面板并按平台快照初始化。
   * @param parent 控制面板容器
   */
  explicit WifiPanel(Widget *parent);

private:
  /** 附近网络列表行，包含界面选中状态。 */
  struct Row {
    std::string ssid;
    int level = 0;
    WifiSecurity security = WifiSecurity::Open;
    bool connected = false;
    bool selected = false;
    bool operator==(const Row &) const = default;
  };

  /** 平台的连接结果变化；只处理本面板最近一次请求的结果。 */
  void on_connect_result(int state);

  /** 当前连接变化时更新右侧的“已连接”提示。 */
  void update_connection_note();

  /** 扫描结果里选中网络的加密方式变了，按新的方式重建右侧详情。 */
  void update_selection_security();

  /** 把服务里的开关、权限、当前连接和说明同步到显示属性。 */
  void update_status_text();

  /** 面板每次打开时清空选中、密码和上次反馈。 */
  void reset_session();

  /** 重建附近网络列表行。 */
  void rebuild_rows();

  /** 按选中网络类型重建右侧详情。 */
  void rebuild_detail();

  /** 按字母/符号与大小写模式重建屏幕键盘。 */
  void rebuild_keyboard();

  /**
   * 选中一个附近网络。
   * @param ssid 网络名称
   * @param security 加密类型
   */
  void select_network(const std::string &ssid, WifiSecurity security);

  /** 清除选中并回到空状态。 */
  void deselect();

  /**
   * 处理键盘字符输入。
   * @param text ASCII 字符
   */
  void press_character(std::string_view text);

  /** 删除密码末尾字符。 */
  void press_backspace();

  /** 切换大写字母。 */
  void toggle_upper();

  /** 切换数字和符号页。 */
  void toggle_symbols();

  /** 切换密码明文显示。 */
  void toggle_reveal();

  /** 提交当前选中网络的连接请求。 */
  void submit_connect();

  /** 清空错误和提示行。 */
  void clear_feedback();

  /** 更新密码显示、显示按钮文字和连接按钮可用状态。 */
  void update_password_view();

  /** 更新当前连接卡片的文字和图标透明度。 */
  void update_current_text();

  /** 更新右侧选中网络标题与加密说明。 */
  void update_selected_text();

  /** 更新刷新按钮、空列表提示与权限/开关按钮。 */
  void update_list_state();

  /** 计算附近网络列表空状态提示。 */
  [[nodiscard]] std::string list_hint() const;

  /**
   * 点击刷新按钮。
   */
  void refresh();

  /**
   * 创建信号强度条。
   * @param level 0–4 信号格数
   */
  dsl::Create signal_bars(int level);

  /**
   * 创建单个附近网络行。
   * @param row 列表行数据
   */
  dsl::Create network_row(const Row &row);

  /**
   * 创建右侧 SSID 标题区。
   */
  dsl::Create detail_header();

  /**
   * 创建密码输入框和显示开关。
   */
  dsl::Create password_field();

  /**
   * 创建反馈行。
   */
  dsl::Create feedback_row();

  /**
   * 创建取消和连接按钮行。
   * @param with_cancel 是否包含取消按钮
   */
  dsl::Create action_row(bool with_cancel);

  /**
   * 创建键盘按键。
   * @param text 按键文字
   * @param width 像素宽度
   * @param click 点击动作
   * @param active 是否处于激活状态
   * @param size 文字字号
   */
  dsl::Create key_button(
    std::string_view text, float width, std::function<void()> click, bool active = false, float size = 32.f
  );

  /**
   * 向键盘容器追加一行。
   * @param keys 该行按键节点
   */
  template <typename... Keys>
  void add_key_row(Keys &&...keys) {
    if (keyboard_host_ == nullptr) return;
    std::vector<dsl::Create> row;
    row.reserve(sizeof...(Keys));
    (row.push_back(std::forward<Keys>(keys)), ...);
    dsl::mount_into(
      *keyboard_host_,
      dsl::HBox(4).height(88).hcenter()
        .content_align(layout::Alignment{.horizontal = layout::HorizontalAlignment::Center})(std::move(row))
    );
  }

  bool active_ = false;                   // 面板是否处于打开状态
  Property<bool> refreshing_ {false};     // 发起刷新后等待首个快照
  std::string selected_ssid_;             // 选中的网络名称
  WifiSecurity selected_security_ = WifiSecurity::Open; // 选中网络的加密类型
  Property<bool> has_selection_ {false};  // 是否选中网络
  std::string password_;                  // 输入中的密码，不写入日志
  bool reveal_ = false;                   // 是否显示密码明文
  bool symbols_ = false;                  // 是否处于符号键盘
  bool upper_ = false;                    // 是否输入大写字母
  bool connecting_ = false;               // 正在等待平台连接结果
  Scheduler::Handle connect_timer_;       // 连接请求的超时任务
  int connect_id_ = 0;                    // 最近一次提交的请求编号
  std::shared_ptr<bool> life_ = std::make_shared<bool>(true); // 延迟重建键盘的存活标记

  Property<std::string> current_title_;   // 当前连接标题
  Property<std::string> current_detail_;  // 当前 IP 或不可用说明
  Property<float> current_opacity_ {.42f}; // 当前连接图标透明度
  Property<std::string> refresh_text_ {"刷新列表"}; // 刷新按钮文字
  Property<std::string> list_hint_;       // 空列表提示
  Property<bool> show_rows_ {false};      // 显示网络列表
  Property<bool> show_empty_ {true};      // 显示空列表状态
  Property<bool> need_permission_ {false}; // 显示授予权限按钮
  Property<bool> wifi_disabled_ {false};  // 显示开启 Wi-Fi 按钮
  Property<std::vector<Row>> rows_;       // 网络列表行
  Property<std::string> selected_title_;  // 右侧标题
  Property<std::string> selected_subtitle_; // 右侧加密与连接说明
  Property<std::string> field_display_;   // 密码框文字
  Property<bool> field_empty_ {true};     // 密码框为空
  Property<std::string> reveal_text_ {"显示"}; // 明文切换按钮文字
  Property<std::string> note_text_;       // 普通反馈行
  Property<bool> note_visible_ {false};   // 显示普通反馈
  Property<std::string> error_text_;      // 错误反馈行
  Property<bool> error_visible_ {false};  // 显示错误反馈
  Property<bool> connect_enabled_ {false}; // 连接按钮是否可用
  Widget *detail_host_ = nullptr;         // 右侧详情容器
  Widget *keyboard_host_ = nullptr;       // 屏幕键盘容器
};

} // namespace deepal

namespace deepal {

/**
 * 清空容器中的子控件，删除由控件调度器延迟执行。
 * @param host 目标容器
 */
void clear_children(Widget &host) {
  std::vector<Widget *> children(host.children().begin(), host.children().end());
  for (auto *child : children) host.remove_widget(child);
}

/**
 * 按 WPA 口令规则校验输入；与 Kotlin WifiRules 保持一致。
 * @param security 加密类型
 * @param password 密码文本
 * @return 错误提示，空值表示通过
 */
std::string wifi_password_error(const WifiSecurity security, const std::string_view password) {
  if (security == WifiSecurity::Open) return {};
  if (security != WifiSecurity::Wpa2 && security != WifiSecurity::Wpa3) return "暂不支持此加密方式";
  const bool ascii = std::ranges::all_of(password, [](const unsigned char ch) { return ch >= 0x20 && ch <= 0x7e; });
  if (password.size() >= 8 && password.size() <= 63) return ascii ? std::string() : "密码只能包含英文、数字和常用符号";
  if (password.size() == 64) {
    const bool hex = std::ranges::all_of(password, [](const unsigned char ch) {
      return (ch >= '0' && ch <= '9') || (ch >= 'a' && ch <= 'f') || (ch >= 'A' && ch <= 'F');
    });
    return hex ? std::string() : "64 位密码只能包含十六进制字符";
  }
  return "密码长度应为 8–63 位";
}

/**
 * 加密类型对应的界面说明。
 * @param security 加密类型
 */
std::string wifi_security_label(const WifiSecurity security) {
  switch (security) {
    case WifiSecurity::Open: return "开放网络";
    case WifiSecurity::Wpa2: return "WPA2 加密";
    case WifiSecurity::Wpa3: return "WPA3 加密";
    case WifiSecurity::Unsupported: return "暂不支持此加密方式";
    case WifiSecurity::Connected: return "已连接";
  }
  return "未知加密";
}

/**
 * 截取密码末尾以便在固定宽度输入框中显示。
 * @param password 密码
 * @param reveal 是否显示明文
 */
std::string wifi_password_display(const std::string &password, const bool reveal) {
  if (password.empty()) return {};
  constexpr std::size_t kVisible = 24;
  const auto bullets = [](const std::size_t count) {
    constexpr std::string_view unit = "\xE2\x80\xA2"; // U+2022 圆点
    std::string text;
    text.reserve(count * unit.size());
    for (std::size_t index = 0; index < count; ++index) text.append(unit);
    return text;
  };
  if (password.size() <= kVisible) {
    return reveal ? password : bullets(password.size());
  }
  if (reveal) return "…" + password.substr(password.size() - (kVisible - 1));
  return "…" + bullets(kVisible - 1);
}

WifiPanel::WifiPanel(Widget *parent) : Widget(parent) {
  const auto section = [](std::string_view text, float size, bool bold) {
    return label(text, size, style::kInk, style::kInkDark, bold).content_align(Alignment::CenterLeft);
  };
  const auto current_card = [this] {
    return dsl::Border().fixed_size(580, 136).radius(28).background(style::fill()).padding(24, 0)(
    dsl::HBox(18)(
      icon("wifi", 46, style::kLink, style::kLinkDark).opacity(current_opacity_).vcenter(),
      dsl::VBox(2).flex(1).content_align(Alignment::CenterLeft)(
        label(current_title_, 32, style::kInk, style::kInkDark, true).height(48).content_align(Alignment::CenterLeft),
        label(current_detail_, 26, style::kSecondary, style::kSecondaryDark).height(36).content_align(Alignment::CenterLeft)
      )
    )
    ).take();
  };
  const auto refresh_button = [this] {
    return tap([this] { refresh(); }, dsl::Border().radius(24).background(style::fill())(
      label(refresh_text_, 26, style::kLink, style::kLinkDark, true).content_align(Alignment::Center)
    ), 24).fixed_size(196, 64).vcenter().take();
  };
  const auto empty_state = [this] {
    auto grant = tap([] { wifi().request_permission(); }, dsl::Border().radius(36).background(style::kPrimary)(
      label("授予权限", 28, 0xffffffff, 0xffffffff, true).content_align(Alignment::Center)
    ), 36).fixed_size(260, 72).hcenter().visible(need_permission_);
    auto enable = tap([] { wifi().enable(); }, dsl::Border().radius(36).background(style::kPrimary)(
      label("开启 Wi-Fi", 28, 0xffffffff, 0xffffffff, true).content_align(Alignment::Center)
    ), 36).fixed_size(260, 72).hcenter().visible(wifi_disabled_);
    return dsl::VBox(20).center()(
    icon("wifi", 92, style::kSecondary, style::kSecondaryDark).opacity(.72f).hcenter(),
    label(list_hint_, style::kCaption, style::kSecondary, style::kSecondaryDark).height(40).hcenter(),
      std::move(grant),
      std::move(enable)
    ).visible(show_empty_).take();
  };
  const auto list_area = [this, &empty_state] {
    auto list = dsl::LazyColumn(rows_)
      .item_height(104)
      .key([](const Row &row) { return row.ssid; })
      .item([this](const Row &row) { return network_row(row); })
      .fixed_size(580, 540)
      .visible(show_rows_);
    return dsl::Layers().fixed_size(580, 540)(std::move(list), empty_state()).take();
  };
  auto left = dsl::VBox(16).fixed_size(580, 820)(
    section("当前连接", style::kCaption, false).height(34).flex(0).take(),
    current_card(),
    dsl::HBox(16).height(64).flex(0)(
      section("附近网络", 32, true).flex(1).take(),
      refresh_button()
    ),
    list_area()
  );
  auto right = dsl::Layers().fixed_size(1012, 820).ref(detail_host_);
  dsl::HBox(32).fixed_size(1624, 820)(std::move(left), std::move(right)).mount(this);

  auto &service = wifi();
  // 任何一项相关状态变化都重新同步显示；属性值不变时不会触发，所以重复同步没有代价。
  const auto status = [this](auto &...props) {
    (bind(props, [this](const auto &) { update_status_text(); }), ...);
  };
  status(service.supported, service.enabled, service.permission, service.scanning, service.connected,
         service.location, service.current_ssid, service.current_ip, service.scan_message, refreshing_);
  bind(service.networks, [this](const std::vector<WifiNetwork> &) {
    rebuild_rows();
    update_selection_security();
    update_connection_note();
  });
  const auto selection = [this](auto &...props) {
    (bind(props, [this](const auto &) { update_selected_text(); }), ...);
  };
  selection(has_selection_, service.connected, service.current_ssid, service.connect_ssid, service.connect_state);
  bind(service.connect_state, [this](const int state) {
    on_connect_result(state);
    update_connection_note();
  });
  // 每轮快照送达都结束“正在刷新”，与各项的值是否变化无关。
  connect(service.published, [this] {
    refreshing_ = false;
  });

  const auto is_active = combine(shell().modal, shell().sheet, [](const bool modal, const Sheet sheet) {
    return modal && sheet == Sheet::Wifi;
  });
  bind(is_active, [this](const bool shown) {
    if (shown && !active_) {
      active_ = true;
      reset_session();
      refreshing_ = true;
    } else if (!shown) {
      active_ = false;
      password_.clear();
      reveal_ = false;
    }
  });
  update_status_text();
  rebuild_rows();
  rebuild_detail();
}

void WifiPanel::reset_session() {
  has_selection_ = false;
  selected_ssid_.clear();
  selected_security_ = WifiSecurity::Open;
  password_.clear();
  reveal_ = false;
  symbols_ = false;
  upper_ = false;
  connecting_ = false;
  connect_timer_ = {};
  clear_feedback();
  rebuild_rows();
  rebuild_detail();
}

void WifiPanel::on_connect_result(const int state) {
  if (!connecting_ || wifi().connect_id.get() != connect_id_ || wifi().connect_ssid.get() != selected_ssid_) {
    return;
  }
  const auto message = wifi().connect_message.get();
  if (state == 2) {
    connecting_ = false;
    connect_timer_ = {};
    note_text_ = message.empty() ? "已连接 " + selected_ssid_ : message;
    note_visible_ = true;
    error_visible_ = false;
    password_.clear();
    reveal_ = false;
  } else if (state == 3) {
    connecting_ = false;
    connect_timer_ = {};
    error_text_ = message.empty() ? "连接失败，请重试" : message;
    error_visible_ = true;
    note_visible_ = false;
  } else if (state == 1) {
    note_text_ = "正在连接 " + selected_ssid_ + "…";
    note_visible_ = true;
    error_visible_ = false;
  }
}

void WifiPanel::update_connection_note() {
  if (!has_selection_.get() || connecting_ || !error_text_.get().empty()) {
    return;
  }
  const auto &service = wifi();
  const bool current = service.connected.get()
    && (service.current_ssid.get() == selected_ssid_
        || (service.connect_state.get() == 2 && service.connect_ssid.get() == selected_ssid_));
  if (current) {
    note_text_ = "已连接 " + selected_ssid_;
    note_visible_ = true;
  } else if (note_visible_.get() && note_text_.get().starts_with("已连接 ")) {
    note_text_ = std::string();
    note_visible_ = false;
  }
}

void WifiPanel::update_selection_security() {
  if (!has_selection_.get()) {
    return;
  }
  const auto &networks = wifi().networks.get();
  const auto found = std::ranges::find_if(networks, [this](const WifiNetwork &network) {
    return network.ssid == selected_ssid_;
  });
  if (found != networks.end() && found->security != selected_security_) {
    selected_security_ = found->security;
    rebuild_detail();
  }
}

void WifiPanel::update_status_text() {
  update_current_text();
  update_list_state();
  update_selected_text();
}

void WifiPanel::update_current_text() {
  const auto &service = wifi();
  if (!service.supported.get()) {
    current_title_ = "此设备不支持 Wi-Fi";
    current_detail_ = "没有可用的无线网络服务";
    current_opacity_ = .42f;
    return;
  }
  if (!service.enabled.get()) {
    current_title_ = "Wi-Fi 已关闭";
    current_detail_ = "点按下方按钮尝试开启，或在系统设置中开启";
    current_opacity_ = .42f;
    return;
  }
  if (!service.permission.get()) {
    current_title_ = service.connected.get() ? "Wi-Fi 已连接" : "未连接";
    current_detail_ = "授予权限后读取网络名称和 IP 地址";
    current_opacity_ = service.connected.get() ? 1.f : .42f;
    return;
  }
  if (service.connected.get()) {
    current_title_ = service.current_ssid.get().empty() ? "Wi-Fi 已连接" : service.current_ssid.get();
    current_detail_ = service.current_ip.get().empty() ? "已连接 · 尚未分配 IP 地址" : "IP " + service.current_ip.get();
    current_opacity_ = 1.f;
    return;
  }
  current_title_ = "未连接";
  current_detail_ = "点按刷新扫描附近网络";
  current_opacity_ = .42f;
}

void WifiPanel::update_list_state() {
  const auto &service = wifi();
  const bool rows_visible = service.supported.get() && service.permission.get() && service.enabled.get()
    && !service.networks.get().empty();
  show_rows_ = rows_visible;
  show_empty_ = !rows_visible;
  need_permission_ = service.supported.get() && !service.permission.get();
  wifi_disabled_ = service.supported.get() && service.permission.get() && !service.enabled.get();
  list_hint_ = list_hint();
  refresh_text_ = (service.scanning.get() || refreshing_.get()) ? "正在刷新…" : "刷新列表";
}

std::string WifiPanel::list_hint() const {
  const auto &service = wifi();
  const auto scan = service.scan_message.get();
  if (!service.supported.get()) {
    return "此设备不支持 Wi-Fi 管理";
  }
  if (!service.permission.get()) {
    return scan.empty() ? "需要附近设备与定位权限" : scan;
  }
  if (!service.enabled.get()) {
    return scan.empty() ? "Wi-Fi 已关闭" : scan;
  }
  if (refreshing_.get() || service.scanning.get()) {
    return "正在搜索附近网络…";
  }
  if (!scan.empty()) {
    return scan;
  }
  return "未发现附近网络，点按刷新重试";
}

void WifiPanel::update_selected_text() {
  if (!has_selection_.get()) {
    selected_title_ = std::string();
    selected_subtitle_ = std::string();
    return;
  }
  selected_title_ = selected_ssid_;
  auto subtitle = wifi_security_label(selected_security_);
  const auto &service = wifi();
  const bool current = service.connected.get()
    && (service.current_ssid.get() == selected_ssid_
        || (service.connect_state.get() == 2 && service.connect_ssid.get() == selected_ssid_));
  if (current && selected_security_ != WifiSecurity::Connected) {
    subtitle += " · 已连接";
  }
  selected_subtitle_ = std::move(subtitle);
}

void WifiPanel::rebuild_rows() {
  std::vector<Row> next;
  const auto &service = wifi();
  if (service.supported.get() && service.permission.get() && service.enabled.get()) {
    next.reserve(service.networks.get().size());
    for (const auto &network : service.networks.get()) {
      next.push_back({network.ssid, network.level, network.security, network.connected,
                      has_selection_.get() && network.ssid == selected_ssid_});
    }
  }
  if (rows_.get() != next) {
    rows_ = std::move(next);
  }
}

void WifiPanel::clear_feedback() {
  note_text_ = std::string();
  note_visible_ = false;
  error_text_ = std::string();
  error_visible_ = false;
}

void WifiPanel::update_password_view() {
  field_display_ = wifi_password_display(password_, reveal_);
  field_empty_ = password_.empty();
  reveal_text_ = reveal_ ? "隐藏" : "显示";
  bool valid = true;
  if (selected_security_ != WifiSecurity::Open && selected_security_ != WifiSecurity::Unsupported
      && selected_security_ != WifiSecurity::Connected) {
    valid = wifi_password_error(selected_security_, password_).empty();
    if (!valid && !password_.empty()) {
      error_text_ = wifi_password_error(selected_security_, password_);
      error_visible_ = true;
      note_visible_ = false;
    }
  }
  connect_enabled_ = has_selection_.get() && selected_security_ != WifiSecurity::Unsupported
    && selected_security_ != WifiSecurity::Connected && !connecting_ && valid;
}

void WifiPanel::refresh() {
  if (!active_) {
    return;
  }
  refreshing_ = true;
  update_status_text();
  wifi().refresh();
}

void WifiPanel::select_network(const std::string &ssid, const WifiSecurity security) {
  if (has_selection_.get() && selected_ssid_ == ssid) return;
  selected_ssid_ = ssid;
  selected_security_ = security;
  has_selection_ = true;
  password_.clear();
  reveal_ = false;
  symbols_ = false;
  upper_ = false;
  connecting_ = false;
  connect_timer_ = {};
  clear_feedback();
  rebuild_rows();
  rebuild_detail();
  update_password_view();
  update_selected_text();
  if (wifi().connected.get() && wifi().current_ssid.get() == selected_ssid_) {
    note_text_ = "已连接 " + selected_ssid_;
    note_visible_ = true;
  }
}

void WifiPanel::deselect() {
  has_selection_ = false;
  selected_ssid_.clear();
  selected_security_ = WifiSecurity::Open;
  password_.clear();
  reveal_ = false;
  symbols_ = false;
  upper_ = false;
  connecting_ = false;
  connect_timer_ = {};
  clear_feedback();
  rebuild_rows();
  rebuild_detail();
  update_password_view();
}

void WifiPanel::press_character(const std::string_view text) {
  if (!has_selection_.get() || connecting_ || selected_security_ == WifiSecurity::Open
      || selected_security_ == WifiSecurity::Unsupported
      || selected_security_ == WifiSecurity::Connected) return;
  if (password_.size() + text.size() > 64) return;
  password_.append(text);
  clear_feedback();
  update_password_view();
}

void WifiPanel::press_backspace() {
  if (!has_selection_.get() || connecting_ || password_.empty()) return;
  password_.pop_back();
  clear_feedback();
  update_password_view();
}

void WifiPanel::toggle_upper() {
  if (connecting_ || symbols_) return;
  upper_ = !upper_;
  const std::weak_ptr<bool> alive = life_;
  dispatcher.post([this, alive] {
    if (!alive.expired()) rebuild_keyboard();
  });
}

void WifiPanel::toggle_symbols() {
  if (connecting_) return;
  symbols_ = !symbols_;
  upper_ = false;
  const std::weak_ptr<bool> alive = life_;
  dispatcher.post([this, alive] {
    if (!alive.expired()) rebuild_keyboard();
  });
}

void WifiPanel::toggle_reveal() {
  if (!has_selection_.get() || connecting_) return;
  reveal_ = !reveal_;
  update_password_view();
}

void WifiPanel::submit_connect() {
  if (!active_ || !has_selection_.get() || connecting_) return;
  if (selected_security_ == WifiSecurity::Unsupported
      || selected_security_ == WifiSecurity::Connected) return;
  const auto error = wifi_password_error(selected_security_, password_);
  if (!error.empty()) {
    error_text_ = error;
    error_visible_ = true;
    note_visible_ = false;
    return;
  }
  connecting_ = true;
  connect_id_++;
  clear_feedback();
  note_text_ = "正在连接 " + selected_ssid_ + "…";
  note_visible_ = true;
  update_password_view();
  // 平台迟迟不给结果时提示重试；收到结果即取消。
  connect_timer_ = scheduler().after(kWifiConnectTimeout, [this] {
    if (!connecting_) {
      return;
    }
    connecting_ = false;
    error_text_ = "连接请求超时，请重试";
    error_visible_ = true;
    note_visible_ = false;
    update_password_view();
  });
  wifi().connect(selected_ssid_, selected_security_, password_, connect_id_);
}

dsl::Create WifiPanel::signal_bars(const int level) {
  constexpr float kHeights[] = {10.f, 16.f, 22.f, 28.f};
  std::vector<dsl::Create> bars;
  bars.reserve(4);
  for (int index = 0; index < 4; ++index) {
    const auto fill = appearance().dark.map([index, level](const bool dark) {
      if (index < level) return dark ? style::kInkDark : style::kInk;
      return dark ? 0x33dceaffu : 0x1f1c3047u;
    });
    bars.push_back(
      dsl::Border().background(fill).radius(2).fixed_size(6, kHeights[index])
        .valignment(layout::VerticalAlignment::Bottom).take()
    );
  }
  return dsl::HBox(3).fixed_size(40, 36).padding(Insets(3, 0, 4, 0)).vcenter()(std::move(bars)).take();
}

dsl::Create WifiPanel::network_row(const Row &row) {
  const bool highlight = row.selected || row.connected;
  const auto background = tone(highlight ? 0x24115fccu : 0u, highlight ? 0x3377baffu : 0u);
  std::string caption = wifi_security_label(row.security);
  if (row.connected && row.security != WifiSecurity::Connected) caption += " · 已连接";
  const auto name_color = highlight ? style::kLink : style::kInk;
  const auto name_color_dark = highlight ? style::kLinkDark : style::kInkDark;
  return tap(
           [this, ssid = row.ssid, security = row.security] { select_network(ssid, security); },
           dsl::Border().radius(24).background(background).padding(20, 0)(
             dsl::HBox(16)(
               signal_bars(row.level),
               dsl::VBox(2).flex(1).content_align(Alignment::CenterLeft)(
                 label(row.ssid, 30, name_color, name_color_dark, row.selected || row.connected)
                   .height(44).content_align(Alignment::CenterLeft),
                 label(caption, style::kCaption, style::kSecondary, style::kSecondaryDark)
                   .height(34).content_align(Alignment::CenterLeft)
               ),
               icon(row.security == WifiSecurity::Open ? "unlock" : "lock", 28,
                    style::kSecondary, style::kSecondaryDark).vcenter()
             )
           ),
           24
         )
    .margin(Insets(0, 0, 0, 8)).take();
}

dsl::Create WifiPanel::detail_header() {
  return dsl::VBox(2).height(80).flex(0)(
    label(selected_title_, 38, style::kInk, style::kInkDark, true).height(48).content_align(Alignment::CenterLeft),
    label(selected_subtitle_, 26, style::kSecondary, style::kSecondaryDark).height(30).content_align(Alignment::CenterLeft)
  ).take();
}

dsl::Create WifiPanel::password_field() {
  return dsl::HBox(12).height(84).flex(0)(
    dsl::Border().flex(1).radius(24).background(style::fill()).padding(24, 0)(
      dsl::Layers()(
        label(field_display_, 34, style::kInk, style::kInkDark).content_align(Alignment::CenterLeft).visible(!field_empty_),
        label("输入密码", 32, style::kSecondary, style::kSecondaryDark).content_align(Alignment::CenterLeft).visible(field_empty_)
      )
    ),
    tap([this] { toggle_reveal(); }, dsl::Border().radius(24).background(style::fill())(
      label(reveal_text_, 26, style::kLink, style::kLinkDark, true).content_align(Alignment::Center)
    ), 24).fixed_size(136, 84).vcenter()
  ).take();
}

dsl::Create WifiPanel::feedback_row() {
  return dsl::Layers().height(32).flex(0)(
    label(note_text_, 26, style::kSecondary, style::kSecondaryDark)
      .content_align(Alignment::CenterLeft).visible(note_visible_),
    label(error_text_, 26, 0xffb42333, 0xffff8a9d)
      .content_align(Alignment::CenterLeft).visible(error_visible_)
  ).take();
}

dsl::Create WifiPanel::action_row(const bool with_cancel) {
  const auto background = combine(connect_enabled_, appearance().dark, [](const bool enabled, const bool dark) {
    if (!enabled) return dark ? 0x1ebec8deu : 0x1a516b8fu;
    return 0xff115fccu;
  });
  const auto foreground = combine(connect_enabled_, appearance().dark, [](const bool enabled, const bool dark) {
    if (!enabled) return dark ? style::kSecondaryDark : style::kSecondary;
    return 0xffffffffu;
  });
  auto connect = tap([this] { submit_connect(); }, dsl::Border().radius(36).background(background)(
    label_colored("连接", 30, foreground, true).content_align(Alignment::Center)
  ), 36).fixed_size(260, 84).vcenter().enabled(connect_enabled_);
  std::vector<dsl::Create> items;
  if (with_cancel) {
    items.push_back(tap([this] { deselect(); }, dsl::Border().radius(36).background(style::fill())(
      label("取消", 30, style::kInk, style::kInkDark, true).content_align(Alignment::Center)
    ), 36).fixed_size(200, 84).vcenter().take());
  }
  items.push_back(dsl::VBox().flex(1).take());
  items.push_back(std::move(connect).take());
  return dsl::HBox(16).height(84).flex(0)(std::move(items)).take();
}

dsl::Create WifiPanel::key_button(
  const std::string_view text,
  const float width,
  std::function<void()> click,
  const bool active,
  const float size
) {
  const auto background = active ? tone(0x24115fccu, 0x3377baffu) : tone(0x1a516b8fu, 0x1ebec8deu);
  const auto ink = active ? style::kLink : style::kInk;
  const auto ink_dark = active ? style::kLinkDark : style::kInkDark;
  return tap(
           std::move(click),
           dsl::Border().radius(18).background(background)(
             label(text, size, ink, ink_dark).content_align(Alignment::Center)
           ),
           18
         )
    .fixed_size(width, 88).take();
}

void WifiPanel::rebuild_keyboard() {
  if (keyboard_host_ == nullptr) return;
  clear_children(*keyboard_host_);
  if (!symbols_) {
    // 字母键盘
    add_key_row(
      key_button(upper_ ? "Q" : "q", 88, [this] { press_character(upper_ ? "Q" : "q"); }),
      key_button(upper_ ? "W" : "w", 88, [this] { press_character(upper_ ? "W" : "w"); }),
      key_button(upper_ ? "E" : "e", 88, [this] { press_character(upper_ ? "E" : "e"); }),
      key_button(upper_ ? "R" : "r", 88, [this] { press_character(upper_ ? "R" : "r"); }),
      key_button(upper_ ? "T" : "t", 88, [this] { press_character(upper_ ? "T" : "t"); }),
      key_button(upper_ ? "Y" : "y", 88, [this] { press_character(upper_ ? "Y" : "y"); }),
      key_button(upper_ ? "U" : "u", 88, [this] { press_character(upper_ ? "U" : "u"); }),
      key_button(upper_ ? "I" : "i", 88, [this] { press_character(upper_ ? "I" : "i"); }),
      key_button(upper_ ? "O" : "o", 88, [this] { press_character(upper_ ? "O" : "o"); }),
      key_button(upper_ ? "P" : "p", 88, [this] { press_character(upper_ ? "P" : "p"); })
    );
    add_key_row(
      key_button(upper_ ? "A" : "a", 88, [this] { press_character(upper_ ? "A" : "a"); }),
      key_button(upper_ ? "S" : "s", 88, [this] { press_character(upper_ ? "S" : "s"); }),
      key_button(upper_ ? "D" : "d", 88, [this] { press_character(upper_ ? "D" : "d"); }),
      key_button(upper_ ? "F" : "f", 88, [this] { press_character(upper_ ? "F" : "f"); }),
      key_button(upper_ ? "G" : "g", 88, [this] { press_character(upper_ ? "G" : "g"); }),
      key_button(upper_ ? "H" : "h", 88, [this] { press_character(upper_ ? "H" : "h"); }),
      key_button(upper_ ? "J" : "j", 88, [this] { press_character(upper_ ? "J" : "j"); }),
      key_button(upper_ ? "K" : "k", 88, [this] { press_character(upper_ ? "K" : "k"); }),
      key_button(upper_ ? "L" : "l", 88, [this] { press_character(upper_ ? "L" : "l"); })
    );
    add_key_row(
      key_button("大写", 140, [this] { toggle_upper(); }, upper_, 28),
      key_button(upper_ ? "Z" : "z", 88, [this] { press_character(upper_ ? "Z" : "z"); }),
      key_button(upper_ ? "X" : "x", 88, [this] { press_character(upper_ ? "X" : "x"); }),
      key_button(upper_ ? "C" : "c", 88, [this] { press_character(upper_ ? "C" : "c"); }),
      key_button(upper_ ? "V" : "v", 88, [this] { press_character(upper_ ? "V" : "v"); }),
      key_button(upper_ ? "B" : "b", 88, [this] { press_character(upper_ ? "B" : "b"); }),
      key_button(upper_ ? "N" : "n", 88, [this] { press_character(upper_ ? "N" : "n"); }),
      key_button(upper_ ? "M" : "m", 88, [this] { press_character(upper_ ? "M" : "m"); }),
      key_button("删除", 140, [this] { press_backspace(); }, false, 28)
    );
    add_key_row(
      key_button("符号", 168, [this] { toggle_symbols(); }, false, 28),
      key_button("空格", 756, [this] { press_character(" "); }, false, 28)
    );
    return;
  }
  // 数字与符号键盘
  add_key_row(
    key_button("1", 88, [this] { press_character("1"); }),
    key_button("2", 88, [this] { press_character("2"); }),
    key_button("3", 88, [this] { press_character("3"); }),
    key_button("4", 88, [this] { press_character("4"); }),
    key_button("5", 88, [this] { press_character("5"); }),
    key_button("6", 88, [this] { press_character("6"); }),
    key_button("7", 88, [this] { press_character("7"); }),
    key_button("8", 88, [this] { press_character("8"); }),
    key_button("9", 88, [this] { press_character("9"); }),
    key_button("0", 88, [this] { press_character("0"); })
  );
  add_key_row(
    key_button("!", 88, [this] { press_character("!"); }),
    key_button("@", 88, [this] { press_character("@"); }),
    key_button("#", 88, [this] { press_character("#"); }),
    key_button("$", 88, [this] { press_character("$"); }),
    key_button("%", 88, [this] { press_character("%"); }),
    key_button("^", 88, [this] { press_character("^"); }),
    key_button("&", 88, [this] { press_character("&"); }),
    key_button("*", 88, [this] { press_character("*"); }),
    key_button("(", 88, [this] { press_character("("); }),
    key_button(")", 88, [this] { press_character(")"); })
  );
  add_key_row(
    key_button("-", 88, [this] { press_character("-"); }),
    key_button("_", 88, [this] { press_character("_"); }),
    key_button("=", 88, [this] { press_character("="); }),
    key_button("+", 88, [this] { press_character("+"); }),
    key_button("[", 88, [this] { press_character("["); }),
    key_button("]", 88, [this] { press_character("]"); }),
    key_button("{", 88, [this] { press_character("{"); }),
    key_button("}", 88, [this] { press_character("}"); }),
    key_button(";", 88, [this] { press_character(";"); }),
    key_button(":", 88, [this] { press_character(":"); })
  );
  add_key_row(
    key_button("`", 88, [this] { press_character("`"); }),
    key_button("'", 88, [this] { press_character("'"); }),
    key_button("\"", 88, [this] { press_character("\""); }),
    key_button(",", 88, [this] { press_character(","); }),
    key_button(".", 88, [this] { press_character("."); }),
    key_button("/", 88, [this] { press_character("/"); }),
    key_button("\\", 88, [this] { press_character("\\"); }),
    key_button("|", 88, [this] { press_character("|"); }),
    key_button("~", 88, [this] { press_character("~"); }),
    key_button("?", 88, [this] { press_character("?"); })
  );
  add_key_row(
    key_button("ABC", 168, [this] { toggle_symbols(); }, false, 28),
    key_button("空格", 580, [this] { press_character(" "); }, false, 28),
    key_button("删除", 168, [this] { press_backspace(); }, false, 28)
  );
}

void WifiPanel::rebuild_detail() {
  if (detail_host_ == nullptr) return;
  clear_children(*detail_host_);
  keyboard_host_ = nullptr;
  if (!has_selection_.get()) {
    dsl::mount_into(*detail_host_, dsl::Layers().fixed_size(1012, 820)(
      dsl::VBox(24).center()(
        icon("wifi", 120, style::kSecondary, style::kSecondaryDark).opacity(.72f).hcenter(),
        label("选择一个网络", 40, style::kInk, style::kInkDark, true).height(60).hcenter(),
        label("点按左侧网络，输入密码即可连接", 28, style::kSecondary, style::kSecondaryDark).height(44).hcenter()
      )
    ));
    return;
  }
  update_selected_text();
  if (selected_security_ == WifiSecurity::Unsupported) {
    dsl::mount_into(*detail_host_, dsl::VBox(14).fixed_size(1012, 820)(
      detail_header(),
      dsl::Border().radius(28).background(style::fill()).padding(28, 0).height(120).flex(0)(
        label("此网络使用暂不支持的加密方式，请选择其他网络。", 28, style::kSecondary, style::kSecondaryDark)
          .content_align(Alignment::CenterLeft)
      ),
      dsl::VBox().flex(1),
      tap([this] { deselect(); }, dsl::Border().radius(36).background(style::fill())(
        label("返回", 30, style::kInk, style::kInkDark, true).content_align(Alignment::Center)
      ), 36).fixed_size(260, 84).vcenter().hcenter()
    ));
    return;
  }
  if (selected_security_ == WifiSecurity::Open) {
    dsl::mount_into(*detail_host_, dsl::VBox(14).fixed_size(1012, 820)(
      detail_header(),
      dsl::Border().radius(28).background(style::fill()).padding(28, 0).height(120).flex(0)(
        dsl::HBox(18)(
          icon("unlock", 40, style::kSecondary, style::kSecondaryDark).vcenter(),
          label("这是一个开放网络，无需密码，点按连接即可加入。", 28, style::kSecondary, style::kSecondaryDark)
            .content_align(Alignment::CenterLeft)
        )
      ),
      dsl::VBox().flex(1),
      action_row(true)
    ));
    update_password_view();
    return;
  }
  if (selected_security_ == WifiSecurity::Connected) {
    dsl::mount_into(*detail_host_, dsl::VBox(14).fixed_size(1012, 820)(
      detail_header(),
      dsl::Border().radius(28).background(style::fill()).padding(28, 0).height(120).flex(0)(
        dsl::HBox(18)(
          icon("wifi", 40, style::kSecondary, style::kSecondaryDark).vcenter(),
          label("当前已连接此网络，无需再次输入密码。", 28, style::kSecondary, style::kSecondaryDark)
            .content_align(Alignment::CenterLeft)
        )
      ),
      dsl::VBox().flex(1),
      tap([this] { deselect(); }, dsl::Border().radius(36).background(style::fill())(
        label("返回", 30, style::kInk, style::kInkDark, true).content_align(Alignment::Center)
      ), 36).fixed_size(260, 84).vcenter().hcenter()
    ));
    update_password_view();
    return;
  }
  dsl::mount_into(*detail_host_, dsl::VBox(12).fixed_size(1012, 820)(
    detail_header(),
    password_field(),
    feedback_row(),
    dsl::VBox(8).hcenter().flex(0).ref(keyboard_host_),
    dsl::VBox().flex(1),
    action_row(true)
  ));
  update_password_view();
  rebuild_keyboard();
}

} // namespace deepal
