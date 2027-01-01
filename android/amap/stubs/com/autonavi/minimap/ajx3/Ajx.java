package com.autonavi.minimap.ajx3;

/** 仅编译。17.06 进程内事件总线。 */
public class Ajx {
    public interface BroadcastReceiver {
        void onBroadcastReceive(String name, Object[] args);
    }
    public static native Ajx l();
    public native void b(String name, BroadcastReceiver receiver);
    public native void F(String name, BroadcastReceiver receiver);
}
