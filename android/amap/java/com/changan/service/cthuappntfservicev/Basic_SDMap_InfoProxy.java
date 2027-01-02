package com.changan.service.cthuappntfservicev;

import com.changan.common.cthuappntfservicev.DDSData_Msg;
import com.changan.common.cthuappntfservicev.NtfListener;
import com.changan.common.cthuappntfservicev.ProviderMatchedStatus;
import com.changan.common.cthuappntfservicev.carCabin_Secure_Basic_SDMap_Info_Ntf_NaviarriveInfo_DDSData_Msg;

/* JADX INFO: loaded from: classes6.dex */
public class Basic_SDMap_InfoProxy {
    private static final Basic_SDMap_InfoProxy INSTANCE = new Basic_SDMap_InfoProxy();

    private Basic_SDMap_InfoProxy() {
    }

    public static Basic_SDMap_InfoProxy getInstance() {
        return INSTANCE;
    }

    private native void initConfig(String str);

    public native synchronized void clearReceiveHandlerNtf_AppointLanesInfo();

    public native synchronized void clearReceiveHandlerNtf_CameraInfoArr();

    public native synchronized void clearReceiveHandlerNtf_CameradynamicsArr();

    public native synchronized void clearReceiveHandlerNtf_GateInfo();

    public native synchronized void clearReceiveHandlerNtf_LocInfo();

    public native synchronized void clearReceiveHandlerNtf_NavMainPathInfo();

    public native synchronized void clearReceiveHandlerNtf_NaviArriveExtensionArr();

    public native synchronized void clearReceiveHandlerNtf_NaviGreenWaveSpeedArr();

    public native synchronized void clearReceiveHandlerNtf_NaviInfoArr();

    public native synchronized void clearReceiveHandlerNtf_NaviStopInfo();

    public native synchronized void clearReceiveHandlerNtf_NaviarriveInfo();

    public native synchronized void clearReceiveHandlerNtf_RoadSpeed();

    public native synchronized void clearReceiveHandlerNtf_TrafficLightCountdownArr();

    public native synchronized void configFreqNtf_AppointLanesInfo(int i10, int i11);

    public native synchronized void configFreqNtf_CameraInfoArr(int i10, int i11);

    public native synchronized void configFreqNtf_CameradynamicsArr(int i10, int i11);

    public native synchronized void configFreqNtf_GateInfo(int i10, int i11);

    public native synchronized void configFreqNtf_LocInfo(int i10, int i11);

    public native synchronized void configFreqNtf_NavMainPathInfo(int i10, int i11);

    public native synchronized void configFreqNtf_NaviArriveExtensionArr(int i10, int i11);

    public native synchronized void configFreqNtf_NaviGreenWaveSpeedArr(int i10, int i11);

    public native synchronized void configFreqNtf_NaviInfoArr(int i10, int i11);

    public native synchronized void configFreqNtf_NaviStopInfo(int i10, int i11);

    public native synchronized void configFreqNtf_NaviarriveInfo(int i10, int i11);

    public native synchronized void configFreqNtf_RoadSpeed(int i10, int i11);

    public native synchronized void configFreqNtf_TrafficLightCountdownArr(int i10, int i11);

    public native boolean destroy();

    public int getServiceId() {
        return 5674;
    }

    public String getServiceName() {
        return "Basic_SDMap_Info";
    }

    public void init() {
        init("");
    }

    public native synchronized void setListenerNtf_AppointLanesInfo(NtfListener<DDSData_Msg> ntfListener);

    public native synchronized void setListenerNtf_CameraInfoArr(NtfListener<DDSData_Msg> ntfListener);

    public native synchronized void setListenerNtf_CameradynamicsArr(NtfListener<DDSData_Msg> ntfListener);

    public native synchronized void setListenerNtf_GateInfo(NtfListener<DDSData_Msg> ntfListener);

    public native synchronized void setListenerNtf_LocInfo(NtfListener<DDSData_Msg> ntfListener);

    public native synchronized void setListenerNtf_NavMainPathInfo(NtfListener<DDSData_Msg> ntfListener);

    public native synchronized void setListenerNtf_NaviArriveExtensionArr(NtfListener<DDSData_Msg> ntfListener);

    public native synchronized void setListenerNtf_NaviGreenWaveSpeedArr(NtfListener<DDSData_Msg> ntfListener);

    public native synchronized void setListenerNtf_NaviInfoArr(NtfListener<DDSData_Msg> ntfListener);

    public native synchronized void setListenerNtf_NaviStopInfo(NtfListener<DDSData_Msg> ntfListener);

    public native synchronized void setListenerNtf_NaviarriveInfo(NtfListener<carCabin_Secure_Basic_SDMap_Info_Ntf_NaviarriveInfo_DDSData_Msg> ntfListener);

    public native synchronized void setListenerNtf_RoadSpeed(NtfListener<DDSData_Msg> ntfListener);

    public native synchronized void setListenerNtf_TrafficLightCountdownArr(NtfListener<DDSData_Msg> ntfListener);

    public native synchronized void setProviderMatchedHandler(NtfListener<ProviderMatchedStatus> ntfListener);

    public synchronized void init(String str) {
        initConfig(str);
    }
}
