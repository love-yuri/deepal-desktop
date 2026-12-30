#include <android/dlext.h>
#include <android/log.h>
#include <atomic>
#include <cerrno>
#include <cstring>
#include <dlfcn.h>
#include <elf.h>
#include <fcntl.h>
#include <jni.h>
#include <link.h>
#include <linux/audit.h>
#include <linux/filter.h>
#include <linux/seccomp.h>
#include <mutex>
#include <signal.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string>
#include <sys/mman.h>
#include <sys/prctl.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <sys/ucontext.h>
#include <algorithm>
#include <thread>
#include <vector>
#include <dirent.h>
#include <glob.h>
#include <limits.h>
#include <unistd.h>

//
// 桌面宿主的进程级辅助库。合并包沿用了高德的包名但换成了桌面的签名，高德自带的安全 SDK
// （阿里 SecurityGuard）会从多个角度读取自身签名与 APK，任何一个角度看到"不是原版"就主动崩溃。
// 这个库负责让所有读取路径看到原版：
// 1. 放行隐藏接口：被加载的那一刻，在一条没有 Java 调用帧的线程里调用 VMRuntime。
// 2. APK 路径重定向（导入表）：安全库经 libc 打开真实 APK 的调用改为打开随包携带的原版副本。
//    安全库会绕过自己的导入表直接调用 libc 函数（如 fopen64），由 libc 内部再调 open，
//    所以 libc 自己的导入表也要钩，是否重定向按调用链判定。
// 3. APK 路径重定向（裸系统调用）：安全库还用自带的 svc 指令直接发系统调用，导入表钩子拦不住。
//    用 seccomp 过滤器按指令地址识别来自安全库代码段的文件类系统调用，让内核向该线程发 SIGSYS；
//    处理函数把路径换成原版副本，代为执行并改写返回值。不改安全库的代码与导入表，也不改 TracerPid。
//

