package com.changan.common.cthuappntfservicev;

/* JADX INFO: loaded from: classes6.dex */
public class ExitDirectionResponseData {
    private ExitDirection ExitDirection;
    private int bValid;
    private int isAnyExit;
    private int requestID;

    public int getBValid() {
        return this.bValid;
    }

    public ExitDirection getExitDirection() {
        return this.ExitDirection;
    }

    public int getIsAnyExit() {
        return this.isAnyExit;
    }

    public int getRequestID() {
        return this.requestID;
    }

    public void setBValid(int i10) {
        this.bValid = i10;
    }

    public void setExitDirection(ExitDirection exitDirection) {
        this.ExitDirection = exitDirection;
    }

    public void setIsAnyExit(int i10) {
        this.isAnyExit = i10;
    }

    public void setRequestID(int i10) {
        this.requestID = i10;
    }
}
