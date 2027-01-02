package com.changan.common.cthuappntfservicev;

/* JADX INFO: loaded from: classes6.dex */
public class RpcException extends Exception {
    private final int code;

    public RpcException(int i10) {
        super("rpc fail, code: " + i10);
        this.code = i10;
    }

    public int getCode() {
        return this.code;
    }
}