namespace deepal_host {

constexpr char kLogTag[] = "DeepalHost"; // 日志标签

/** 真实 APK 路径与原版副本路径；副本路径为空时所有钩子原样放行。 */
struct Redirect {
  std::mutex lock;      // 保护下面两个字段
  std::string real_apk; // 当前安装的 base.apk 绝对路径
  std::string pristine; // 原版 APK 副本的绝对路径
};

Redirect redirect;                  // 进程内唯一的重定向状态
std::atomic<bool> scanning = false; // 正在扫描模块，防止 dlopen 钩子重入

/**
 * 重定向状态的定长副本，供 SIGSYS 处理函数读取：处理函数里不能加锁、不能分配内存。
 * 写入方先清 ready 再复制，读方只在 ready 为真时使用。
 */
struct RawRedirect {
  std::atomic<bool> ready { false };
  char real[PATH_MAX] {};     // 真实 APK 绝对路径
  char pristine[PATH_MAX] {}; // 原版副本绝对路径
  size_t real_size = 0;
  size_t pristine_size = 0;
};

RawRedirect raw_redirect;

int openat_hook(int, const char *, int, ...);      // openat 的替代
int open_hook(const char *, int, ...);             // open 的替代
int open_2_hook(const char *, int);                // __open_2 的替代（fortify 后的两参数 open）
int openat_2_hook(int, const char *, int);         // __openat_2 的替代
int open_real_hook(const char *, int, ...);        // __open_real 的替代
int openat_real_hook(int, const char *, int, ...); // __openat_real 的替代
FILE *fopen_hook(const char *, const char *);      // fopen 的替代
int stat_hook(const char *, struct stat *);        // stat 的替代
int lstat_hook(const char *, struct stat *);       // lstat 的替代
int fstatat_hook(int, const char *, struct stat *, int);    // fstatat 的替代
int access_hook(const char *, int);                         // access 的替代
int faccessat_hook(int, const char *, int, int);            // faccessat 的替代
DIR *opendir_hook(const char *);                            // opendir 的替代
ssize_t readlink_hook(const char *, char *, size_t);        // readlink 的替代
ssize_t readlinkat_hook(int, const char *, char *, size_t); // readlinkat 的替代
long syscall_hook(long, ...);         // syscall 的替代，翻译其中的文件类系统调用
void *dlopen_hook(const char *, int); // dlopen 的替代
void *dlopen_ext_hook(const char *, int, const android_dlextinfo *); // android_dlopen_ext 的替代
void scan_modules();                                                 // 扫描已加载模块并修补导入表

/** 需要替换的导入符号：名字、替代函数、保存原始函数的位置、是否只用于触发重扫。 */
struct Hook {
  const char *name;  // 导入符号名
  void *replacement; // 替代函数
  void **original;   // 保存原始函数的位置
  bool loader;       // dlopen 类：只为在新库加载后触发重扫，系统库也装
};

int (*real_openat)(int, const char *, int, ...) = nullptr;
int (*real_open)(const char *, int, ...) = nullptr;
int (*real_open_2)(const char *, int) = nullptr;
int (*real_openat_2)(int, const char *, int) = nullptr;
int (*real_open_real)(const char *, int, ...) = nullptr;
int (*real_openat_real)(int, const char *, int, ...) = nullptr;
FILE *(*real_fopen)(const char *, const char *) = nullptr;
int (*real_stat)(const char *, struct stat *) = nullptr;
int (*real_lstat)(const char *, struct stat *) = nullptr;
int (*real_fstatat)(int, const char *, struct stat *, int) = nullptr;
int (*real_access)(const char *, int) = nullptr;
int (*real_faccessat)(int, const char *, int, int) = nullptr;
DIR *(*real_opendir)(const char *) = nullptr;
ssize_t (*real_readlink)(const char *, char *, size_t) = nullptr;
ssize_t (*real_readlinkat)(int, const char *, char *, size_t) = nullptr;
long (*real_syscall)(long, ...) = nullptr;
void *(*real_dlopen)(const char *, int) = nullptr;
void *(*real_dlopen_ext)(const char *, int, const android_dlextinfo *) = nullptr;

/**
 * 动态链接器的内部入口，多带一个"原始调用者地址"参数。libdl 的 dlopen / android_dlopen_ext
 * 只是取出自己的返回地址（调用者）再转调它们。钩子必须走这两个入口并传入钩子的返回地址：
 * 直接调 real_dlopen 的话，链接器看到的是钩子所在的 libdeepal_host.so，会按它所属的
 * 应用命名空间（classloader-namespace）去校验路径，导致 libEGL 加载 /vendor/lib64/egl 下的
 * 厂商驱动被拒绝（eglInitialize 失败，桌面与 hwui 都起不来）。
 */
void *(*loader_dlopen)(const char *, int, const void *) = nullptr;
void *(*loader_dlopen_ext)(const char *, int, const android_dlextinfo *, const void *) = nullptr;

Hook hooks[] = {
  { "openat", (void *)openat_hook, (void **)&real_openat, false },
  { "open", (void *)open_hook, (void **)&real_open, false },
  { "open64", (void *)open_hook, (void **)&real_open, false },
  { "__open_2", (void *)open_2_hook, (void **)&real_open_2, false },
  { "__openat_2", (void *)openat_2_hook, (void **)&real_openat_2, false },
  { "__open_real", (void *)open_real_hook, (void **)&real_open_real, false },
  { "__openat_real", (void *)openat_real_hook, (void **)&real_openat_real, false },
  { "fopen", (void *)fopen_hook, (void **)&real_fopen, false },
  { "fopen64", (void *)fopen_hook, (void **)&real_fopen, false },
  { "stat", (void *)stat_hook, (void **)&real_stat, false },
  { "stat64", (void *)stat_hook, (void **)&real_stat, false },
  { "lstat", (void *)lstat_hook, (void **)&real_lstat, false },
  { "fstatat", (void *)fstatat_hook, (void **)&real_fstatat, false },
  { "fstatat64", (void *)fstatat_hook, (void **)&real_fstatat, false },
  { "access", (void *)access_hook, (void **)&real_access, false },
  { "faccessat", (void *)faccessat_hook, (void **)&real_faccessat, false },
  { "opendir", (void *)opendir_hook, (void **)&real_opendir, false },
  { "readlink", (void *)readlink_hook, (void **)&real_readlink, false },
  { "readlinkat", (void *)readlinkat_hook, (void **)&real_readlinkat, false },
  { "syscall", (void *)syscall_hook, (void **)&real_syscall, false },
  { "dlopen", (void *)dlopen_hook, (void **)&real_dlopen, true },
  { "android_dlopen_ext", (void *)dlopen_ext_hook, (void **)&real_dlopen_ext, true },
};
constexpr int kHookCount = static_cast<int>(sizeof(hooks) / sizeof(hooks[0]));

/** 一段可执行代码的地址范围。 */
struct Range {
  uintptr_t begin; // 起始地址（含）
  uintptr_t end;   // 结束地址（不含）
};

std::mutex range_lock;               // 保护下面三个列表
std::vector<Range> security_ranges;  // 已发现的安全库代码段
std::vector<Range> covered_ranges;   // 已写入 seccomp 过滤器的代码段
std::vector<Range> exempt_ranges;    // 已发现的必须读真实安装包的模块代码段
Range exempt_snapshot[24];           // exempt_ranges 的只读快照
std::atomic<int> exempt_count { 0 }; // 快照里的段数

/** 判断一个已加载模块是不是高德自带的安全库：它的裸系统调用要截获。 */
bool is_security_module(const char *name) {
  return strstr(name, "sgmain") != nullptr || strstr(name, "APSE") != nullptr
         || strstr(name, "security") != nullptr;
}

/**
 * 判断一个已加载模块是否必须继续读真实安装包：ART 读 dex，资源系统读 resources.arsc 与 assets。
 * 资源系统与 Java 的 ZipFile 共用 libziparchive，所以按两层调用链判断（见 translate_for）。
 */
bool is_exempt_module(const char *name) {
  return strncmp(name, "/apex/com.android.art/", 22) == 0
         || strstr(name, "libandroidfw.so") != nullptr
         || strstr(name, "libandroid_runtime.so") != nullptr;
}

/** 判断一个地址是否落在必须读真实安装包的模块里（无锁读快照）。 */
bool in_exempt_module(const void *address) {
  const auto value = reinterpret_cast<uintptr_t>(address);
  const int count = exempt_count.load(std::memory_order_acquire);
  for (int index = 0; index < count; ++index) {
    if (value >= exempt_snapshot[index].begin && value < exempt_snapshot[index].end) {
      return true;
    }
  }
  return false;
}

/** 登记一段安全库代码，供 seccomp 过滤器使用。 */
void add_security_range(const uintptr_t begin, const uintptr_t end) {
  std::lock_guard<std::mutex> guard(range_lock);
  if (std::none_of(security_ranges.begin(), security_ranges.end(), [begin](const Range &range) {
        return range.begin == begin;
      })) {
    security_ranges.push_back(Range { begin, end });
  }
}

/** 登记一段必须读真实安装包的代码，并刷新快照。 */
void add_exempt_range(const uintptr_t begin, const uintptr_t end) {
  std::lock_guard<std::mutex> guard(range_lock);
  if (std::any_of(exempt_ranges.begin(), exempt_ranges.end(), [begin](const Range &range) {
        return range.begin == begin;
      })) {
    return;
  }
  exempt_ranges.push_back(Range { begin, end });
  int count = 0;
  for (const Range &range : exempt_ranges) {
    if (count >= static_cast<int>(sizeof(exempt_snapshot) / sizeof(exempt_snapshot[0]))) {
      break;
    }
    exempt_snapshot[count++] = range;
  }
  exempt_count.store(count, std::memory_order_release);
}

/**
 * 判断一个路径是否指向当前安装的 APK。
 * @param path 待检查的路径
 * @return 是真实 APK（或其 zip 成员）时返回原版副本路径，否则返回空指针
 */
const char *translate(const char *path) {
  if (path == nullptr) {
    return nullptr;
  }
  std::lock_guard<std::mutex> guard(redirect.lock);
  if (redirect.pristine.empty() || redirect.real_apk.empty()) {
    return nullptr;
  }
  const size_t size = redirect.real_apk.size();
  if (strncmp(path, redirect.real_apk.c_str(), size) == 0) {
    const char next = path[size];
    if (next == '\0' || next == '!') {
      return redirect.pristine.c_str();
    }
    return nullptr;
  }
  // 安全库会先打开 APK 所在目录，再用相对名 base.apk 读取；相对名一律视为读 APK，
  // 重定向后的绝对路径会忽略目录句柄。
  const std::string name(path);
  if (
    name == "base.apk" || (name.size() > 10 && name.compare(name.size() - 10, 10, "/base.apk") == 0)
  ) {
    return redirect.pristine.c_str();
  }
  return nullptr;
}

/**
 * 判断一次文件访问是否该重定向：除 ART 与资源系统外，所有对真实 APK 的读取都改到原版副本。
 * 高德自带的各个安全库读取 APK 的方式五花八门：经自己的导入表、绕过导入表直接调 libc 函数（如
 * fopen64， 由 libc 内部再调 open）、经 Java 文件 API（真正打开发生在 libjavacore/libziparchive
 * 等框架库里），
 * 所以不能按"谁在调用"放行，只能按调用链排除：直接调用方或再外一层落在必须读真实包的模块里才放行。
 * @param caller 直接调用方返回地址
 * @param outer 再外一层返回地址
 * @param path 被打开的路径
 * @return 需要重定向时返回原版副本路径，否则返回空指针
 */
const char *translate_for(const void *caller, const void *outer, const char *path) {
  if (in_exempt_module(caller) || in_exempt_module(outer)) {
    return nullptr;
  }
  return translate(path);
}

/**
 * 信号处理函数专用的路径翻译：只读定长副本，不加锁、不分配。
 * @param path 系统调用里的路径指针
 * @return 需要重定向时返回原版副本路径，否则返回空指针
 */
const char *raw_translate(const char *path) {
  if (path == nullptr || !raw_redirect.ready.load(std::memory_order_acquire)) {
    return nullptr;
  }
  const size_t size = raw_redirect.real_size;
  if (strncmp(path, raw_redirect.real, size) == 0 && (path[size] == '\0' || path[size] == '!')) {
    return raw_redirect.pristine;
  }
  const char *slash = strrchr(path, '/');
  const char *base = slash != nullptr ? slash + 1 : path;
  if (strcmp(base, "base.apk") == 0) {
    return raw_redirect.pristine;
  }
  return nullptr;
}

/**
 * 把 readlink 的结果从原版副本路径改回真实 APK 路径。
 * 安全库打开 APK 后会 readlink /proc/self/fd/N 比对实际指向与请求路径，不一致即判定打开被 hook。
 * @param length readlink 返回的长度
 * @param size 调用方缓冲区大小
 * @return 改写后的长度
 */
ssize_t conceal_redirect(char *buffer, const ssize_t length, const size_t size) {
  if (length <= 0 || buffer == nullptr || !raw_redirect.ready.load(std::memory_order_acquire)) {
    return length;
  }
  const size_t copy = raw_redirect.pristine_size;
  const size_t real = raw_redirect.real_size;
  if (static_cast<size_t>(length) < copy || memcmp(buffer, raw_redirect.pristine, copy) != 0) {
    return length;
  }
  // 副本路径之后只能是结尾或 zip 成员分隔符（"!"），避免误伤同前缀的其它文件。
  const char next = buffer[copy];
  if (next != '\0' && next != '!') {
    return length;
  }
  const size_t written = std::min(real, size);
  memcpy(buffer, raw_redirect.real, written);
  return static_cast<ssize_t>(written);
}

int openat_hook(const int dirfd, const char *path, const int flags, ...) {
  va_list args;
  va_start(args, flags);
  const mode_t mode = static_cast<mode_t>(va_arg(args, int));
  va_end(args);
  const char *target =
    translate_for(__builtin_return_address(0), __builtin_return_address(1), path);
  return real_openat ?
           real_openat(dirfd, target ? target : path, flags, mode) :
           static_cast<int>(syscall(SYS_openat, dirfd, target ? target : path, flags, mode));
}

int open_hook(const char *path, const int flags, ...) {
  va_list args;
  va_start(args, flags);
  const mode_t mode = static_cast<mode_t>(va_arg(args, int));
  va_end(args);
  const char *target =
    translate_for(__builtin_return_address(0), __builtin_return_address(1), path);
  return real_open ?
           real_open(target ? target : path, flags, mode) :
           static_cast<int>(syscall(SYS_openat, AT_FDCWD, target ? target : path, flags, mode));
}

int open_2_hook(const char *path, const int flags) {
  const char *target =
    translate_for(__builtin_return_address(0), __builtin_return_address(1), path);
  return real_open_2 ?
           real_open_2(target ? target : path, flags) :
           static_cast<int>(syscall(SYS_openat, AT_FDCWD, target ? target : path, flags, 0));
}

int openat_2_hook(const int dirfd, const char *path, const int flags) {
  const char *target =
    translate_for(__builtin_return_address(0), __builtin_return_address(1), path);
  return real_openat_2 ?
           real_openat_2(dirfd, target ? target : path, flags) :
           static_cast<int>(syscall(SYS_openat, dirfd, target ? target : path, flags, 0));
}

int open_real_hook(const char *path, const int flags, ...) {
  va_list args;
  va_start(args, flags);
  const mode_t mode = static_cast<mode_t>(va_arg(args, int));
  va_end(args);
  const char *target =
    translate_for(__builtin_return_address(0), __builtin_return_address(1), path);
  return real_open_real ?
           real_open_real(target ? target : path, flags, mode) :
           static_cast<int>(syscall(SYS_openat, AT_FDCWD, target ? target : path, flags, mode));
}

int openat_real_hook(const int dirfd, const char *path, const int flags, ...) {
  va_list args;
  va_start(args, flags);
  const mode_t mode = static_cast<mode_t>(va_arg(args, int));
  va_end(args);
  const char *target =
    translate_for(__builtin_return_address(0), __builtin_return_address(1), path);
  return real_openat_real ?
           real_openat_real(dirfd, target ? target : path, flags, mode) :
           static_cast<int>(syscall(SYS_openat, dirfd, target ? target : path, flags, mode));
}

FILE *fopen_hook(const char *path, const char *mode) {
  const char *target =
    translate_for(__builtin_return_address(0), __builtin_return_address(1), path);
  return real_fopen(target ? target : path, mode);
}

int stat_hook(const char *path, struct stat *buffer) {
  const char *target =
    translate_for(__builtin_return_address(0), __builtin_return_address(1), path);
  return real_stat ?
           real_stat(target ? target : path, buffer) :
           static_cast<int>(syscall(SYS_newfstatat, AT_FDCWD, target ? target : path, buffer, 0));
}

int lstat_hook(const char *path, struct stat *buffer) {
  const char *target =
    translate_for(__builtin_return_address(0), __builtin_return_address(1), path);
  return real_lstat ?
           real_lstat(target ? target : path, buffer) :
           static_cast<int>(
             syscall(SYS_newfstatat, AT_FDCWD, target ? target : path, buffer, AT_SYMLINK_NOFOLLOW)
           );
}

int fstatat_hook(const int dirfd, const char *path, struct stat *buffer, const int flags) {
  const char *target =
    translate_for(__builtin_return_address(0), __builtin_return_address(1), path);
  return real_fstatat ?
           real_fstatat(dirfd, target ? target : path, buffer, flags) :
           static_cast<int>(syscall(SYS_newfstatat, dirfd, target ? target : path, buffer, flags));
}

int access_hook(const char *path, const int mode) {
  const char *target =
    translate_for(__builtin_return_address(0), __builtin_return_address(1), path);
  return real_access ?
           real_access(target ? target : path, mode) :
           static_cast<int>(syscall(SYS_faccessat, AT_FDCWD, target ? target : path, mode, 0));
}

int faccessat_hook(const int dirfd, const char *path, const int mode, const int flags) {
  const char *target =
    translate_for(__builtin_return_address(0), __builtin_return_address(1), path);
  return real_faccessat ?
           real_faccessat(dirfd, target ? target : path, mode, flags) :
           static_cast<int>(syscall(SYS_faccessat, dirfd, target ? target : path, mode, flags));
}

DIR *opendir_hook(const char *path) {
  const char *target =
    translate_for(__builtin_return_address(0), __builtin_return_address(1), path);
  return real_opendir ? real_opendir(target ? target : path) : nullptr;
}

ssize_t readlink_hook(const char *path, char *buffer, const size_t size) {
  const ssize_t length = real_readlink ? real_readlink(path, buffer, size) : -1;
  return conceal_redirect(buffer, length, size);
}

ssize_t readlinkat_hook(const int dirfd, const char *path, char *buffer, const size_t size) {
  const ssize_t length = real_readlinkat ? real_readlinkat(dirfd, path, buffer, size) : -1;
  return conceal_redirect(buffer, length, size);
}

/** 文件类系统调用的编号：路径总是第二个参数。 */
constexpr long kSysOpenat = 56;     // SYS_openat
constexpr long kSysNewfstatat = 79; // SYS_newfstatat
constexpr long kSysFaccessat = 48;  // SYS_faccessat
constexpr long kSysReadlinkat = 78; // SYS_readlinkat

long syscall_hook(const long number, ...) {
  va_list args;
  va_start(args, number);
  long a1 = va_arg(args, long);
  long a2 = va_arg(args, long);
  long a3 = va_arg(args, long);
  long a4 = va_arg(args, long);
  long a5 = va_arg(args, long);
  long a6 = va_arg(args, long);
  va_end(args);
  if (
    number == kSysOpenat || number == kSysNewfstatat || number == kSysFaccessat
    || number == kSysReadlinkat
  ) {
    const char *target = translate_for(
      __builtin_return_address(0), __builtin_return_address(1), reinterpret_cast<const char *>(a2)
    );
    if (target != nullptr) {
      a2 = reinterpret_cast<long>(target);
    }
  }
  return real_syscall ? real_syscall(number, a1, a2, a3, a4, a5, a6) : -1;
}

void *dlopen_hook(const char *filename, const int flags) {
  const void *caller = __builtin_return_address(0);
  void *handle = nullptr;
  if (loader_dlopen != nullptr) {
    handle = loader_dlopen(filename, flags, caller);
  } else if (real_dlopen != nullptr) {
    handle = real_dlopen(filename, flags);
  }
  scan_modules();
  return handle;
}

void *dlopen_ext_hook(const char *filename, const int flags, const android_dlextinfo *extinfo) {
  const void *caller = __builtin_return_address(0);
  void *handle = nullptr;
  if (loader_dlopen_ext != nullptr) {
    handle = loader_dlopen_ext(filename, flags, extinfo, caller);
  } else if (real_dlopen_ext != nullptr) {
    handle = real_dlopen_ext(filename, flags, extinfo);
  }
  scan_modules();
  return handle;
}

/** 把一段地址范围改为可写，供改写 GOT 槽位使用。 */
bool make_writable(void *address, const size_t length) {
  const auto page = static_cast<uintptr_t>(sysconf(_SC_PAGESIZE));
  const auto start = reinterpret_cast<uintptr_t>(address) & ~(page - 1);
  const auto end = reinterpret_cast<uintptr_t>(address) + length;
  const auto size = ((end + page - 1) & ~(page - 1)) - start;
  return mprotect(reinterpret_cast<void *>(start), size, PROT_READ | PROT_WRITE) == 0;
}

/** 在一张重定位表里查找目标符号并替换对应的槽位。 */
void patch_relocations(
  const Elf64_Rela *table,
  const size_t size,
  const uintptr_t base,
  const Elf64_Sym *symtab,
  const char *strtab,
  const bool loader_only
) {
  for (size_t offset = 0; table != nullptr && offset + sizeof(Elf64_Rela) <= size;
       offset += sizeof(Elf64_Rela)) {
    const Elf64_Rela &entry =
      *reinterpret_cast<const Elf64_Rela *>(reinterpret_cast<const char *>(table) + offset);
    const auto type = static_cast<unsigned int>(ELF64_R_TYPE(entry.r_info));
    if (type != R_AARCH64_JUMP_SLOT && type != R_AARCH64_GLOB_DAT) {
      continue;
    }
    const Elf64_Sym &symbol = symtab[ELF64_R_SYM(entry.r_info)];
    const char *name = strtab + symbol.st_name;
    for (int index = 0; index < kHookCount; ++index) {
      if (strcmp(name, hooks[index].name) != 0 || (loader_only && !hooks[index].loader)) {
        continue;
      }
      auto *const slot = reinterpret_cast<void **>(base + entry.r_offset);
      if (*slot != hooks[index].replacement && make_writable(slot, sizeof(void *))) {
        *slot = hooks[index].replacement;
      }
      break;
    }
  }
}

/** dl_iterate_phdr 的回调：登记安全库代码段，修补一个模块的重定位表。 */
int on_module(dl_phdr_info *info, size_t, void *) {
  const char *name = info->dlpi_name;
  if (name == nullptr || name[0] == '\0') {
    return 0;
  }
  // 不碰自己和动态链接器：链接器内部靠这些符号加载文件，改了会失控。
  if (strstr(name, "libdeepal_host.so") != nullptr || strstr(name, "linker64") != nullptr) {
    return 0;
  }
  const uintptr_t base = static_cast<uintptr_t>(info->dlpi_addr);
  const Elf64_Dyn *dynamic = nullptr;
  for (int index = 0; index < info->dlpi_phnum; ++index) {
    if (info->dlpi_phdr[index].p_type == PT_DYNAMIC) {
      dynamic = reinterpret_cast<const Elf64_Dyn *>(base + info->dlpi_phdr[index].p_vaddr);
    }
  }
  if (dynamic == nullptr) {
    return 0;
  }
  const Elf64_Rela *plt = nullptr;
  size_t plt_size = 0;
  const Elf64_Rela *global = nullptr;
  size_t global_size = 0;
  uintptr_t symtab = 0;
  uintptr_t strtab = 0;
  for (const Elf64_Dyn *entry = dynamic; entry->d_tag != DT_NULL; ++entry) {
    switch (entry->d_tag) {
      case DT_JMPREL: plt = reinterpret_cast<const Elf64_Rela *>(entry->d_un.d_ptr); break;
      case DT_PLTRELSZ: plt_size = entry->d_un.d_val; break;
      case DT_RELA: global = reinterpret_cast<const Elf64_Rela *>(entry->d_un.d_ptr); break;
      case DT_RELASZ: global_size = entry->d_un.d_val; break;
      case DT_SYMTAB: symtab = entry->d_un.d_ptr; break;
      case DT_STRTAB: strtab = entry->d_un.d_ptr; break;
      default: break;
    }
  }
  // 动态段里的地址是模块内的相对值，加载基址非零时要补上。
  const auto absolute = [base](const uintptr_t value) {
    return value != 0 && value < base ? value + base : value;
  };
  const auto symbols = reinterpret_cast<const Elf64_Sym *>(absolute(symtab));
  const auto strings = reinterpret_cast<const char *>(absolute(strtab));
  if (symbols == nullptr || strings == nullptr) {
    return 0;
  }
  const bool security = is_security_module(name);
  const bool exempt = is_exempt_module(name);
  if (security || exempt) {
    for (int index = 0; index < info->dlpi_phnum; ++index) {
      const Elf64_Phdr &header = info->dlpi_phdr[index];
      if (header.p_type == PT_LOAD && (header.p_flags & PF_X) != 0) {
        if (security) {
          add_security_range(base + header.p_vaddr, base + header.p_vaddr + header.p_memsz);
        }
        if (exempt) {
          add_exempt_range(base + header.p_vaddr, base + header.p_vaddr + header.p_memsz);
        }
      }
    }
  }
  // 全部模块都装文件类钩子，是否重定向按调用链判定（见 translate_for）；
  // 其中 ART 与资源系统本身只装 dlopen 类钩子，它们读的就是真实包。
  patch_relocations(
    reinterpret_cast<const Elf64_Rela *>(absolute(reinterpret_cast<uintptr_t>(plt))),
    plt_size,
    base,
    symbols,
    strings,
    exempt
  );
  patch_relocations(
    reinterpret_cast<const Elf64_Rela *>(absolute(reinterpret_cast<uintptr_t>(global))),
    global_size,
    base,
    symbols,
    strings,
    exempt
  );
  return 0;
}

// ---- 裸系统调用截获 ----

constexpr int kSysSeccomp = 1;               // siginfo.si_code：来自 seccomp 的 SIGSYS
constexpr unsigned long kSysSeccompNr = 277; // SYS_seccomp

/** 需要截获的系统调用：都带路径参数，需要翻译。 */
constexpr long
  kGuardCalls[] = { SYS_openat, SYS_newfstatat, SYS_faccessat, SYS_readlinkat, SYS_statx };

struct sigaction previous_action {}; // 之前安装的 SIGSYS 处理函数
bool has_previous_action = false;    // 之前是否有非默认的处理函数
std::atomic<bool> guard_installed { false };

/** /proc/self/fd/N 这类魔法链接若指向真实 APK，返回原版副本路径，供信号处理函数把打开目标换掉。 */
const char *resolve_proc_fd(const char *path) {
  if (
    path == nullptr || !raw_redirect.ready.load(std::memory_order_acquire)
    || strncmp(path, "/proc/", 6) != 0
  ) {
    return nullptr;
  }
  // 只处理 /proc/self/fd/N 与 /proc/<pid>/fd/N 两种写法。
  const char *slash = strchr(path + 6, '/');
  if (
    slash == nullptr || strncmp(slash, "/fd/", 4) != 0 || slash[4] == '\0'
    || strspn(slash + 4, "0123456789") != strlen(slash + 4)
  ) {
    return nullptr;
  }
  char buffer[PATH_MAX];
  const long length = syscall(
    SYS_readlinkat,
    static_cast<unsigned long>(AT_FDCWD),
    reinterpret_cast<unsigned long>(path),
    reinterpret_cast<unsigned long>(buffer),
    static_cast<unsigned long>(sizeof(buffer) - 1)
  );
  if (length <= 0 || static_cast<size_t>(length) != raw_redirect.real_size) {
    return nullptr;
  }
  buffer[length] = '\0';
  return memcmp(buffer, raw_redirect.real, raw_redirect.real_size) == 0 ?
           raw_redirect.pristine :
           nullptr;
}

/** 把非本库过滤器发出的 SIGSYS 转给之前的处理函数。 */
void forward_sigsys(const int number, siginfo_t *info, void *context) {
  if (has_previous_action) {
    if ((previous_action.sa_flags & SA_SIGINFO) != 0 && previous_action.sa_sigaction != nullptr) {
      previous_action.sa_sigaction(number, info, context);
    } else if (previous_action.sa_handler != SIG_DFL && previous_action.sa_handler != SIG_IGN) {
      previous_action.sa_handler(number);
    }
    return;
  }
  ::signal(SIGSYS, SIG_DFL);
  raise(number);
}

/**
 * seccomp 过滤器触发的 SIGSYS：内核已跳过这次系统调用，把返回值寄存器设为 -ENOSYS，
 * pc 指向 svc 的下一条指令（arm64 的 svc 异常返回地址本身就是下一条指令）。
 * 这里读出寄存器，把路径换成原版副本后代为执行系统调用，再写回返回值。
 */
void on_sigsys(const int number, siginfo_t *info, void *context) {
  if (info == nullptr || info->si_code != kSysSeccomp) {
    forward_sigsys(number, info, context);
    return;
  }
  auto *state = static_cast<ucontext_t *>(context);
  auto &regs = state->uc_mcontext.regs;
  const long call = info->si_syscall;
  const unsigned long a0 = static_cast<unsigned long>(regs[0]);
  unsigned long a1 = static_cast<unsigned long>(regs[1]);
  const unsigned long a2 = static_cast<unsigned long>(regs[2]);
  const unsigned long a3 = static_cast<unsigned long>(regs[3]);
  const unsigned long a4 = static_cast<unsigned long>(regs[4]);
  const unsigned long a5 = static_cast<unsigned long>(regs[5]);
  const bool with_path = call == SYS_openat || call == SYS_newfstatat || call == SYS_faccessat
                         || call == SYS_readlinkat || call == SYS_statx;
  if (with_path) {
    const char *target = raw_translate(reinterpret_cast<const char *>(a1));
    if (
      target == nullptr && (call == SYS_openat || call == SYS_newfstatat || call == SYS_faccessat)
    ) {
      target = resolve_proc_fd(reinterpret_cast<const char *>(a1));
    }
    if (target != nullptr) {
      a1 = reinterpret_cast<unsigned long>(target);
    }
  }
  long result = syscall(call, a0, a1, a2, a3, a4, a5);
  if (call == SYS_readlinkat) {
    // 读的是 /proc/self/fd/N 之类指向原版副本的链接：结果改回真实 APK 路径，不暴露重定向。
    result = conceal_redirect(reinterpret_cast<char *>(a2), result, a3);
  }
  regs[0] = static_cast<unsigned long long>(result);
}

/**
 * 生成 seccomp 过滤器：只截获系统调用号在列表里、且 svc 指令落在给定代码段内的调用。
 * 经典 BPF 只能比较 32 位，所以地址按高低两半比较，跨 4GB 边界的段拆成两段。
 */
std::vector<sock_filter> build_guard_program(const std::vector<Range> &ranges) {
  struct Piece {
    uint32_t high;  // 地址高 32 位
    uint32_t begin; // 地址低 32 位（含）
    uint32_t end;   // 地址低 32 位（不含）
  };

  std::vector<Piece> pieces;
  for (const Range &range : ranges) {
    uintptr_t begin = range.begin;
    while (begin < range.end) {
      const uintptr_t limit = ((begin >> 32) + 1) << 32;
      const uintptr_t end = std::min(range.end, limit);
      pieces.push_back(
        Piece { static_cast<uint32_t>(begin >> 32),
                static_cast<uint32_t>(begin),
                static_cast<uint32_t>(end) }
      );
      begin = end;
    }
  }
  std::vector<sock_filter> code;
  const auto emit =
    [&](
      const unsigned short op, const unsigned char jt, const unsigned char jf, const unsigned int k
    ) {
      code.push_back(sock_filter { op, jt, jf, k });
    };
  const auto load = [&](const unsigned int field) {
    emit(BPF_LD | BPF_W | BPF_ABS, 0, 0, field);
  };
  const auto ret = [&](const unsigned int action) {
    emit(BPF_RET | BPF_K, 0, 0, action);
  };
  const auto jeq = [&](const unsigned int value, const unsigned char jt, const unsigned char jf) {
    emit(BPF_JMP | BPF_JEQ | BPF_K, jt, jf, value);
  };
  const auto jge = [&](const unsigned int value, const unsigned char jt, const unsigned char jf) {
    emit(BPF_JMP | BPF_JGE | BPF_K, jt, jf, value);
  };
  const auto ja = [&]() {
    emit(BPF_JMP | BPF_JA | BPF_K, 0, 0, 0);
  };
  const unsigned int kOffsetNr = offsetof(struct seccomp_data, nr);
  const unsigned int kOffsetArch = offsetof(struct seccomp_data, arch);
  const unsigned int kOffsetIpLow = offsetof(struct seccomp_data, instruction_pointer);
  const unsigned int kOffsetIpHigh = kOffsetIpLow + 4;
  load(kOffsetArch);
  jeq(AUDIT_ARCH_AARCH64, 1, 0);
  ret(SECCOMP_RET_ALLOW);
  load(kOffsetNr);
  std::vector<size_t> number_jumps;
  for (const long number : kGuardCalls) {
    number_jumps.push_back(code.size());
    jeq(static_cast<unsigned int>(number), 0, 0);
  }
  ret(SECCOMP_RET_ALLOW);
  const size_t first_piece = code.size();

  struct ToAllow {
    size_t index;   // 跳转指令的位置
    bool condition; // true：条件成立时跳（jt）；false：无条件跳（k）
  };

  std::vector<ToAllow> to_allow;
  for (const Piece &piece : pieces) {
    load(kOffsetIpHigh);
    jeq(piece.high, 1, 0);
    to_allow.push_back(ToAllow { code.size(), false });
    ja();
    load(kOffsetIpLow);
    jge(piece.begin, 1, 0);
    to_allow.push_back(ToAllow { code.size(), false });
    ja();
    jge(piece.end, 0, 0);
    to_allow.push_back(ToAllow { code.size() - 1, true });
    ret(SECCOMP_RET_TRAP);
  }
  const size_t final_allow = code.size();
  ret(SECCOMP_RET_ALLOW);
  for (const size_t index : number_jumps) {
    code[index].jt = static_cast<unsigned char>(first_piece - index - 1);
  }
  for (const ToAllow &jump : to_allow) {
    const auto offset = static_cast<unsigned char>(final_allow - jump.index - 1);
    if (jump.condition) {
      code[jump.index].jt = offset;
    } else {
      code[jump.index].k = offset;
    }
  }
  return code;
}

/**
 * 为尚未覆盖的安全库代码段安装 seccomp 过滤器（同步到全部线程）。
 * 过滤器只能叠加不能修改，所以每发现新的安全库就再叠一层。
 */
void install_guard() {
  std::vector<Range> fresh;
  {
    std::lock_guard<std::mutex> guard(range_lock);
    for (const Range &range : security_ranges) {
      if (std::none_of(covered_ranges.begin(), covered_ranges.end(), [&range](const Range &done) {
            return done.begin == range.begin;
          })) {
        fresh.push_back(range);
      }
    }
  }
  if (fresh.empty()) {
    return;
  }
  if (!guard_installed.load()) {
    struct sigaction action {};
    action.sa_sigaction = on_sigsys;
    action.sa_flags = SA_SIGINFO;
    sigemptyset(&action.sa_mask);
    if (sigaction(SIGSYS, nullptr, &previous_action) == 0) {
      // sa_handler 与 sa_sigaction 共用同一个字段，按原处理函数是否带 siginfo 区分。
      has_previous_action =
        (previous_action.sa_flags & SA_SIGINFO) != 0 ?
          previous_action.sa_sigaction != nullptr :
          previous_action.sa_handler != SIG_DFL && previous_action.sa_handler != SIG_IGN;
    }
    if (sigaction(SIGSYS, &action, nullptr) != 0) {
      __android_log_print(
        ANDROID_LOG_WARN, kLogTag, "无法安装 SIGSYS 处理函数：%s", strerror(errno)
      );
      return;
    }
    // 内核要求装过滤器的进程已放弃提权；应用进程本来就不需要提权。
    prctl(PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0);
  }
  std::vector<sock_filter> code = build_guard_program(fresh);
  sock_fprog program { static_cast<unsigned short>(code.size()), code.data() };
  if (syscall(kSysSeccompNr, SECCOMP_SET_MODE_FILTER, SECCOMP_FILTER_FLAG_TSYNC, &program) != 0) {
    __android_log_print(ANDROID_LOG_WARN, kLogTag, "seccomp 过滤器安装失败：%s", strerror(errno));
    return;
  }
  {
    std::lock_guard<std::mutex> guard(range_lock);
    covered_ranges.insert(covered_ranges.end(), fresh.begin(), fresh.end());
  }
  guard_installed = true;
  __android_log_print(
    ANDROID_LOG_INFO, kLogTag, "已截获 %zu 段安全库代码的裸系统调用", fresh.size()
  );
}

/** 扫描当前已加载的全部模块并修补导入表。可重复调用，新加载的模块在 dlopen 后补上。 */
void scan_modules() {
  bool expected = false;
  if (!scanning.compare_exchange_strong(expected, true)) {
    return;
  }
  dl_iterate_phdr(on_module, nullptr);
  scanning = false;
  install_guard();
}

/**
 * 展开 /proc/self/maps 里被内核缩写的路径。新版内核（Android 17 / Linux 6.18）对很长的
 * 路径只保留头尾并插入 "..."（如 /data/app/~~Ai1DQXGR...sktop-.../base.apk），
 * 直接拿去打开会 NoSuchFileException；把 "..." 当通配符用 glob 找回完整路径。
 * @param path 从 maps 里读到的路径
 * @return 完整路径；没有缩写或找不到匹配时返回原路径
 */
std::string expand_abbreviated(const std::string &path) {
  const size_t mark = path.find("...");
  if (mark == std::string::npos) {
    return path;
  }
  std::string pattern = path;
  pattern.replace(mark, 3, "*");
  glob_t matches {};
  std::string expanded;
  if (glob(pattern.c_str(), 0, nullptr, &matches) == 0) {
    for (size_t index = 0; index < matches.gl_pathc; ++index) {
      struct stat info {};
      if (stat(matches.gl_pathv[index], &info) == 0 && S_ISREG(info.st_mode)) {
        expanded = matches.gl_pathv[index];
        break;
      }
    }
  }
  globfree(&matches);
  return expanded.empty() ? path : expanded;
}

/** 解析当前进程映射的 APK 路径：/proc/self/maps 里第一个以 /base.apk 结尾的行。 */
std::string mapped_apk() {
  FILE *file = fopen("/proc/self/maps", "r");
  if (file == nullptr) {
    return std::string();
  }
  std::string result;
  char buffer[4096];
  while (fgets(buffer, sizeof(buffer), file) != nullptr) {
    std::string line(buffer);
    while (!line.empty() && (line.back() == '\n' || line.back() == '\r')) {
      line.pop_back();
    }
    // 普通映射行的路径以 /base.apk 结尾；ART 把未压缩的 dex 直接映射时写成 "[anon:...
    // /data/app/.../base.apk]"。
    const size_t start = line.find("/data/app/");
    const size_t marker = line.rfind("/base.apk");
    if (start == std::string::npos || marker == std::string::npos || marker < start) {
      continue;
    }
    const size_t end = marker + 9;
    if (end != line.size() && line[end] != ']') {
      continue;
    }
    const size_t slash = line.rfind(' ', marker);
    const size_t begin = slash == std::string::npos ? start : slash + 1;
    result = line.substr(begin, end - begin);
    break;
  }
  if (result.empty()) {
    // 用了预编译产物时 APK 本身可能没有映射，但 oat/arm64/base.odex 位于 APK
    // 所在目录之下，可以反推。
    rewind(file);
    while (fgets(buffer, sizeof(buffer), file) != nullptr) {
      std::string line(buffer);
      const size_t start = line.find("/data/app/");
      const size_t oat = line.find("/oat/", start == std::string::npos ? 0 : start);
      if (start == std::string::npos || oat == std::string::npos || oat < start) {
        continue;
      }
      result = line.substr(start, oat - start + 1) + "base.apk";
      break;
    }
  }
  fclose(file);
  if (!result.empty()) {
    return expand_abbreviated(result);
  }
  // 映射里还没有 APK 时，退而查打开的文件描述符。
  char link[64];
  char target[PATH_MAX];
  for (int fd = 0; fd < 256 && result.empty(); ++fd) {
    snprintf(link, sizeof(link), "/proc/self/fd/%d", fd);
    const ssize_t length = readlink(link, target, sizeof(target) - 1);
    if (length <= 0) {
      continue;
    }
    target[length] = '\0';
    const std::string candidate(target);
    if (
      candidate.size() > 9 && candidate.compare(candidate.size() - 9, 9, "/base.apk") == 0
      && candidate.rfind("/data/app/", 0) == 0
    ) {
      result = candidate;
    }
  }
  return result.empty() ? result : expand_abbreviated(result);
}

/**
 * 在没有 Java 调用帧的线程里放行隐藏接口。VMRuntime 的放行方法本身也是隐藏接口，
 * 从 System.loadLibrary 的调用线程直接调用会被拒绝；新线程没有 Java 帧，ART 把它视为可信来源。
 * 只放行托管与签名改写用到的前缀：全量放行（"L"）可被安全 SDK 探测——它自己去调一个黑名单接口，
 * 能调通就判定存在绕过框架。
 * @param vm 进程的 Java 虚拟机
 * @return 是否成功
 */
bool exempt_hidden_api(JavaVM *vm) {
  constexpr const char *kExemptions[] = {
    "Landroid/app/", "Landroid/view/", "Landroid/content/pm/", "Landroid/os/"
  };
  std::atomic<bool> done = false;
  std::thread worker([&] {
    JNIEnv *env = nullptr;
    if (vm->AttachCurrentThread(&env, nullptr) != JNI_OK || env == nullptr) {
      return;
    }
    const auto runtime = env->FindClass("dalvik/system/VMRuntime");
    const auto get =
      runtime ? env->GetStaticMethodID(runtime, "getRuntime", "()Ldalvik/system/VMRuntime;") :
                nullptr;
    const auto set =
      runtime ? env->GetMethodID(runtime, "setHiddenApiExemptions", "([Ljava/lang/String;)V") :
                nullptr;
    if (get != nullptr && set != nullptr) {
      const auto instance = env->CallStaticObjectMethod(runtime, get);
      const auto text = env->FindClass("java/lang/String");
      const auto count = static_cast<jsize>(sizeof(kExemptions) / sizeof(kExemptions[0]));
      const auto list = env->NewObjectArray(count, text, nullptr);
      for (jsize index = 0; index < count; ++index) {
        env->SetObjectArrayElement(list, index, env->NewStringUTF(kExemptions[index]));
      }
      env->CallVoidMethod(instance, set, list);
      done = !env->ExceptionCheck();
    }
    if (env->ExceptionCheck()) {
      env->ExceptionDescribe();
      env->ExceptionClear();
    }
    vm->DetachCurrentThread();
  });
  worker.join();
  return done;
}

/** 在已加载模块的重定位表里找导入符号，返回其 GOT 槽里已解析的地址。 */
struct Lookup {
  const char *wanted; // 符号名
  void *found;        // 找到的地址
};

int on_loader_module(dl_phdr_info *info, size_t, void *data) {
  auto *lookup = static_cast<Lookup *>(data);
  const char *name = info->dlpi_name;
  if (name == nullptr || strstr(name, "/libdl.so") == nullptr) {
    return 0;
  }
  const uintptr_t base = static_cast<uintptr_t>(info->dlpi_addr);
  const Elf64_Dyn *dynamic = nullptr;
  for (int index = 0; index < info->dlpi_phnum; ++index) {
    if (info->dlpi_phdr[index].p_type == PT_DYNAMIC) {
      dynamic = reinterpret_cast<const Elf64_Dyn *>(base + info->dlpi_phdr[index].p_vaddr);
    }
  }
  if (dynamic == nullptr) {
    return 0;
  }
  const Elf64_Rela *plt = nullptr;
  size_t plt_size = 0;
  uintptr_t symtab = 0;
  uintptr_t strtab = 0;
  for (const Elf64_Dyn *entry = dynamic; entry->d_tag != DT_NULL; ++entry) {
    switch (entry->d_tag) {
      case DT_JMPREL: plt = reinterpret_cast<const Elf64_Rela *>(entry->d_un.d_ptr); break;
      case DT_PLTRELSZ: plt_size = entry->d_un.d_val; break;
      case DT_SYMTAB: symtab = entry->d_un.d_ptr; break;
      case DT_STRTAB: strtab = entry->d_un.d_ptr; break;
      default: break;
    }
  }
  const auto absolute = [base](const uintptr_t value) {
    return value != 0 && value < base ? value + base : value;
  };
  const auto *relocations =
    reinterpret_cast<const Elf64_Rela *>(absolute(reinterpret_cast<uintptr_t>(plt)));
  const auto *symbols = reinterpret_cast<const Elf64_Sym *>(absolute(symtab));
  const auto *strings = reinterpret_cast<const char *>(absolute(strtab));
  if (relocations == nullptr || symbols == nullptr || strings == nullptr) {
    return 0;
  }
  for (size_t offset = 0; offset + sizeof(Elf64_Rela) <= plt_size; offset += sizeof(Elf64_Rela)) {
    const Elf64_Rela &entry =
      *reinterpret_cast<const Elf64_Rela *>(reinterpret_cast<const char *>(relocations) + offset);
    if (static_cast<unsigned int>(ELF64_R_TYPE(entry.r_info)) != R_AARCH64_JUMP_SLOT) {
      continue;
    }
    const Elf64_Sym &symbol = symbols[ELF64_R_SYM(entry.r_info)];
    if (symbol.st_name != 0 && strcmp(strings + symbol.st_name, lookup->wanted) == 0) {
      lookup->found = *reinterpret_cast<void *const *>(base + entry.r_offset);
      return 1;
    }
  }
  return 0;
}

/**
 * 取动态链接器导出的符号地址。链接器的 __loader_* 符号不在应用的 dlsym 可见范围里，
 * 但 libdl.so 里的桩函数（dlopen、android_dlopen_ext 的薄封装）把它们放在 GOT 槽里，
 * 从已经加载的 libdl 的重定位表读出来即可。
 * @param wanted 符号名
 * @return 运行时地址；找不到返回空
 */
void *linker_symbol(const char *wanted) {
  Lookup lookup { wanted, nullptr };
  dl_iterate_phdr(on_loader_module, &lookup);
  return lookup.found;
}

/** 解析全部原始函数并修补当前已加载的模块。 */
void install_hooks() {
  for (int index = 0; index < kHookCount; ++index) {
    // 同一个替代函数挂在多个名字下（带 64 后缀的别名）时，原始函数只解析一次。
    if (*hooks[index].original == nullptr) {
      *hooks[index].original = dlsym(RTLD_DEFAULT, hooks[index].name);
    }
  }
  if (loader_dlopen == nullptr) {
    loader_dlopen = reinterpret_cast<decltype(loader_dlopen)>(linker_symbol("__loader_dlopen"));
    loader_dlopen_ext =
      reinterpret_cast<decltype(loader_dlopen_ext)>(linker_symbol("__loader_android_dlopen_ext"));
    __android_log_print(
      ANDROID_LOG_INFO,
      kLogTag,
      "链接器原始调用者入口：dlopen=%s android_dlopen_ext=%s",
      loader_dlopen != nullptr ? "可用" : "缺失",
      loader_dlopen_ext != nullptr ? "可用" : "缺失"
    );
  }
  scan_modules();
}

/** 把重定向状态复制到信号处理函数可读的定长副本。 */
void publish_raw_redirect(const char *real, const char *pristine) {
  raw_redirect.ready = false;
  if (real != nullptr && pristine != nullptr) {
    raw_redirect.real_size = strlen(real);
    raw_redirect.pristine_size = strlen(pristine);
    memcpy(raw_redirect.real, real, raw_redirect.real_size + 1);
    memcpy(raw_redirect.pristine, pristine, raw_redirect.pristine_size + 1);
    raw_redirect.ready = true;
  } else {
    raw_redirect.real_size = raw_redirect.pristine_size = 0;
  }
}

} // namespace deepal_host

