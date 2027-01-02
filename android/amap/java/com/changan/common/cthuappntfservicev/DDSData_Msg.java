package com.changan.common.cthuappntfservicev;

/* JADX INFO: loaded from: classes6.dex */
public class DDSData_Msg {
    private int[] payload;
    private double timestamp;
    private String topic;

    public int[] getPayload() {
        return this.payload;
    }

    public double getTimestamp() {
        return this.timestamp;
    }

    public String getTopic() {
        return this.topic;
    }

    public void setPayload(int[] iArr) {
        this.payload = iArr;
    }

    public void setTimestamp(double d10) {
        this.timestamp = d10;
    }

    public void setTopic(String str) {
        this.topic = str;
    }
}
