# Android 构建配置：定位 build/android-deps 下交叉编译好的第三方库，
# 并把 CMake 的查找模式切到目标平台依赖前缀。需在 project() 之后、add_subdirectory 之前包含。

if(NOT ANDROID)
  return()
endif()

# Android 构建不需要 compile_commands.json；不导出可避免 IDE 把 NDK 的
# android/libcxx/std.cppm 当作 std 模块来源，与 Windows/MSVC 的 std.ixx 冲突。
set(CMAKE_EXPORT_COMPILE_COMMANDS OFF CACHE BOOL "" FORCE)
set(CMAKE_EXPORT_COMPILE_COMMANDS OFF)

set(DEEPAL_ANDROID_DEPS "${CMAKE_SOURCE_DIR}/build/android-deps/${ANDROID_ABI}/install"
    CACHE PATH "Android 第三方依赖安装前缀")
if(NOT EXISTS "${DEEPAL_ANDROID_DEPS}/lib/libfreetype.a")
  message(FATAL_ERROR
    "未找到 Android 依赖 ${DEEPAL_ANDROID_DEPS}，请先运行 build-android.bat（会自动构建依赖）")
endif()

list(PREPEND CMAKE_PREFIX_PATH "${DEEPAL_ANDROID_DEPS}")
set(CMAKE_FIND_ROOT_PATH_MODE_PACKAGE BOTH)
set(CMAKE_FIND_ROOT_PATH_MODE_INCLUDE BOTH)
set(CMAKE_FIND_ROOT_PATH_MODE_LIBRARY BOTH)

# libpng 在不同平台可能安装为 libpng.a 或 libpng16.a
set(_deepal_png_library "${DEEPAL_ANDROID_DEPS}/lib/libpng.a")
if(NOT EXISTS "${_deepal_png_library}")
  set(_deepal_png_library "${DEEPAL_ANDROID_DEPS}/lib/libpng16.a")
endif()

set(FREETYPE_INCLUDE_DIR_ft2build "${DEEPAL_ANDROID_DEPS}/include/freetype2" CACHE PATH "" FORCE)
set(FREETYPE_INCLUDE_DIR_freetype2 "${DEEPAL_ANDROID_DEPS}/include/freetype2" CACHE PATH "" FORCE)
set(FREETYPE_LIBRARY_RELEASE "${DEEPAL_ANDROID_DEPS}/lib/libfreetype.a" CACHE FILEPATH "" FORCE)
set(FREETYPE_LIBRARY_DEBUG "${DEEPAL_ANDROID_DEPS}/lib/libfreetype.a" CACHE FILEPATH "" FORCE)

set(PNG_PNG_INCLUDE_DIR "${DEEPAL_ANDROID_DEPS}/include" CACHE PATH "" FORCE)
set(PNG_LIBRARY_RELEASE "${_deepal_png_library}" CACHE FILEPATH "" FORCE)
set(PNG_LIBRARY_DEBUG "${_deepal_png_library}" CACHE FILEPATH "" FORCE)

set(JPEG_INCLUDE_DIR "${DEEPAL_ANDROID_DEPS}/include" CACHE PATH "" FORCE)
set(JPEG_LIBRARY_RELEASE "${DEEPAL_ANDROID_DEPS}/lib/libjpeg.a" CACHE FILEPATH "" FORCE)
set(JPEG_LIBRARY_DEBUG "${DEEPAL_ANDROID_DEPS}/lib/libjpeg.a" CACHE FILEPATH "" FORCE)

set(ZLIB_INCLUDE_DIR "${DEEPAL_ANDROID_DEPS}/include" CACHE PATH "" FORCE)
set(ZLIB_LIBRARY_RELEASE "${DEEPAL_ANDROID_DEPS}/lib/libz.a" CACHE FILEPATH "" FORCE)
set(ZLIB_LIBRARY_DEBUG "${DEEPAL_ANDROID_DEPS}/lib/libz.a" CACHE FILEPATH "" FORCE)
set(ZLIB_LIBRARY "${DEEPAL_ANDROID_DEPS}/lib/libz.a" CACHE FILEPATH "" FORCE)

set(expat_DIR "${DEEPAL_ANDROID_DEPS}/lib/cmake/expat-2.7.1" CACHE PATH "" FORCE)

set(Vulkan_INCLUDE_DIR "${DEEPAL_ANDROID_DEPS}/include" CACHE PATH "" FORCE)
set(Vulkan_LIBRARY
  "${CMAKE_SYSROOT}/usr/lib/${CMAKE_LIBRARY_ARCHITECTURE}/${DEEPAL_ANDROID_API_LEVEL}/libvulkan.so"
  CACHE FILEPATH "" FORCE)

# 测试依赖桌面图形与额外可执行文件，Android 只构建应用库
set(BUILD_TESTING OFF CACHE BOOL "" FORCE)

# 两种 arm64 包共用仓库内的车端 DDS 库。
if(ANDROID_ABI STREQUAL "arm64-v8a")
  set(_dds "${CMAKE_SOURCE_DIR}/android/third_party/dds/${ANDROID_ABI}/libddsc.so")
  if(NOT EXISTS "${_dds}")
    message(FATAL_ERROR "缺少 ${_dds}，请从 desktop 仓库恢复该文件")
  endif()
  file(SHA256 "${_dds}" _dds_sha256)
  if(NOT _dds_sha256 STREQUAL "9aa79b08c2d72d0b540af39ee1fc6fbe32d6b113489016ac45d99f9a11139b93")
    message(FATAL_ERROR "libddsc.so 版本与 SR 读取端 ABI 不符")
  endif()
  configure_file("${_dds}" "${CMAKE_SOURCE_DIR}/build/android-package-${ANDROID_ABI}/libddsc.so" COPYONLY)
endif()