extern "C" {

/** 库被加载时立即放行隐藏接口；钩子由 installRedirect 在知道重定向目标后安装。 */
JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *) {
  const bool done = deepal_host::exempt_hidden_api(vm);
  __android_log_print(
    ANDROID_LOG_INFO, deepal_host::kLogTag, "隐藏接口放行%s", done ? "成功" : "失败"
  );
  return JNI_VERSION_1_6;
}

/** 当前进程映射的 APK 路径。 */
JNIEXPORT jstring JNICALL Java_dev_deepal_desktop_core_HiddenApi_mappedApk(JNIEnv *env, jclass) {
  return env->NewStringUTF(deepal_host::mapped_apk().c_str());
}

/**
 * 设定重定向：之后安全库对真实 APK 的打开、查询都改到原版副本。
 * @param real_apk 当前安装的 base.apk
 * @param pristine 原版 APK 副本
 */
JNIEXPORT void JNICALL Java_dev_deepal_desktop_core_HiddenApi_setRedirect(
  JNIEnv *env,
  jclass,
  jstring real_apk,
  jstring pristine
) {
  const char *real = env->GetStringUTFChars(real_apk, nullptr);
  const char *copy = env->GetStringUTFChars(pristine, nullptr);
  {
    std::lock_guard<std::mutex> guard(deepal_host::redirect.lock);
    deepal_host::redirect.real_apk = real ? real : "";
    deepal_host::redirect.pristine = copy ? copy : "";
  }
  deepal_host::publish_raw_redirect(real, copy);
  env->ReleaseStringUTFChars(real_apk, real);
  env->ReleaseStringUTFChars(pristine, copy);
}

