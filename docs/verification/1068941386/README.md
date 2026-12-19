# Google Maps 26.51.00.1043628008 适配验收

2026 年 12 月 19 日，Pixel 11 Pro XL，Android 17（API 37），Maps `1068941386`。本次核验了高德搜索、地点卡、高德双端点路线预览和 OpenStreetMap 矢量地图。百度和 OSM 路线使用固定数据做了独立解码。实时导航没有在该版启动或实地验证。

## 安装身份

通过 `pm path` 从同一次安装提取 5 个 APK，共 124,291,860 字节。所有文件的设备端和本地 SHA-256 逐一相等，`apksigner verify` 通过，v3 和 v3.1 签名证书分别与 26.49 基准一致。[文件摘要](transport-bindings.json)中的 `target.apks` 记录文件名和摘要。原始 APK 留在本地构建目录。

| 文件 | 字节 |
| --- | ---: |
| `base.apk` | 75,125,242 |
| `split_config.arm64_v8a.apk` | 44,467,808 |
| `split_config.en.apk` | 1,310,930 |
| `split_config.xxhdpi.apk` | 1,458,454 |
| `split_config.zh.apk` | 1,929,426 |

模块基于图渡 0.18.1（37）构建，沿用设备已有的高德地点搜索、路线跟随高德、OSM 地图和定位授权。常规验收 APK 的 SHA-256 为 `f331f4bdb8859fd4439b52b3cde02a4b7ffd4b62a24fe06d76132c1a3c2f09ca`。已检查现代 API 最低和目标版本均为 102，入口为 `com.ypemc.mapferry.hook.MapsSearchEntry`，作用域只有 `com.google.android.apps.maps`。观测构建与模拟回退构建单独使用。

## 适配证据

- [搜索映射](transport-bindings.json)覆盖新版 74 个类、55 个方法、67 个字段。手机扫描的 177 个唯一结果与桌面相符。旧契约中有 11 项缺失、9 项歧义，未直接将扫描结果作为运行配置。新版联想模型 `axne` 同时保留当前查询与消息，`axng.a` 接收三个参数。
- [独立调用路径](feature-relations.json)与映射的 23 个关键点相符。最近文字查询经 `axrm.f` 的空坐标分支进入 `avot.e`。[正式请求](standard-transport.json)由 `avov.c` 发起，`avhf.f` 从已登记的订阅者读取同一请求。普通详情经 `astl.c`，取消登记经包内可见的 `asgb.c`。
- [地图和路线附加映射](services.json)按完整 APK 集核对。[路线分发](route-transport.json)中，预览和在线重算均经过 `bzue.aA`。回调 `axqo` 的在线分支为 15，离线分支为 16。26.49 在线分支仍为 19。地图选点文字的资源编号也已按该版核对。
- [打包配置](../../../app/src/main/assets/locator/verified/1068941386.json)同时核对版本号和 APK 集。其他语言包、分辨率、架构或重新打包的安装未在本轮核验。

## 搜索与地点卡

只观察 Google 原生路径的[五组对照](observation.json)均使用「星巴克」。输入停顿和填词均无正式请求。键盘与最近文字查询各执行一次、关联一次成功回调、消费一次响应，并分别显示原生列表。两组 Google 响应中检查的地点行均为 0。点选具体地点时，卡片主标题为英文品牌，中文副标题与所点行相同，68 次页头绑定的地点标识均与本次点击一致。

高德前台验收使用手机实际取得的近期大陆定位。下表中的广州地标是查询目标。附近检索仅记录汇总数量。

| 操作 | 结果 |
| --- | --- |
| 冷启动输入「广州塔」并按搜索键 | 10 条联想，10 条正式结果，首屏 8 行，原生图层报告 10 个标记。选「广州塔地下停车场」后主标题逐字一致，搜索框保留「广州塔」，有详情回调。 |
| 从首页联想点「广州塔广场」 | 卡片主标题与搜索框均为「广州塔广场」，有详情回调。 |
| 填入「广州塔(西登塔入口)」再按搜索键 | 填词后停留在编辑页。正式搜索返回 1 条，自动打开「广州塔观光区西登塔」。临时计数包在交付前核对高德返回名与该标题完全相同，搜索框保留含括号的原词。 |
| 直接点「广州塔(西登塔入口)」联想 | 三次连续读取主标题与搜索框均为所点名称。该次只有标题，未观察到详情交付，不能据此确认有完整在线详情。 |
| 点击「星巴克」文字历史 | 高德交付 1 次，10 条结果，首屏 8 行，原生图层报告 10 个标记。 |
| 平移和返回 | 对「广州塔」的结果收起列表后，两轮反向平移均有 7 组可见红色区域随地图共同移动，逐组与共同位移相差不超过 6 像素。返回后两次检查均为 0。可见区域数不代表图层持有的标记数。 |

## 地图

| 北京天安门 | 广州塔 |
| --- | --- |
| ![北京默认地图上的城楼、端门与广场标记](beijing.png) | ![广州塔附近的站点、售票处和观景平台](guangzhou.png) |

