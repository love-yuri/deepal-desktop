cmake_minimum_required(VERSION 4.0)

include(libs/pixel-journey/cmake/toolchain.cmake)
include(libs/pixel-journey/cmake/cxx_modules.cmake)

# 项目已主动启用 import std 实验性开关（见 cxx_modules.cmake）。
# CMake 4.4+ 会在生成阶段就 import std 给出实验性警告，故需在顶层作用域永久屏蔽；
# 该警告使用根作用域记录的状态，不能放进 include()/block() 等诊断作用域里。
if(CMAKE_VERSION VERSION_GREATER_EQUAL "4.4")
  cmake_diagnostic(SET CMD_EXPERIMENTAL IGNORE)
endif()

project(deepal-desktop LANGUAGES C CXX)
include(cmake/android.cmake)

# 收集模块文件
file(GLOB_RECURSE DEEPAL_CXX_MODULES CONFIGURE_DEPENDS
  "${CMAKE_CURRENT_SOURCE_DIR}/src/*.cppm"
)

if(ANDROID)
  set(_deepal_native_glue "${CMAKE_ANDROID_NDK}/sources/android/native_app_glue")
  add_library(${PROJECT_NAME} SHARED
    src/main.cpp
    android/entry.cpp
    "${_deepal_native_glue}/android_native_app_glue.c"
  )
  target_include_directories(${PROJECT_NAME} PRIVATE "${_deepal_native_glue}")
  set_source_files_properties(src/main.cpp PROPERTIES COMPILE_DEFINITIONS main=deepal_main)
  set_target_properties(${PROJECT_NAME} PROPERTIES OUTPUT_NAME deepal_desktop)
  # 独立的小型库：加载即放行隐藏接口。合并包里它要能单独于主程序库被提前加载。
  add_library(deepal-host SHARED android/host_entry.cpp)
  target_link_libraries(deepal-host PRIVATE log)
  set_target_properties(deepal-host PROPERTIES OUTPUT_NAME deepal_host)
  add_dependencies(${PROJECT_NAME} deepal-host)
else()
  add_executable(${PROJECT_NAME} src/main.cpp)
endif()

if(WIN32)
  enable_language(RC)
  target_sources(${PROJECT_NAME} PRIVATE windows/desktop.rc)
  target_include_directories(${PROJECT_NAME} PRIVATE
    "$<$<COMPILE_LANGUAGE:RC>:${CMAKE_CURRENT_SOURCE_DIR}/windows>"
  )
  set_source_files_properties(windows/desktop.rc PROPERTIES
    OBJECT_DEPENDS "${CMAKE_CURRENT_SOURCE_DIR}/windows/desktop.ico"
  )
  list(APPEND DEEPAL_CXX_MODULES windows/window_icon.cppm)

  # SR 预览场景和离屏验收仅用于 Windows，车机只使用实际感知数据。
  list(APPEND DEEPAL_CXX_MODULES tests/sr_card.cppm tests/status_bar.cppm)
  if(MSVC)
    target_compile_options(${PROJECT_NAME} PRIVATE "$<$<COMPILE_LANGUAGE:CXX>:/EHsc>")
  endif()
else()
  list(REMOVE_ITEM DEEPAL_CXX_MODULES "${CMAKE_CURRENT_SOURCE_DIR}/src/services/sr_preview.cppm")
endif()

# 配置模块支持
target_sources(${PROJECT_NAME}
  PUBLIC
  FILE_SET cxx_modules TYPE CXX_MODULES FILES
  ${DEEPAL_CXX_MODULES}
)

# 链接所需依赖
include(cmake/yuri-lib.cmake)

# 同步根资源目录到运行目录，确保资源修改也能在不重新链接时更新。
set(_deepal_resources_dir "${CMAKE_CURRENT_SOURCE_DIR}/resources")
if(WIN32 AND EXISTS "${_deepal_resources_dir}")
  add_custom_target(${PROJECT_NAME}-sync-resources ALL
    COMMAND ${CMAKE_COMMAND} -E copy_directory_if_different "${_deepal_resources_dir}" "$<TARGET_FILE_DIR:${PROJECT_NAME}>/resources"
    COMMENT "Syncing resources to output directory"
    VERBATIM
  )
  add_dependencies(${PROJECT_NAME} ${PROJECT_NAME}-sync-resources)
endif()