/** 安装导入表钩子与裸系统调用截获；必须在安全库加载之前调用，之后加载的模块在 dlopen 时补上。 */
JNIEXPORT void JNICALL Java_dev_deepal_desktop_core_HiddenApi_installRedirect(JNIEnv *, jclass) {
  deepal_host::install_hooks();
}

/** 在原生侧设置环境变量；模拟器的 ARM 转译层下宿主侧与被转译侧的环境互不相通。 */
JNIEXPORT void JNICALL
Java_dev_deepal_desktop_core_HiddenApi_setenv(JNIEnv *env, jclass, jstring name, jstring value) {
  const char *key = env->GetStringUTFChars(name, nullptr);
  const char *text = env->GetStringUTFChars(value, nullptr);
  setenv(key, text, 1);
  env->ReleaseStringUTFChars(name, key);
  env->ReleaseStringUTFChars(value, text);
}

/** 改写类的静态引用字段。JNI 不检查 final，能替换 Field.set 改不了的 CREATOR 之类的常量字段。 */
JNIEXPORT void JNICALL Java_dev_deepal_desktop_core_HiddenApi_setStaticObjectField(
  JNIEnv *env,
  jclass,
  const jstring class_name,
  const jstring field_name,
  const jstring signature,
  jobject value
) {
  const char *name = env->GetStringUTFChars(class_name, nullptr);
  const char *field = env->GetStringUTFChars(field_name, nullptr);
  const char *type = env->GetStringUTFChars(signature, nullptr);
  jclass owner = env->FindClass(name);
  if (owner != nullptr && !env->ExceptionCheck()) {
    const jfieldID id = env->GetStaticFieldID(owner, field, type);
    if (id != nullptr && !env->ExceptionCheck()) {
      env->SetStaticObjectField(owner, id, value);
    }
  }
  if (env->ExceptionCheck()) {
    env->ExceptionDescribe();
    env->ExceptionClear();
  }
  env->ReleaseStringUTFChars(class_name, name);
  env->ReleaseStringUTFChars(field_name, field);
  env->ReleaseStringUTFChars(signature, type);
}

} // extern "C"
