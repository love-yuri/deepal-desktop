package com.autonavi.jni.ae.route.route;

import com.autonavi.jni.ae.route.model.GeoPoint;

/** 仅编译。运行时使用高德 17.06 的路线对象。 */
public class Route {
    public native long getPathId();
    public native int getRouteLength();
    public native int getSegmentCount();
    public native RouteSegment getSegment(int index);
    public native int getRouteTime();
    public native int getRouteStrategy();
    public native int getTrafficLightNum();
    public native String getNaviID();
    public native boolean isOnline();
    public native boolean isHolidayFree();
    public native boolean isTruckPath();
    public native GeoPoint getStartPoint();
    public native GeoPoint getEndPoint();
    public native GeoPoint[] getAllTrafficLight();
    public native int[] getCityAdcodeList();
    public native int getTollCost();
    public native int getTollLength();
}
