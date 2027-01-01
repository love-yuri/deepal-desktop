package com.autonavi.jni.ajx3.ajx_biz;

import com.autonavi.jni.ajx3.bizorder.adapter.IBizRollbackCallBack;

/** 仅编译，使用高德 17.06 自带的资源管理器。 */
public class BizEntry {
    public static native BizEntry getInstance();
    public native String useAndFrozenBundle(String name);
    public native void onRollback(String request, IBizRollbackCallBack callback);
}
