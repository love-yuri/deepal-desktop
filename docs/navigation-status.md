# 高德路线诊断

在已连接车机的 ADB shell 里查询正在运行的桌面。查询不启动导航、不改变登录状态，也不会请求智驾接管。

```sh
dumpsys activity yuri.deepal.desktop/dev.deepal.desktop.DesktopActivity navigation-status
```

查看 `DeepalNavigation` 一行。没有该行时，先核对桌面版本和进程是否在运行。输出只保存在内存中，重启应用后重新计数。输出不含账号、路线编号、目的地或坐标。

| 字段 | 读法 |
| --- | --- |
| `phone` | 主进程最近一次处理手机消息的结果。`none` 表示还没处理消息，`route_requested` 或 `place_requested` 表示已请求打开规划页。其余可能为 `duplicate`、`no_host`、`incomplete`、`open_failed`。 |
| `phoneAgeMs` | 最近一次处理手机消息距今的毫秒数。只用于对照操作时间，不能证明选中了手机的同一条路线。 |
| `guide` | `unavailable` 表示当前无监听器，`waiting` 表示等待回调，`inactive` 表示仅收到了停止事件。只有 `active` 表示已读取当前实车主路线并有近期引导更新。 |
| `guide=invalid` | `stage` 区分引导消息格式、引导进度校验、路线读取三个阶段，分别为 `payload`、`progress`、`route`。`reason` 是该次校验失败原因。 |
| `guide=stale` 或 `ended` | 距上次更新已满 5 秒，或当前路线已结束。此时旧计数不能当作还在引导。 |
| `sequence`、`updates` | 本次托管期间读取的路线序号和该条路线收到的更新次数。新路线从第 1 次更新开始。 |
| `segments`、`links`、`points` | 路段、道路链接和形状点数量。 |
| `publisher` | 智驾域 DDS 发布器状态：`unavailable` 表示当前设备缺少车端 DDS 配置、不支持 arm64，或初始化失败（见 `lastError`），`idle` 表示尚未随托管地图启动，`ready` 表示已启动。后面依次是成功发送的主路线次数 `routeSends`、引导次数 `progressSends`、剩余里程次数 `remainSends`、定位次数 `locationSends`、结束次数 `stopSends`、道路等级次数 `roadLevelSends` 和最近一次 `Ntf_NaviStatus` 值。`speedLinks` 是主路线中带非零车速的道路数，`requests` 是车端服务接口收到的查询次数（`status`、`end`、`pos`、`map2`）。失败时附带 `lastError`。这些计数只表示本进程调用发送接口或收到查询，不代表智驾域已接受路线。 |
| `domainAck` | 当前没有智驾域接收侧的独立确认通道，固定为 `unavailable`。 |

## 驻车复测

1. 记录原厂账号状态、桌面包版本和测试时间。先查询一次作为基线。
2. 用手机发送路线，在车机高德中选择开始导航。先检查 `phone`，再检查 `guide`。
3. 间隔几秒查询两次。只有读到路线且更新计数增加，才能确认本机正在持续接收引导。
4. 在高德中结束导航，检查路线是否释放。切换路线应产生新的序号。切换或读取失败后不能继续使用旧路线。

智驾域验收还需要把实际发送记录和接收侧对同一条路线的确认对应起来。原厂进程存在、规划页打开、NCA 状态变化、进程内回调成功都不能单独证明接收成功；`publisher=ready` 和发送计数也只表示本机发布，`domainAck=unavailable` 时仍缺少接收侧确认。
