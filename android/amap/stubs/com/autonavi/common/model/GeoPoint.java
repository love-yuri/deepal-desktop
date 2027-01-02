package com.autonavi.common.model;

/** 编译期签名。坐标沿用高德的点选结果。 */
public abstract class GeoPoint {
    public abstract double getLatitude();
    public abstract double getLongitude();
}
