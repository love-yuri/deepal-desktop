package com.autonavi.jni.ae.route.route;

public class Route {
    public native long getPathId();
    public native int getRouteLength();
    public native int getSegmentCount();
    public native RouteSegment getSegment(int index);
}
