package com.autonavi.jni.ajx3.platform.ackor;

/** 仅编译。通过运行中的 AJX 读取实际生效的资源。 */
public class AjxFileInfo {
    public static native byte[] getFileDataByPath(String path);
}
