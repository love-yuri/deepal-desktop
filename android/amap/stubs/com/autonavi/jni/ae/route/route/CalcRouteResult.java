package com.autonavi.jni.ae.route.route;

/** 仅编译。运行时使用高德 17.06 的路线对象。 */
public class CalcRouteResult {
    public native void setPtr(long pointer);
    public native int getPathCount();
    public native Route getRoute(int index);
}
