package com.autonavi.jni.ae.route.route;

import com.autonavi.jni.ae.route.model.FormWay;
import com.autonavi.jni.ae.route.model.LinkStatus;

/** 仅编译。运行时使用高德 17.06 的路线对象。 */
public class RouteLink {
    public native long getTopoId64();
    public native int getLength();
    public native int getLinkRoadClass();
    public native int getLinkType();
    public native double[] getLinkCoor();
    public native String getLinkRoadName();
    public native FormWay getLinkFormWay();
    public native int getLinkCityCode();
    public native int getLinkUrID();
    public native int getTileId();
    public native int getLinkOwnership();
    public native boolean isToll();
    public native boolean haveTrafficLights();
    public native boolean isRestricting();
    public native LinkStatus getLinkTrafficStatus();
    public native int getLinkCoorOffset();
    public native int getLinkCoorNum();
    public native double[] getLink3DCoor();
    public native int getLink3DCoorNum();
}