以上为常规验收包的公开视口局部截图。底图使用 [OpenStreetMap 贡献者](https://www.openstreetmap.org/copyright)的数据，由 [OpenFreeMap](https://openfreemap.org/) 提供。高德地点通过 Maps 原生图层显示。

- 跨城动画中，原来最后一轮检查只得到 2 次连续匹配，9 个和 14 个标注请求分别错过稳定视口。26.51 把每隔 160 毫秒的复查次数上限从 11 提到 16。北京与广州连续切换 4 次都确认了稳定视口，其中 3 次在第 13 次复查才确认。仍要求连续 3 次匹配，视口不确定时保留原标注。
- 点北京「天安门-城楼」图标、广州「广州塔-珠江摄影观景平台」文字，卡片标题均匹配，详情已交付，搜索框保持原状，返回后回到地图。广州曾点观景平台图标附近却打开相邻的「广州塔西售票处」。密集点位应核对卡片主标题。
- 切换卫星图与默认地图各触发一次地图重建。分别重新打开菜单核对选中项，恢复默认后 OSM 两层均有交付。东京站视口停稳后继续观察 4 秒，未新增模块图块。切换动画内的请求另计。

## 路线

在 Maps 原生路线页分别选择「广州塔地下停车场」和「天河体育中心体育场」，起点和终点各收到 10 条高德联想。每次编辑后，当前栏名称与所选行逐字相同，另一栏保留原值。两次编辑各触发一次高德规划和响应。交换端点后名称对调并重新规划。

最终包驾车 45 分钟、公交 26 分钟、步行 1 小时 4 分钟。切换标签没有重复提交。驾车预览连续前进两步，看到三个不同步骤，连续后退两次按原顺序恢复。公交首项展开时有步行接驳、地铁 3 号线与乘坐 3 站。时长和可用方案会随查询时间变化。

独立 ART 用固定北京地标验证高德、百度的驾车、步行、公交和 OSM 的驾车、步行。对 WGS84 和 GCJ-02 分别检查原生模型中的方案数、出行方式、距离、时间和三点轨迹，另测无路线状态。导航、重算与到达只核对了成员绑定和相关分发路径。

## 回退与恢复

临时验证包关闭供应商联想，使用公开词「广州塔」和模块内部模拟条件。没有改系统定位、联网策略或 LSPosed 全局开关。

| 条件 | 实测 |
| --- | --- |
| 境外或边界不确定 | 从键盘请求暂缓到恢复 Google 约 158 毫秒，恢复一次。 |
| 无定位 | 等待约 2.5 秒，记录到 2503 毫秒，包含调度开销，恢复一次。 |
| 模拟服务错误 | 恢复 Google 一次，原生卡片可打开。 |
| 返回后延迟 5 秒交付 | 任务已取消，旧响应未覆盖首页。 |
| 模块在载入时退出 | 无业务注册，Google 联想和卡片可用。 |
| 恢复原版 0.18.1 | 原包未收录 26.51。重新启动后完成候选扫描，扫描内容与测试前一致。 |

回退对照时用备份恢复图渡，核对原包摘要、三项开关、来源和 Maps 全部安装文件，均与测试前一致。随后在设备上重新安装并保留本次常规验收包，确认 APK 摘要与上述构建一致。Maps 冷启动后记录到 `maps-installed-profile-ready` 和 `provider-map-road=true`。已清理诊断标记并还原临时日志级别。公开测试词可能留在 Maps 最近记录中。

## 复现

在仓库根目录，用同一次安装的全部 APK 作为 `target`，并将 26.49 基准 APK 集放在 `baseline`。以下命令使用保存的原生对照复核同一份安装，输出写入构建目录。新的安装需要重新获取[原生对照](../../maps-discovery.md#复现实验)。

```bash
target=build/maps-validation/1068941386/apks
baseline=/path/to/26.49/apks
evidence=docs/verification/1068941386
out=build/maps-validation/1068941386/recheck
mkdir -p "$out"
python3 scripts/locator/device_scan.py scan "$out/candidates.properties" "$target"/*.apk
python3 scripts/locator/locate.py --baseline "$baseline" --target "$target" --output "$out/static.json"
python3 scripts/locator/relations.py "$target" --output "$out/relations.json"
python3 scripts/locator/standard_transport.py --profile "$out/static.json" "$target"
python3 scripts/locator/route_transport.py --place-card --drive-preview --reroute "$target/base.apk"
python3 scripts/locator/publish.py --profile "$out/static.json" --relations "$out/relations.json" \
  --observation "$evidence/observation.json" --services "$evidence/services.json" \
  --apks "$target" --output-dir "$out"
cmp "$out/1068941386.json" app/src/main/assets/locator/verified/1068941386.json
```

设备端检查只在独立进程中运行。将 `SERIAL` 换成目标设备的 ADB 序列号。

```bash
mapfile -t apks < <(adb -s SERIAL shell pm path com.google.android.apps.maps | tr -d '\r' | sed 's/^package://')
profile=app/src/main/assets/locator/verified/1068941386.json
python3 scripts/locator/art_projection.py --serial SERIAL --profile "$profile" "${apks[@]}"
python3 scripts/locator/art_projection.py --serial SERIAL --route-suggestions-only --profile "$profile" "${apks[@]}"
python3 scripts/locator/art_projection.py --serial SERIAL --services-only --profile "$profile" "${apks[@]}"
python3 scripts/trials/tiles/verify_paint.py --serial SERIAL
```
