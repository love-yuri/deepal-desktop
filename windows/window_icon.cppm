export module deepal.windows.window_icon;

import win32;
import yuri.platform;

namespace deepal {

/**
 * 按主窗所在显示器的 DPI，从可执行文件的图标组选择标题栏和任务切换图标。
 * @param handle 已创建的 Win32 主窗及其模块句柄
 */
export void set_window_icon(const yuri::platform::NativeWindowHandle &handle) {
  // 现有 win32 模块尚未导出 LoadImageW，沿用平台层的动态加载方式。
  using LoadImageFn = win32::HANDLE(__stdcall *)(
    win32::HINSTANCE, win32::LPCWSTR, win32::UINT, int, int, win32::UINT
  );
  const auto user32 = win32::GetModuleHandleW(L"user32.dll");
  const auto load_image =
    reinterpret_cast<LoadImageFn>(win32::GetProcAddress(user32, "LoadImageW"));
  if (!load_image) {
    return;
  }

  constexpr win32::UINT kImageIcon = 1;                 // 从资源中加载图标
  constexpr win32::UINT kLrShared = 0x8000;             // 共享图标由系统管理
  constexpr win32::UINT kWmSetIcon = 0x0080;            // 设置窗口图标
  constexpr win32::WPARAM kIconSmall = 0, kIconBig = 1; // 标题栏与任务切换
  constexpr int kSmCxSmIcon = 49, kSmCxIcon = 11;       // 小图标和大图标的系统宽度
  const auto instance = static_cast<win32::HINSTANCE>(handle.instance);
  const auto window = static_cast<win32::HWND>(handle.window);
  const auto dpi = win32::GetDpiForWindow(window);
  const auto set_icon = [&](const win32::WPARAM type, const int metric) {
    const int size = win32::GetSystemMetricsForDpi(metric, dpi);
    if (const auto icon = load_image(instance, L"DEEPAL_ICON", kImageIcon, size, size, kLrShared)) {
      win32::SendMessageW(window, kWmSetIcon, type, reinterpret_cast<win32::LPARAM>(icon));
    }
  };
  set_icon(kIconSmall, kSmCxSmIcon);
  set_icon(kIconBig, kSmCxIcon);
}

} // namespace deepal
