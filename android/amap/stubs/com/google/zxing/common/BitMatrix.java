package com.google.zxing.common;

/** 编译期替身：运行时由高德 APK 自带的 zxing 提供。 */
public final class BitMatrix {
    public boolean get(int x, int y) { return false; }
    public int getWidth() { return 0; }
    public int getHeight() { return 0; }
}
