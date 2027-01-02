package com.changan.service.cthuappntfservicev;

import com.changan.common.cthuappntfservicev.DDSData_Msg;
import com.changan.common.cthuappntfservicev.carCabin_Secure_Basic_SDMap_Info_Ntf_NaviarriveInfo_DDSData_Msg;

/* JADX INFO: loaded from: classes6.dex */
public abstract class Basic_SDMap_InfoSkeleton {
    private static Basic_SDMap_InfoSkeleton instance;

    public static Basic_SDMap_InfoSkeleton getInstance() {
        return instance;
    }

    private native void initConfig(String str);

    public native void Ntf_AppointLanesInfo(DDSData_Msg dDSData_Msg);

    public native void Ntf_CameraInfoArr(DDSData_Msg dDSData_Msg);

    public native void Ntf_CameradynamicsArr(DDSData_Msg dDSData_Msg);

    public native void Ntf_GateInfo(DDSData_Msg dDSData_Msg);

    public native void Ntf_LocInfo(DDSData_Msg dDSData_Msg);

    public native void Ntf_NavMainPathInfo(DDSData_Msg dDSData_Msg);

    public native void Ntf_NaviArriveExtensionArr(DDSData_Msg dDSData_Msg);

    public native void Ntf_NaviGreenWaveSpeedArr(DDSData_Msg dDSData_Msg);

    public native void Ntf_NaviInfoArr(DDSData_Msg dDSData_Msg);

    public native void Ntf_NaviStopInfo(DDSData_Msg dDSData_Msg);

    public native void Ntf_NaviarriveInfo(carCabin_Secure_Basic_SDMap_Info_Ntf_NaviarriveInfo_DDSData_Msg carcabin_secure_basic_sdmap_info_ntf_naviarriveinfo_ddsdata_msg);

    public native void Ntf_RoadSpeed(DDSData_Msg dDSData_Msg);

    public native void Ntf_TrafficLightCountdownArr(DDSData_Msg dDSData_Msg);

    public native void destroy();

    public String getServiceName() {
        return "Basic_SDMap_Info";
    }

    public void init() {
        init("");
    }

    public synchronized void init(String str) {
        instance = this;
        initConfig(str);
    }
}
