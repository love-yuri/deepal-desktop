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
import com.changan.common.cthuappntfservicev.OnChangeNaviPath;
import com.changan.common.cthuappntfservicev.OnUpdateExitDirectionInfo;
import com.changan.common.cthuappntfservicev.Poi;
import com.changan.common.cthuappntfservicev.SAPAInquireResponseData;
import com.changan.common.cthuappntfservicev.SelectMainPathStatus;
import com.changan.common.cthuappntfservicev.TMCIncidentReport;
import com.changan.common.cthuappntfservicev.TollLaneInfo;
import com.changan.common.cthuappntfservicev.TrafficLightCountdownArray_Struct;
import java.math.BigInteger;

/* JADX INFO: loaded from: classes6.dex */
public abstract class Basc_SDMap2Skeleton {
    private static Basc_SDMap2Skeleton instance;

    public static Basc_SDMap2Skeleton getInstance() {
        return instance;
    }

    private native void initConfig(String str);

    public abstract int Get_AdCode();

    public abstract DDSData_Msg Get_FullDataSDPath();

    public abstract FavoriteItemBeans_Struct Get_HomeOrCompany();

    public abstract BigInteger Get_TotalDistance();

    public native void Ntf_AdCode(int i10);

    public native void Ntf_ArroundSearch(ListPoi_Struct listPoi_Struct);

    public native void Ntf_ChangeNaviPath(OnChangeNaviPath onChangeNaviPath);

    public native void Ntf_CurrentPosition(CurrentPosition currentPosition);

    public native void Ntf_DeletePath(long j10);

    public native void Ntf_DriveEventTip(DriveEventTip driveEventTip);

    public native void Ntf_DriveReport(DDSData_Msg dDSData_Msg);

    public native void Ntf_ExitDirectionResponseData(ExitDirectionResponseData exitDirectionResponseData);

    public native void Ntf_GuideData(DDSData_Msg dDSData_Msg);

    public native void Ntf_GuideSuggestPathData(GuideSuggestPathData guideSuggestPathData);

    public native void Ntf_HomeOrCompany(FavoriteItemBean favoriteItemBean);

    public native void Ntf_LaneLine(LaneLine laneLine);

    public native void Ntf_MixForkInfo(MixFork mixFork);

    public native void Ntf_NaviArriveInfo(GuideStopData guideStopData);

    public native void Ntf_NaviCongestionInfo(DDSData_Msg dDSData_Msg);

    public native void Ntf_NaviFacility(NaviFacility naviFacility);

    public native void Ntf_NaviGreenWaveCarSpeed(NaviGreenWaveCarSpeed naviGreenWaveCarSpeed);

    public native void Ntf_NaviStopInfo(GuideStopData guideStopData);

    public native void Ntf_NaviWeather(DDSData_Msg dDSData_Msg);

    public native void Ntf_RemainDistance(BigInteger bigInteger);

    public native void Ntf_RequestRoute(int i10);

    public native void Ntf_RequestRouteCompleted(int i10);

    public native void Ntf_SAPAInquireResponseData(SAPAInquireResponseData sAPAInquireResponseData);

    public native void Ntf_SdPathFullData(DDSData_Msg dDSData_Msg);

    public native void Ntf_SearchNearestPoi(Poi poi);

    public native void Ntf_SelectMainPathStatus(SelectMainPathStatus selectMainPathStatus);

    public native void Ntf_TMCIncidentReport(TMCIncidentReport tMCIncidentReport);

    public native void Ntf_TollLaneInfo(TollLaneInfo tollLaneInfo);

    public native void Ntf_TotalDistance(BigInteger bigInteger);

    public native void Ntf_TrafficEvent(DDSData_Msg dDSData_Msg);

    public native void Ntf_TrafficLightCountdown(TrafficLightCountdownArray_Struct trafficLightCountdownArray_Struct);

    public native void Ntf_UpdateExitDirectionInfo(OnUpdateExitDirectionInfo onUpdateExitDirectionInfo);

    public native void Ntf_UpdateViaPass(long j10);

    public native void Ntf_locinfo(DDSData_Msg dDSData_Msg);

    public abstract int RR_ArroundSearch(String str);

    public abstract int RR_SearchNearestPoi(double d10, double d11);

    public native void destroy();

    public String getServiceName() {
        return "Basc_SDMap2";
    }

    public void init() {
        init("");
    }

    public synchronized void init(String str) {
        instance = this;
        initConfig(str);
    }
}
