package com.autonavi.common.model;

import java.util.HashMap;

/** 仅供编译，运行时由内置高德提供。 */
public interface POI {
    String getId();
    String getName();
    String getAddr();
    String getType();
    String getIndustry();
    GeoPoint getPoint();
    HashMap<String, Object> getPoiExtra();
}
