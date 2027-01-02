package com.changan.common.cthuappntfservicev;

/* JADX INFO: loaded from: classes6.dex */
public class TrafficLightCountdown {
    private LightInfo lightInfo;
    private long linkID;
    private long linkIndex;
    private long pathID;
    private Coord2DDouble position;
    private long segmentIndex;

    public LightInfo getLightInfo() {
        return this.lightInfo;
    }

    public long getLinkID() {
        return this.linkID;
    }

    public long getLinkIndex() {
        return this.linkIndex;
    }

    public long getPathID() {
        return this.pathID;
    }

    public Coord2DDouble getPosition() {
        return this.position;
    }

    public long getSegmentIndex() {
        return this.segmentIndex;
    }

    public void setLightInfo(LightInfo lightInfo) {
        this.lightInfo = lightInfo;
    }

    public void setLinkID(long j10) {
        this.linkID = j10;
    }

    public void setLinkIndex(long j10) {
        this.linkIndex = j10;
    }

    public void setPathID(long j10) {
        this.pathID = j10;
    }

    public void setPosition(Coord2DDouble coord2DDouble) {
        this.position = coord2DDouble;
    }

    public void setSegmentIndex(long j10) {
        this.segmentIndex = j10;
    }
}
