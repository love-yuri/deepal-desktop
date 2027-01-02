package com.changan.service.cthuappntfservicev;

import com.changan.common.cthuappntfservicev.CurrentPosition;
import com.changan.common.cthuappntfservicev.DDSData_Msg;
import com.changan.common.cthuappntfservicev.Destination;
import com.changan.common.cthuappntfservicev.ListPoi_Struct;
import com.changan.common.cthuappntfservicev.NtfListener;
import com.changan.common.cthuappntfservicev.Poi;
import com.changan.common.cthuappntfservicev.ProviderMatchedStatus;
import com.changan.common.cthuappntfservicev.RpcException;
import com.changan.common.cthuappntfservicev.TmcInfoArr_Struct;
import com.changan.common.cthuappntfservicev.roadLevelType;
import java.math.BigInteger;

/* JADX INFO: loaded from: classes6.dex */
public class Basc_SDMapProxy {
    private static final Basc_SDMapProxy INSTANCE = new Basc_SDMapProxy();

    private Basc_SDMapProxy() {
    }

    public static Basc_SDMapProxy getInstance() {
        return INSTANCE;
    }

    private native void initConfig(String str);

    public native CurrentPosition Get_CurrentPosition() throws RpcException;

    public native BigInteger Get_LNavResidualDis() throws RpcException;

    public native DDSData_Msg Get_MapSDPath() throws RpcException;

    public native int Get_NaviStatus() throws RpcException;

    public native int Get_ParkingLotStatus() throws RpcException;

    public native double Get_PoiDistance(String str) throws RpcException;

    public native Poi Get_getEndPoint() throws RpcException;

    public native int RR_AlongWaySearch(String str) throws RpcException;

    public native int RR_NaviToDestination(Destination destination) throws RpcException;

    public native synchronized void clearReceiveHandlerNtf_AlongWaySearch();

    public native synchronized void clearReceiveHandlerNtf_Demo();

    public native synchronized void clearReceiveHandlerNtf_LNavResidualDis();

    public native synchronized void clearReceiveHandlerNtf_MapSDPath();

    public native synchronized void clearReceiveHandlerNtf_NaviStatus();

    public native synchronized void clearReceiveHandlerNtf_ParkingLotStatus();

    public native synchronized void clearReceiveHandlerNtf_SdTmcInfoInNavi();

    public native synchronized void clearReceiveHandlerNtf_onNaviDestinationChange();

    public native synchronized void clearReceiveHandlerNtf_onRoadLevelChange();

    public native synchronized void configFreqNtf_AlongWaySearch(int i10, int i11);

    public native synchronized void configFreqNtf_Demo(int i10, int i11);

    public native synchronized void configFreqNtf_LNavResidualDis(int i10, int i11);

    public native synchronized void configFreqNtf_MapSDPath(int i10, int i11);

    public native synchronized void configFreqNtf_NaviStatus(int i10, int i11);

    public native synchronized void configFreqNtf_ParkingLotStatus(int i10, int i11);

    public native synchronized void configFreqNtf_SdTmcInfoInNavi(int i10, int i11);

    public native synchronized void configFreqNtf_onNaviDestinationChange(int i10, int i11);

    public native synchronized void configFreqNtf_onRoadLevelChange(int i10, int i11);

    public native boolean destroy();

    public int getServiceId() {
        return 2636;
    }

    public String getServiceName() {
        return "Basc_SDMap";
    }

    public void init() {
        init("");
    }

    public native synchronized void setListenerNtf_AlongWaySearch(NtfListener<ListPoi_Struct> ntfListener);

    public native synchronized void setListenerNtf_Demo(NtfListener<DDSData_Msg> ntfListener);

    public native synchronized void setListenerNtf_LNavResidualDis(NtfListener<BigInteger> ntfListener);

    public native synchronized void setListenerNtf_MapSDPath(NtfListener<DDSData_Msg> ntfListener);

    public native synchronized void setListenerNtf_NaviStatus(NtfListener<Integer> ntfListener);

    public native synchronized void setListenerNtf_ParkingLotStatus(NtfListener<Integer> ntfListener);

    public native synchronized void setListenerNtf_SdTmcInfoInNavi(NtfListener<TmcInfoArr_Struct> ntfListener);

    public native synchronized void setListenerNtf_onNaviDestinationChange(NtfListener<Poi> ntfListener);

    public native synchronized void setListenerNtf_onRoadLevelChange(NtfListener<roadLevelType> ntfListener);

    public native synchronized void setProviderMatchedHandler(NtfListener<ProviderMatchedStatus> ntfListener);

    public synchronized void init(String str) {
        initConfig(str);
    }
}
