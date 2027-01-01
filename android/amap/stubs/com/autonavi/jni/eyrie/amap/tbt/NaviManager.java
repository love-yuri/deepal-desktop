package com.autonavi.jni.eyrie.amap.tbt;

/** 仅编译。路线结果归高德管理。 */
public class NaviManager {
    public static native NaviManager getInstance();
    public native long createPathResult(int[] ids);
    public native void releasePathResult(long pointer);
}
