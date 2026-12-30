package androidx.core.app;

import android.app.Activity;
import android.app.Application;
import android.app.AppComponentFactory;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.ContentProvider;
import android.content.Intent;

/** 编译期替身：运行时由高德 APK 里的同名类提供。这些方法在高德自带的 androidx 里都是 final。 */
public class CoreComponentFactory extends AppComponentFactory {
    public final Application instantiateApplication(ClassLoader cl, String className) {
        return null;
    }

    public final Activity instantiateActivity(ClassLoader cl, String className, Intent intent) {
        return null;
    }

    public final Service instantiateService(ClassLoader cl, String className, Intent intent) {
        return null;
    }

    public final BroadcastReceiver instantiateReceiver(ClassLoader cl, String className, Intent intent) {
        return null;
    }

    public final ContentProvider instantiateProvider(ClassLoader cl, String className) {
        return null;
    }
}
