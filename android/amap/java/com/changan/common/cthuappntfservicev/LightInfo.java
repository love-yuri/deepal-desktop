package com.changan.common.cthuappntfservicev;

/* JADX INFO: loaded from: classes6.dex */
public class LightInfo {
    private String desc;
    private int dir;
    private LightStateT[] lightStates;
    private int showType;
    private int waitNum;

    public String getDesc() {
        return this.desc;
    }

    public int getDir() {
        return this.dir;
    }

    public LightStateT[] getLightStates() {
        return this.lightStates;
    }

    public int getShowType() {
        return this.showType;
    }

    public int getWaitNum() {
        return this.waitNum;
    }

    public void setDesc(String str) {
        this.desc = str;
    }

    public void setDir(int i10) {
        this.dir = i10;
    }

    public void setLightStates(LightStateT[] lightStateTArr) {
        this.lightStates = lightStateTArr;
    }

    public void setShowType(int i10) {
        this.showType = i10;
    }

    public void setWaitNum(int i10) {
        this.waitNum = i10;
    }
}
