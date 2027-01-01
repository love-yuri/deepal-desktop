# 托管用的高德主界面子类。
# 做成子类只为接管 setRequestedOrientation：高德手机版页面会请求竖屏（1/2/7 等）或随页面方向旋转，
# 连带把整块屏幕转成竖屏/让桌面掉出横屏布局，这里一律按回横屏（sensorLandscape = 6）。
# 单独汇编后并入桌面的 classes9.dex，编译时无需引入高德的类。
.class public Ldev/deepal/desktop/shell/HostedNaviActivity;
.super Lcom/autonavi/map/activity/NewMapActivity;

.method public constructor <init>()V
    .locals 0
    invoke-direct {p0}, Lcom/autonavi/map/activity/NewMapActivity;-><init>()V
    return-void
.end method

.method public setRequestedOrientation(I)V
    .locals 0
    const/4 p1, 0x6
    invoke-super {p0, p1}, Lcom/autonavi/map/activity/NewMapActivity;->setRequestedOrientation(I)V
    return-void
.end method
