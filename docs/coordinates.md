# 大陆地点在 Google Maps 的落针校验

正式提交后，模块将供应商 GCJ-02 坐标换算成近似 WGS84，写入 Maps 原生搜索响应。原生结果行使用设备的地理定位自行计算并显示距离。在旧版按距离排序的周边检索实测中，直接写入 GCJ-02 时出现较远地点排在较近地点之前；换算后同一批六个结果的显示距离逐条递增。0.11.3 的普通关键词搜索沿用供应商的相关性顺序，核对距离时应逐项对照同一地点。需独立核对列表点选、地图标记以及打开的地点详情。下述北京、上海实测来自旧版坐标查询路径，桌面试搜仍支持两种坐标：默认对齐道路标注，需要对齐卫星影像时使用近似 WGS84。

从 0.5.0 起，宿主的搜索图层按服务商地点绘制图钉。结果行保留地理坐标，用于距离计算和地点关联。模块从 Maps 的当前图层读取显示模式，标准地图的图钉和本次搜索的初始视口采用 GCJ-02，卫星图、地形图或模式未知时采用 WGS84。已在同一批门店上验证标准图切换至卫星图再切回，三个阶段各创建 7 个图钉。地形图尚待真机对照。

0.13.1 在 Pixel 上用「广州塔」检查原生图层。10 条结果对应 10 个图钉句柄。两次平移都有 7 组可区分的红色区域跟随地图移动，另 1 处红色区域固定在屏幕上。返回后两次检查，随地图移动的标记均已消失。[原生图层与选中针实测](hook-audit.md#其余保留点的移除实验)

## 从列表点开地点后出现的第二枚图钉

Maps 26.49 分别绘制搜索结果红钉和地点卡的选中针。0.6.0 在道路底图上对结果红钉应用了 WGS84 到 GCJ-02 的显示转换。点选列表行时，地点卡又从同一地点的地理坐标初始化自己的显示锚点。在 Pixel 上点选门店 A，同一张道路图里的选中针与该店的原红钉相距数百米。切到卫星图后，两枚图钉重合。

修复在地点卡激活时，用与该地图上结果红钉一致的规则计算选中锚点。只有模块交付的结果行能按不可变坐标对象确认归属时才处理。图层切换从原始 WGS84 重新计算，宿主另行指定的落点继续保留。地点模型仍保存地理坐标，供原生距离、历史、分享及路线读取。0.13.1 由 Maps 原生图层创建、选中和清理图钉。模块仅在交付结果或地点时启用显示校正，标准图与卫星图共用原始地点。[选中针实现](../app/src/main/java/com/ypemc/mapferry/hook/NativeSelectedPin.java) · [26.49 宿主激活与显示路径](verification/1068916962/selected-pin.json) · [隔离 ART 渲染锚点对照](../scripts/trials/coordinates/selected-pin-art-26.49.json)

真机 A/B 直接比较原结果标记已编码的 E7 几何位置和 Maps 构建选中标记时的实际位置参数。在门店 A 的同一道路图层上，两个绘制锚点的相对差值从数百米降至厘米级。视觉复测中两枚图标重合，同一张地点卡从道路切到卫星再切回后仍对齐。26.48 的相应方法和字段也已在该版原 APK 中通过 ART 反射检查，此轮屏幕对照使用 26.49。[Pixel 实测记录](../scripts/trials/selected_pin/pixel-26.49.json) · [两版反射验证](verification/selected-pin-art.json)

## Timeline Unlocker 与请求层的影响

已核对 `io.github.timeline_unlocker.xposed` 的安装包（versionCode 36，SHA-256 `e27554ee320992d63517aae3c6a2305b1b6db2c9496c0e365abf51f290970c61`）。它在 Maps 进程中处理 Android `Location` 返回的经纬度、时间轴访问记录的 `PlaceCandidate$Point` 和地区信息。供应商门店从搜索或详情响应的 `cqyu.g` 建模。作者说明地区信息也可能改变 Maps 自己的纠偏行为。此前的整机 A/B 只切换了 MapsBridge 的选中针修复，没有测量 Timeline 的间接影响。在未加载 Timeline 的独立 ART 实验中，同一组绘制路径也能重现偏差。[作者的坐标说明](https://github.com/SherlockChiang/ReLocationReportEnabler#gcj-02-offset-compensation) · [独立锚点实验](../scripts/trials/coordinates/selected-pin-art-26.49.json)

Maps 26.49 普通地点的搜索与详情响应最终都将主点送入 `ooi.u()`，距离和地点历史也读取它。直接改写回包的主点，会连带改变这些值。同一张地点卡可以复用已有模型在道路图和卫星图之间切换，两个图层需要的显示位置不同。若要只通过网络解决显示偏移，可另行验证道路底图服务能否提供与 WGS84 地点匹配的图面和标注。[请求字段及消费者](../scripts/trials/history/transport/coordinate-model-26.49.json)

## 北京天安门城楼对照

设备为 Pixel 11 Pro XL，Android 17（API 37），LSPosed 2.2.2（7954）。Google Maps 版本为 `26.49.00.1032234246`，versionCode 为 `1068916962`。两次坐标查询均以度为单位，以下按纬度、经度排列。

| 查询 | 参考坐标 | 标准图上的图钉 | 卫星图上的图钉 |
| --- | --- | --- | --- |
| A，地理坐标 | WGS84；标准图使用旧样例 `39.907300,116.391300`，卫星图使用城楼换算值 `39.90731576,116.39124687` | 位于城楼西侧的西长安街、南长街一带。 | 落在金水桥正北的城楼屋顶。这里叠加的道路标注为西长安街、南长街。 |
| B，高德“天安门-城楼” | GCJ-02，`39.908717,116.397488` | 与天安门城楼图标重合。 | 与“天安门”标注重合，背景影像是一片密集的小建筑。 |

高德为城楼单独分配了 POI ID `B0FFG8YDKK`。用项目的近似换算，该 POI 的 WGS84 为 `39.90731576,116.39124687`，与 A 相距约 5 米。另一个公开的城楼参考点距 A 约 19 米。以公里级地图范围区分城楼和广场时，可认准长安街北侧、金水桥以北的城楼建筑。两次观察仅检验图层与查询值是否对齐。[高德天安门城楼 POI](https://ditu.amap.com/place/B0FFG8YDKK) · [城楼地理位置](https://commons.wikimedia.org/wiki/Tiananmen)

离线“北京站”采用高德火车站 POI `B000A83C36` 的 GCJ-02 数值 `39.902830,116.427354`。站内地铁站和北广场另有各自的地点。[高德北京站 POI](https://ditu.amap.com/place/B000A83C36)

## 上海东方明珠电视塔复核

同一台 Pixel、同一 Maps 版本，在默认标准图层查询高德的 GCJ-02 坐标 `31.239703,121.499718`，红色图钉与 Oriental Pearl TV Tower 图标重合。该点对应东方明珠广播电视塔 POI `B00150F6D6`。上海的卫星影像尚待对照。项目换算的对应 WGS84 为 `31.24170248,121.49526872`，可用于复现。[高德东方明珠广播电视塔 POI](https://ditu.amap.com/place/B00150F6D6)

## 每一步传什么

| 环节 | 坐标约定 |
| --- | --- |
| 高德地点搜索 | `location` 按“经度,纬度”拆分，以 GCJ-02 存入地点对象。高德的 `region` 还需搭配 `city_limit=true` 才限制召回区域。[地点搜索](https://lbs.amap.com/api/webservice/guide/api-advanced/newpoisearch) · [高德坐标系](https://lbs.amap.com/api/javascript-api-v2/guide/abc/basetype) |
| 百度地点检索 | 请求中显式指定 `ret_coordtype=gcj02ll`，读取返回的 `location.lat` 和 `location.lng`。它们已经是 GCJ-02。限制城市使用 `region_limit=true`。`coord_type` 仅描述输入坐标。[行政区划地点检索](https://lbsyun.baidu.com/docs/webapi?title=placev3%2Fguide%2Fwebservice-placeapiV3%2FinterfaceDocumentV3) |
| 桌面试搜 | [Coordinates](../core/src/main/java/com/ypemc/mapferry/core/Coordinates.java) 保留来源坐标和坐标系。勾选对齐卫星影像时，使用 `toWgs84()` 计算近似 WGS84。用户选择搜索城市，解析器还会核对结果的六位行政区划代码是否以大陆省级代码开头。经纬度的数值范围只用于校验。 |
| 桌面试搜的 Maps 跳转 | [坐标查询入口](../core/src/main/java/com/ypemc/mapferry/core/Place.java)按所选对齐目标，以“纬度,经度”格式构造坐标查询。该选项只决定传入的坐标，实际显示的图层由用户在 Maps 中选择。Android 文档给出了在指定位置落针的 `geo:0,0?q=纬度,经度(标签)` 用法。其中坐标查询是 Google Maps 支持的扩展。Google Maps SDK 的经纬度坐标系为 WGS84。消费版 App 的 Intent 文档未列出大陆图层的对齐约定。[Android 落针 Intent](https://developer.android.com/guide/components/google-maps-intents#search-for-a-location) · [Google Maps SDK 坐标系](https://developers.google.com/maps/documentation/android-sdk/coordinates) |

逆换算通过迭代估算地理偏移。北京、上海、深圳的[回归用例](../core/src/test/java/com/ypemc/mapferry/core/CoordinatesTest.java)对照公开算例验证实现。测试容差只衡量与这些算例的差值，实际落针误差还包括 POI 取点与底图配准误差。[换算模型和测试向量](https://go-tools.org/tools/coordinate-converter)

## 无 Key 检查 Google Maps 的坐标查询

在仅连接一台测试设备时，依次执行以下命令，每次观察图钉后再执行下一条。两行分别复现上表的 A、B 查询。保持同一图层并对照城楼建筑或图标，记录每个图钉与城楼的相对位置。

```sh
adb shell am start -a android.intent.action.VIEW -d 'geo:0,0?q=39.907300,116.391300' -p com.google.android.apps.maps
adb shell am start -a android.intent.action.VIEW -d 'geo:0,0?q=39.908717,116.397488' -p com.google.android.apps.maps
```

## 核验原生结果页

1. 在支持的城市选地铁站的指定出口或带名称的公园小门，并确认两家服务描述的是同一入口。整个车站、园区的中心点可能相距数百米，无法用于判断坐标偏移。
2. 分别用高德、百度搜索该入口，记下来源、POI ID、原始坐标和 CRS。选其中一个结果落针，确认 Google Maps 显示图钉。先在标准地图上读出图钉至入口的方向和距离，再切换卫星图重复观察。无法辨认的入口记为“无法判读”。按相同步骤检查另一家服务。
3. 如发现偏移，在同一台设备用数值坐标查询分别打开原始 GCJ-02 数值和项目估算的 WGS84 数值，保持图层和缩放一致。另找有独立 WGS84 参考的公开地标复核，记录参考来源及其精度。两家 POI 同时偏向一侧、仅一个 POI 偏离、仅一个图层偏离，应作为不同观察结果记录。
4. 在另一座支持的城市重复测试。保留 Google Maps 版本号、Android 版本、模块版本、测试时间、地标名称、图层以及两组距离。更换 Maps 版本或更改转换规则后，用相同地标复测。截图只截公共地标周边。

坐标落针通过的可观察条件是图钉出现在所选入口附近，手工记录能说明“附近”的实际距离及读图误差。路线预览的端点、折线及定位读数对照见[路线终点与地点图钉](routes.md#路线终点与地点图钉)。
