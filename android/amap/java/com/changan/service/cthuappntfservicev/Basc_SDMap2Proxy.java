package com.changan.service.cthuappntfservicev;

import com.changan.common.cthuappntfservicev.CurrentPosition;
import com.changan.common.cthuappntfservicev.DDSData_Msg;
import com.changan.common.cthuappntfservicev.DriveEventTip;
import com.changan.common.cthuappntfservicev.ExitDirectionResponseData;
import com.changan.common.cthuappntfservicev.FavoriteItemBean;
import com.changan.common.cthuappntfservicev.FavoriteItemBeans_Struct;
import com.changan.common.cthuappntfservicev.GuideStopData;
import com.changan.common.cthuappntfservicev.GuideSuggestPathData;
import com.changan.common.cthuappntfservicev.LaneLine;
import com.changan.common.cthuappntfservicev.ListPoi_Struct;
import com.changan.common.cthuappntfservicev.MixFork;
import com.changan.common.cthuappntfservicev.NaviFacility;
import com.changan.common.cthuappntfservicev.NaviGreenWaveCarSpeed;
import com.changan.common.cthuappntfservicev.NtfListener;
import com.changan.common.cthuappntfservicev.OnChangeNaviPath;
import com.changan.common.cthuappntfservicev.OnUpdateExitDirectionInfo;
import com.changan.common.cthuappntfservicev.Poi;
import com.changan.common.cthuappntfservicev.ProviderMatchedStatus;
import com.changan.common.cthuappntfservicev.RpcException;
import com.changan.common.cthuappntfservicev.SAPAInquireResponseData;
import com.changan.common.cthuappntfservicev.SelectMainPathStatus;
import com.changan.common.cthuappntfservicev.TMCIncidentReport;
import com.changan.common.cthuappntfservicev.TollLaneInfo;
import com.changan.common.cthuappntfservicev.TrafficLightCountdownArray_Struct;
import java.math.BigInteger;

/* JADX INFO: loaded from: classes6.dex */
public class Basc_SDMap2Proxy {
    private static final Basc_SDMap2Proxy INSTANCE = new Basc_SDMap2Proxy();

    private Basc_SDMap2Proxy() {
    }

    public static Basc_SDMap2Proxy getInstance() {
        return INSTANCE;
    }

    private native void initConfig(String str);

    public native int Get_AdCode() throws RpcException;

    public native DDSData_Msg Get_FullDataSDPath() throws RpcException;

    public native FavoriteItemBeans_Struct Get_HomeOrCompany() throws RpcException;

    public native BigInteger Get_TotalDistance() throws RpcException;

    public native int RR_ArroundSearch(String str) throws RpcException;

    public native int RR_SearchNearestPoi(double d10, double d11) throws RpcException;

    public native synchronized void clearReceiveHandlerNtf_AdCode();

    public native synchronized void clearReceiveHandlerNtf_ArroundSearch();

    public native synchronized void clearReceiveHandlerNtf_ChangeNaviPath();

    public native synchronized void clearReceiveHandlerNtf_CurrentPosition();

    public native synchronized void clearReceiveHandlerNtf_DeletePath();

    public native synchronized void clearReceiveHandlerNtf_DriveEventTip();

    public native synchronized void clearReceiveHandlerNtf_DriveReport();

    public native synchronized void clearReceiveHandlerNtf_ExitDirectionResponseData();

    public native synchronized void clearReceiveHandlerNtf_GuideData();

    public native synchronized void clearReceiveHandlerNtf_GuideSuggestPathData();

    public native synchronized void clearReceiveHandlerNtf_HomeOrCompany();

    public native synchronized void clearReceiveHandlerNtf_LaneLine();

    public native synchronized void clearReceiveHandlerNtf_MixForkInfo();

    public native synchronized void clearReceiveHandlerNtf_NaviArriveInfo();

    public native synchronized void clearReceiveHandlerNtf_NaviCongestionInfo();

    public native synchronized void clearReceiveHandlerNtf_NaviFacility();

    public native synchronized void clearReceiveHandlerNtf_NaviGreenWaveCarSpeed();

    public native synchronized void clearReceiveHandlerNtf_NaviStopInfo();

    public native synchronized void clearReceiveHandlerNtf_NaviWeather();

