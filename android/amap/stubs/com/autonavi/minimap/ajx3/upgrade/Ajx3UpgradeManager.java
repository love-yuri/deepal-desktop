package com.autonavi.minimap.ajx3.upgrade;

/** 只参与编译。由合并包内的高德 17.06 提供实现。 */
public class Ajx3UpgradeManager {
    public static native Ajx3UpgradeManager getInstance();
    public native void checkUpgradeAsync(boolean startup);
}
