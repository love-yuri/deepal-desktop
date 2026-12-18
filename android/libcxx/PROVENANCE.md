# libc++ `std` module sources

`std.cppm` and `std/*.inc` are the generated `std` module sources from the
LLVM libc++ project (`libcxx/std`), licensed under the Apache License v2.0 with
LLVM Exceptions. Each file retains its original license header.

They are vendored here because the Android NDK used by this project does not
ship the libc++ module sources under `share/libc++/v1`. `cmake/android-toolchain.cmake`
points CMake's `CMAKE_CXX_STDLIB_MODULES_JSON` at this directory so that
`import std;` works when cross-compiling for Android.

`std.cppm` is generated from `std.cppm.in` by libc++'s
`utils/generate_libcxx_cppm_in.py` and includes the partition files under
`std/`. Only the `std` module is provided; the application does not use
`std.compat`.
