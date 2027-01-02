package com.changan.common.cthuappntfservicev;

/* JADX INFO: loaded from: classes6.dex */
public class Poi {
    private String address;
    private int distance;
    private double lat;
    private double lon;
    private String name;
    private String poiCategory;

    public String getAddress() {
        return this.address;
    }

    public int getDistance() {
        return this.distance;
    }

    public double getLat() {
        return this.lat;
    }

    public double getLon() {
        return this.lon;
    }

    public String getName() {
        return this.name;
    }

    public String getPoiCategory() {
        return this.poiCategory;
    }

    public void setAddress(String str) {
        this.address = str;
    }

    public void setDistance(int i10) {
        this.distance = i10;
    }

    public void setLat(double d10) {
        this.lat = d10;
    }

    public void setLon(double d10) {
        this.lon = d10;
    }

    public void setName(String str) {
        this.name = str;
    }

    public void setPoiCategory(String str) {
        this.poiCategory = str;
    }
}
