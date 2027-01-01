package com.autonavi.jni.ae.route.route;

public class RouteLink {
    public native long getTopoId64();
    public native int getLength();
    public native int getLinkRoadClass();
    public native int getLinkType();
    public native double[] getLinkCoor();
}
