package com.changan.common.cthuappntfservicev;

/* JADX INFO: loaded from: classes6.dex */
public class ProviderMatchedStatus {
    private int currentCount;
    private boolean online;
    private String providerId;
    private int totalCount;

    public int getCurrentCount() {
        return this.currentCount;
    }

    public String getProviderId() {
        return this.providerId;
    }

    public int getTotalCount() {
        return this.totalCount;
    }

    public boolean isOnline() {
        return this.online;
    }

    public void setCurrentCount(int i10) {
        this.currentCount = i10;
    }

    public void setOnline(boolean z10) {
        this.online = z10;
    }

    public void setProviderId(String str) {
        this.providerId = str;
    }

    public void setTotalCount(int i10) {
        this.totalCount = i10;
    }
}