    public native synchronized void clearReceiveHandlerNtf_RemainDistance();

    public native synchronized void clearReceiveHandlerNtf_RequestRoute();

    public native synchronized void clearReceiveHandlerNtf_RequestRouteCompleted();

    public native synchronized void clearReceiveHandlerNtf_SAPAInquireResponseData();

    public native synchronized void clearReceiveHandlerNtf_SdPathFullData();

    public native synchronized void clearReceiveHandlerNtf_SearchNearestPoi();

    public native synchronized void clearReceiveHandlerNtf_SelectMainPathStatus();

    public native synchronized void clearReceiveHandlerNtf_TMCIncidentReport();

    public native synchronized void clearReceiveHandlerNtf_TollLaneInfo();

    public native synchronized void clearReceiveHandlerNtf_TotalDistance();

    public native synchronized void clearReceiveHandlerNtf_TrafficEvent();

    public native synchronized void clearReceiveHandlerNtf_TrafficLightCountdown();

    public native synchronized void clearReceiveHandlerNtf_UpdateExitDirectionInfo();

    public native synchronized void clearReceiveHandlerNtf_UpdateViaPass();

    public native synchronized void clearReceiveHandlerNtf_locinfo();

    public native synchronized void configFreqNtf_AdCode(int i10, int i11);

    public native synchronized void configFreqNtf_ArroundSearch(int i10, int i11);

    public native synchronized void configFreqNtf_ChangeNaviPath(int i10, int i11);

    public native synchronized void configFreqNtf_CurrentPosition(int i10, int i11);

    public native synchronized void configFreqNtf_DeletePath(int i10, int i11);

    public native synchronized void configFreqNtf_DriveEventTip(int i10, int i11);

    public native synchronized void configFreqNtf_DriveReport(int i10, int i11);

    public native synchronized void configFreqNtf_ExitDirectionResponseData(int i10, int i11);

    public native synchronized void configFreqNtf_GuideData(int i10, int i11);

    public native synchronized void configFreqNtf_GuideSuggestPathData(int i10, int i11);

    public native synchronized void configFreqNtf_HomeOrCompany(int i10, int i11);

    public native synchronized void configFreqNtf_LaneLine(int i10, int i11);

    public native synchronized void configFreqNtf_MixForkInfo(int i10, int i11);

    public native synchronized void configFreqNtf_NaviArriveInfo(int i10, int i11);

    public native synchronized void configFreqNtf_NaviCongestionInfo(int i10, int i11);

    public native synchronized void configFreqNtf_NaviFacility(int i10, int i11);

    public native synchronized void configFreqNtf_NaviGreenWaveCarSpeed(int i10, int i11);

    public native synchronized void configFreqNtf_NaviStopInfo(int i10, int i11);

    public native synchronized void configFreqNtf_NaviWeather(int i10, int i11);

    public native synchronized void configFreqNtf_RemainDistance(int i10, int i11);

    public native synchronized void configFreqNtf_RequestRoute(int i10, int i11);

    public native synchronized void configFreqNtf_RequestRouteCompleted(int i10, int i11);

    public native synchronized void configFreqNtf_SAPAInquireResponseData(int i10, int i11);

    public native synchronized void configFreqNtf_SdPathFullData(int i10, int i11);

    public native synchronized void configFreqNtf_SearchNearestPoi(int i10, int i11);

    public native synchronized void configFreqNtf_SelectMainPathStatus(int i10, int i11);

    public native synchronized void configFreqNtf_TMCIncidentReport(int i10, int i11);

    public native synchronized void configFreqNtf_TollLaneInfo(int i10, int i11);

    public native synchronized void configFreqNtf_TotalDistance(int i10, int i11);

    public native synchronized void configFreqNtf_TrafficEvent(int i10, int i11);

    public native synchronized void configFreqNtf_TrafficLightCountdown(int i10, int i11);

    public native synchronized void configFreqNtf_UpdateExitDirectionInfo(int i10, int i11);

    public native synchronized void configFreqNtf_UpdateViaPass(int i10, int i11);

    public native synchronized void configFreqNtf_locinfo(int i10, int i11);

    public native boolean destroy();

    public int getServiceId() {
        return 4692;
    }

