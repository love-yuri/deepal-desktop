package com.autonavi.jni.ae.route.route;

import com.autonavi.jni.ae.route.model.GeoPoint;

/** 仅编译。运行时使用高德 17.06 的路线对象。 */
public class RouteSegment {
    public native int getMainAction();
    public native int getAssistAction();
    public native int getSegLength();
    public native int getLinkCount();
    public native RouteLink getLink(int index);
    public native int getSegTime();
    public native int getTrafficLightNum();
    public native int getSegTollCost();
    public native String getSegTollPathName();
    public native double[] getSegCoor();
    public native GeoPoint getStartPoint();
    public native int getSegChargeLength();
    public native boolean isRightPassArea();
}
