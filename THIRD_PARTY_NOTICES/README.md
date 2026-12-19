# 第三方组件说明

- `android/third_party/adb/arm64-v8a/libadb.so`、`android/third_party/adb/x86_64/libadb.so`：取自 deepal-toolbox 随包的 LADB 预编译原生 ADB 二进制（上游 <https://github.com/tytydraco/LADB>，固定提交 `e11b862cb4a984c6b3eccadf765b1e4dc2ab9cdd`），按 Apache License 2.0 分发；其上游原生包静态包含 `libusb`（LGPL-2.1 边界），许可证与 Google platform-tools 声明见同目录文本。
- 本项目只使用该二进制的本机回环 ADB 传输能力（`server`、`connect`、`pair`、`shell`），不修改二进制。