    public String getServiceName() {
        return "Basc_SDMap2";
    }

    public void init() {
        init("");
    }

    public native synchronized void setListenerNtf_AdCode(NtfListener<Integer> ntfListener);

    public native synchronized void setListenerNtf_ArroundSearch(NtfListener<ListPoi_Struct> ntfListener);

    public native synchronized void setListenerNtf_ChangeNaviPath(NtfListener<OnChangeNaviPath> ntfListener);

    public native synchronized void setListenerNtf_CurrentPosition(NtfListener<CurrentPosition> ntfListener);

    public native synchronized void setListenerNtf_DeletePath(NtfListener<Long> ntfListener);

    public native synchronized void setListenerNtf_DriveEventTip(NtfListener<DriveEventTip> ntfListener);

    public native synchronized void setListenerNtf_DriveReport(NtfListener<DDSData_Msg> ntfListener);

    public native synchronized void setListenerNtf_ExitDirectionResponseData(NtfListener<ExitDirectionResponseData> ntfListener);

    public native synchronized void setListenerNtf_GuideData(NtfListener<DDSData_Msg> ntfListener);

    public native synchronized void setListenerNtf_GuideSuggestPathData(NtfListener<GuideSuggestPathData> ntfListener);

    public native synchronized void setListenerNtf_HomeOrCompany(NtfListener<FavoriteItemBean> ntfListener);

    public native synchronized void setListenerNtf_LaneLine(NtfListener<LaneLine> ntfListener);

    public native synchronized void setListenerNtf_MixForkInfo(NtfListener<MixFork> ntfListener);

    public native synchronized void setListenerNtf_NaviArriveInfo(NtfListener<GuideStopData> ntfListener);

    public native synchronized void setListenerNtf_NaviCongestionInfo(NtfListener<DDSData_Msg> ntfListener);

    public native synchronized void setListenerNtf_NaviFacility(NtfListener<NaviFacility> ntfListener);

    public native synchronized void setListenerNtf_NaviGreenWaveCarSpeed(NtfListener<NaviGreenWaveCarSpeed> ntfListener);

    public native synchronized void setListenerNtf_NaviStopInfo(NtfListener<GuideStopData> ntfListener);

    public native synchronized void setListenerNtf_NaviWeather(NtfListener<DDSData_Msg> ntfListener);

    public native synchronized void setListenerNtf_RemainDistance(NtfListener<BigInteger> ntfListener);

    public native synchronized void setListenerNtf_RequestRoute(NtfListener<Integer> ntfListener);

    public native synchronized void setListenerNtf_RequestRouteCompleted(NtfListener<Integer> ntfListener);

    public native synchronized void setListenerNtf_SAPAInquireResponseData(NtfListener<SAPAInquireResponseData> ntfListener);

    public native synchronized void setListenerNtf_SdPathFullData(NtfListener<DDSData_Msg> ntfListener);

    public native synchronized void setListenerNtf_SearchNearestPoi(NtfListener<Poi> ntfListener);

    public native synchronized void setListenerNtf_SelectMainPathStatus(NtfListener<SelectMainPathStatus> ntfListener);

    public native synchronized void setListenerNtf_TMCIncidentReport(NtfListener<TMCIncidentReport> ntfListener);

    public native synchronized void setListenerNtf_TollLaneInfo(NtfListener<TollLaneInfo> ntfListener);

    public native synchronized void setListenerNtf_TotalDistance(NtfListener<BigInteger> ntfListener);

    public native synchronized void setListenerNtf_TrafficEvent(NtfListener<DDSData_Msg> ntfListener);

    public native synchronized void setListenerNtf_TrafficLightCountdown(NtfListener<TrafficLightCountdownArray_Struct> ntfListener);

    public native synchronized void setListenerNtf_UpdateExitDirectionInfo(NtfListener<OnUpdateExitDirectionInfo> ntfListener);

    public native synchronized void setListenerNtf_UpdateViaPass(NtfListener<Long> ntfListener);

    public native synchronized void setListenerNtf_locinfo(NtfListener<DDSData_Msg> ntfListener);

    public native synchronized void setProviderMatchedHandler(NtfListener<ProviderMatchedStatus> ntfListener);

    public synchronized void init(String str) {
        initConfig(str);
    }
}
