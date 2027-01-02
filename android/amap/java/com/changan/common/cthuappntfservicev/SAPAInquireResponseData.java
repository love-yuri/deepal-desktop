package com.changan.common.cthuappntfservicev;

/* JADX INFO: loaded from: classes6.dex */
public class SAPAInquireResponseData {
    private int bValid;
    private int isfindRemainPath;
    private int requestID;
    private NaviFacility[] serviceAreaInfo;

    public int getBValid() {
        return this.bValid;
    }

    public int getIsfindRemainPath() {
        return this.isfindRemainPath;
    }

    public int getRequestID() {
        return this.requestID;
    }

    public NaviFacility[] getServiceAreaInfo() {
        return this.serviceAreaInfo;
    }

    public void setBValid(int i10) {
        this.bValid = i10;
    }

    public void setIsfindRemainPath(int i10) {
        this.isfindRemainPath = i10;
    }

    public void setRequestID(int i10) {
        this.requestID = i10;
    }

    public void setServiceAreaInfo(NaviFacility[] naviFacilityArr) {
        this.serviceAreaInfo = naviFacilityArr;
    }
}
