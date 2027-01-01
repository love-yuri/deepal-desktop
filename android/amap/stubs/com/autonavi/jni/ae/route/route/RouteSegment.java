package com.autonavi.jni.ae.route.route;

public class RouteSegment {
    public native int getMainAction();
    public native int getAssistAction();
    public native int getSegLength();
    public native int getLinkCount();
    public native RouteLink getLink(int index);
}
