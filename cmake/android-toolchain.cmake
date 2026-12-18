# Android 交叉编译工具链包装：在 NDK 工具链基础上修正 CMake 的 import std 探测。
# 用法：
#   cmake -S . -B build/android-arm64 -G Ninja \
#     -DCMAKE_TOOLCHAIN_FILE=cmake/android-toolchain.cmake \
#     -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-34
# 需要 NDK r30+ 与 CMake 4.0+。

find_file(DEEPAL_ANDROID_NDK_HINT NAMES android.toolchain.cmake
  PATHS "$ENV{ANDROID_NDK_HOME}/build/cmake" "$ENV{ANDROID_NDK_ROOT}/build/cmake"
        "$ENV{ANDROID_NDK}/build/cmake" "/opt/android-ndk/build/cmake"
  NO_DEFAULT_PATH)
if(NOT DEEPAL_ANDROID_NDK_HINT)
  file(GLOB _ndk_candidates
    "$ENV{ANDROID_HOME}/ndk/*/build/cmake/android.toolchain.cmake"
    "$ENV{ANDROID_SDK_ROOT}/ndk/*/build/cmake/android.toolchain.cmake"
    "$ENV{HOME}/Android/Sdk/ndk/*/build/cmake/android.toolchain.cmake")
  if(_ndk_candidates)
    list(SORT _ndk_candidates COMPARE NATURAL ORDER DESCENDING)
    list(GET _ndk_candidates 0 DEEPAL_ANDROID_NDK_HINT)
  endif()
endif()
if(NOT DEEPAL_ANDROID_NDK_HINT)
  message(FATAL_ERROR "未找到 Android NDK，请设置 ANDROID_NDK_HOME 或 ANDROID_NDK_ROOT")
endif()
get_filename_component(_deepal_ndk_cmake_dir "${DEEPAL_ANDROID_NDK_HINT}" DIRECTORY)
get_filename_component(_deepal_ndk_root "${_deepal_ndk_cmake_dir}" DIRECTORY)
get_filename_component(_deepal_ndk_root "${_deepal_ndk_root}" DIRECTORY)

if(NOT DEFINED ANDROID_ABI)
  set(ANDROID_ABI "arm64-v8a" CACHE STRING "Android ABI")
endif()
if(NOT DEFINED ANDROID_PLATFORM)
  set(ANDROID_PLATFORM "android-34" CACHE STRING "Android platform")
endif()

include("${_deepal_ndk_root}/build/cmake/android.toolchain.cmake")

set(DEEPAL_ANDROID_NDK "${_deepal_ndk_root}" CACHE PATH "Android NDK 根目录")
set(DEEPAL_ANDROID_API_LEVEL "${ANDROID_PLATFORM_LEVEL}" CACHE STRING "Android API 级别")

# 使用带目标三元组前缀的编译器包装脚本，让 CMake 探测标准库时也按 Android 目标运行。
# Windows 主机上 NDK 提供的是 .cmd 包装脚本，其他主机使用无后缀的 shell 包装脚本。
if(CMAKE_HOST_WIN32)
  set(_deepal_wrapper_suffix ".cmd")
else()
  set(_deepal_wrapper_suffix "")
endif()

if(ANDROID_ABI STREQUAL "arm64-v8a")
  set(_deepal_abi_prefix "aarch64-linux-android")
elseif(ANDROID_ABI STREQUAL "x86_64")
  set(_deepal_abi_prefix "x86_64-linux-android")
elseif(ANDROID_ABI STREQUAL "armeabi-v7a")
  set(_deepal_abi_prefix "armv7a-linux-androideabi")
elseif(ANDROID_ABI STREQUAL "x86")
  set(_deepal_abi_prefix "i686-linux-android")
else()
  message(FATAL_ERROR "不支持的 Android ABI: ${ANDROID_ABI}")
endif()
set(_deepal_clang_prefix
  "${ANDROID_TOOLCHAIN_ROOT}/bin/${_deepal_abi_prefix}${ANDROID_PLATFORM_LEVEL}")
set(_deepal_c_compiler "${_deepal_clang_prefix}-clang${_deepal_wrapper_suffix}")
set(_deepal_cxx_compiler "${_deepal_clang_prefix}-clang++${_deepal_wrapper_suffix}")
set(CMAKE_C_COMPILER "${_deepal_c_compiler}" CACHE FILEPATH "C compiler" FORCE)
set(CMAKE_CXX_COMPILER "${_deepal_cxx_compiler}" CACHE FILEPATH "C++ compiler" FORCE)
# NDK 工具链在先前设置了同名普通变量，这里同步覆盖当前作用域，避免缓存与普通变量不一致
set(CMAKE_C_COMPILER "${_deepal_c_compiler}")
set(CMAKE_CXX_COMPILER "${_deepal_cxx_compiler}")

# NDK 不提供 libc++ 的 std 模块源文件，仓库在 android/libcxx 下内置了
# 与 NDK libc++ 匹配的 std 模块生成结果，供 CMake 的 import std 支持使用。
set(_deepal_std_module_dir "${CMAKE_CURRENT_LIST_DIR}/../android/libcxx")
if(NOT EXISTS "${_deepal_std_module_dir}/std.cppm")
  message(FATAL_ERROR "缺少 libc++ std 模块源文件: ${_deepal_std_module_dir}/std.cppm")
endif()
file(TO_CMAKE_PATH "${_deepal_std_module_dir}" _deepal_std_module_path)
set(_deepal_modules_json "${CMAKE_BINARY_DIR}/deepal-libc++.modules.json")
file(WRITE "${_deepal_modules_json}"
"{
  \"version\": 1,
  \"revision\": 1,
  \"modules\": [
    {
      \"logical-name\": \"std\",
      \"source-path\": \"${_deepal_std_module_path}/std.cppm\",
      \"is-std-library\": true,
      \"local-arguments\": {
        \"system-include-directories\": [\"${_deepal_std_module_path}\"]
      }
    }
  ]
}
")
set(CMAKE_CXX_STDLIB_MODULES_JSON "${_deepal_modules_json}" CACHE FILEPATH "" FORCE)

# Bionic 的 fortify 与 ctype 静态内联函数不能被 libc++ 的 std 模块导出
string(APPEND CMAKE_CXX_FLAGS " -U_FORTIFY_SOURCE -D__BIONIC_CTYPE_INLINE=inline")
