package com.changan.service.cthuappntfservicev;

import com.changan.common.cthuappntfservicev.CurrentPosition;
import com.changan.common.cthuappntfservicev.DDSData_Msg;
import com.changan.common.cthuappntfservicev.Destination;
import com.changan.common.cthuappntfservicev.ListPoi_Struct;
import com.changan.common.cthuappntfservicev.Poi;
import com.changan.common.cthuappntfservicev.TmcInfoArr_Struct;
import com.changan.common.cthuappntfservicev.roadLevelType;
import java.math.BigInteger;

/* JADX INFO: loaded from: classes6.dex */
public abstract class Basc_SDMapSkeleton {
    private static Basc_SDMapSkeleton instance;

    public static Basc_SDMapSkeleton getInstance() {
        return instance;
    }

    private native void initConfig(String str);

    public abstract CurrentPosition Get_CurrentPosition();

    public abstract BigInteger Get_LNavResidualDis();

    public abstract DDSData_Msg Get_MapSDPath();

    public abstract int Get_NaviStatus();

    public abstract int Get_ParkingLotStatus();

    public abstract double Get_PoiDistance(String str);

    public abstract Poi Get_getEndPoint();

    public native void Ntf_AlongWaySearch(ListPoi_Struct listPoi_Struct);

    public native void Ntf_Demo(DDSData_Msg dDSData_Msg);

    public native void Ntf_LNavResidualDis(BigInteger bigInteger);

    public native void Ntf_MapSDPath(DDSData_Msg dDSData_Msg);

    public native void Ntf_NaviStatus(int i10);

    public native void Ntf_ParkingLotStatus(int i10);

    public native void Ntf_SdTmcInfoInNavi(TmcInfoArr_Struct tmcInfoArr_Struct);

    public native void Ntf_onNaviDestinationChange(Poi poi);

    public native void Ntf_onRoadLevelChange(roadLevelType roadleveltype);

    public abstract int RR_AlongWaySearch(String str);

    public abstract int RR_NaviToDestination(Destination destination);

    public native void destroy();

    public String getServiceName() {
        return "Basc_SDMap";
    }

    public void init() {
        init("");
    }

    public synchronized void init(String str) {
        instance = this;
        initConfig(str);
    }
}
