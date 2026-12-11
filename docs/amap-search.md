# 高德客户端与开放平台地点搜索

## Android 客户端的静态证据

检查对象为真机安装的高德地图 `com.autonavi.minimap`，版本 `17.06.0.1332`（versionCode `170300`）。其 `base.apk` 的 SHA-256 为 `c55bbbc9f1676ad72091113821f54427858dc22b2534f9f541a59c5476a9a21c`。

| 操作 | APK 中的调用关系 | 请求构造代码选择的路径 |
| --- | --- | --- |
| 正式提交关键词 | 容器模块表声明 `natives.keywordSearch.search`。`classes4.dex` 中的 `NativesModuleKeywordSearch.search` 调度内部任务 `b.run`，该任务创建 `AosRequest` 并设置 URL。 | `isNewPath` 的值为字符串 `1` 时使用 `/ws/shield/search_poi/search/sp`，否则使用 `/ws/mapapi/poi/infolite`。 |
| 输入后的地点提示 | `AjxModuleSearch.searchPoiByKeyword` 调用 `ISearchService.sugg`。`SearchService.sugg` 使用 `AosInputSuggestionParam.buildRequest` 构造请求并交给 HTTP 服务。 | 此分支通过 POST 请求 `/ws/mapapi/poi/tipslite`。另在网络配置集合 `CoreInterface$1` 中看到 `/ws/shield/search/sug`；该集合只证明路径被登记。 |

关键词请求可使用 `search_aos_url` 配置，默认值和上述提示请求都指向主机别名 `aos.m5`。`DomainStorage.c` 将该别名的生产地址配置为 `https://m5.amap.com/`。首页打开的是 AJX 页面 `amap_bundle_search_home/src/home/pages/HomePage.page.js`。仅凭安装包能确定上述请求分支的用途，首页在某次操作中选择的分支仍需按实际请求核对。

同机在高德搜索框分段输入「广州 白云火车站」，联想出现广州白云站及进站口，点击「搜索」后首张结果卡为广州白云站。系统日志记录了搜索模块和结果页，系统日志和应用诊断均未给出可归属到这次操作的主机和路径。额外的只读运行时观测在正式提交前遇到客户端无响应，结束了该次观测。因此这里能核实代码如何构造请求，以及用户实际看到的结果，无法从这次记录确定正式提交命中了表中哪条分支。

## 第三方应用可用的接口

高德车载 AutoSDK 的 `SearchService` 参考手册记录了在线调用关系。`keyWordSearch` 在线调用 AOS 的 `poi/infolite`，`suggestionSearch` 在线调用 `poi/tipslite`。这份车载 SDK 文档记录的是 SDK 内部调用，未提供通过普通 Web 服务 Key 调用这些 AOS 路径的接入方式。[AutoSDK SearchService 参考手册](https://a.amap.com/amapauto/static/bl/500/android/api/classcom_1_1autonavi_1_1gbl_1_1search_1_1_search_service.html)

| 搜索方式 | 高德开放平台文档中的 Web 服务 |
| --- | --- |
| 提交地点关键词，取得 POI 列表 | `GET restapi.amap.com/v5/place/text`。用 `keywords` 传入文本，可用 `region` 指定城市，用 `city_limit` 决定是否严格限市。[搜索 POI 2.0](https://lbs.amap.com/api/webservice/guide/api-advanced/newpoisearch) |
| 输入期间取得候选 | `GET restapi.amap.com/v3/assistant/inputtips`。可用 `city` 指定城市，`citylimit` 控制是否严格限市；指定城市时可以用 `location` 优先返回附近候选。[输入提示](https://lbs.amap.com/api/webservice/guide/api-advanced/inputtips) |
| 在给定半径内找附近地点 | `GET restapi.amap.com/v5/place/around`。该接口以圆心和半径选取候选。[周边搜索](https://lbs.amap.com/api/webservice/guide/api-advanced/newpoisearch) |

所查开放平台文档没有列出手机版 AOS 的上述路径，也没有承诺 Web 服务与手机版共享相同的召回和排序。若要在高德客户端内完成搜索，开放平台另有调起客户端的 URI；该接口将用户带到高德页面。[Android 调起高德地图搜索地点](https://lbs.amap.com/api/amap-mobile/guide/android/search)

## 城市范围对照（0.11.2 至 0.11.3）

使用模块的 Web 服务 Key 从模块进程直接调用文本搜索和输入提示接口。参考城市固定为北京，联想的位置固定为北京公开地标。这组对照与手机实际在哪无关，也没有从关键词推断目标城市。

| 完整输入 | 接口和范围 | 本次返回 |
| --- | --- | --- |
| 广州 白云火车站 | 文本，严格限北京 | 10 条，前三项为大红门火车站货运中心、北京南站、北京站 |
| 广州 白云火车站 | 文本，北京仅作排序参考 | 10 条，前三项为广州白云站、广州白云站(进站口1)、广州白云站(进站口3)。全国文本检索的前三项相同 |
| 广州 白云火车站 | 联想，同一北京中心 | 严格限北京返回 0 条。仅参考北京返回 10 条，前三项为广州白云站及上述两个进站口。不传城市和中心时首项为酒店 |
| 广州白云火车站 | 文本，北京仅作排序参考 | 首项为广州白云站 |
| 火车站 | 文本，北京仅作排序参考 | 前三项为北京西站、北京站、北京南站 |
| 上海迪士尼乐园 | 文本，北京仅作排序参考 | 前两项为上海迪士尼度假区、上海迪士尼乐园 |

0.11.2 在 Maps 的高德普通文字搜索中采用文本接口。填写的搜索城市是硬限制；留空并授权参考当前位置时，先取得高德识别的手机所在城市，再将该城市作为排序参考。无法识别手机城市时使用全国文本检索。联想遵循同样的限市与偏好区别，并在有位置授权和参考城市时给高德提供中心点。跨城地名、连写的地点名和品类词都由高德处理。

在 Pixel 的 Google Maps 26.49 复测 0.11.3，高德来源对「广州 白云火车站」和「广州白云火车站」均以所在城市为排序参考，各返回 10 条。两种写法的联想均有广州白云站，正式首项以及点开后的地点卡主标题也都是广州白云站。带空格原词的第二、三项分别是该站进站口 1 和进站口 3。

## 正式关键词搜索的位置参考

0.11.4 在开启「搜索时参考当前位置」、搜索城市留空且高德已识别近期大陆定位所在城市时，向 `/v5/place/text` 发送完整原词、`region`、`city_limit=false` 和 `location`。位置从 Android 的 WGS84 转为 GCJ-02，按“经度,纬度”各保留六位小数。手动填写城市的限市检索省去坐标。搜索城市留空时，关闭位置参考或未能识别所在城市，正式请求使用全国范围并省去坐标。高德公布的关键词搜索参数表未列出 `location`，实际排序效果须随服务变化复测。[高德搜索 POI 2.0](https://lbs.amap.com/api/webservice/guide/api-advanced/newpoisearch)

接口实验固定搜索「肯德基」，参考城市为北京。两个公开测试中心相距约 26 公里。对同一关键词和城市逐项核对请求，仅改变是否携带定位及定位值。下表按高德原顺序取前 10 个 POI，以距测试中心的直线距离统计附近门店数。

| 正式请求 | 天安门 5 公里内 | 北京首都机场 5 公里内 | 两处的前 10 条 |
| --- | ---: | ---: | --- |
| 仅参考城市 | 6 | 0 | 地点和顺序完全相同 |
| 同时传入各自中心 | 10 | 10 | 两组地点没有重合 |

以天安门为参考位置，分别搜索「广州 白云火车站」和「上海迪士尼乐园」。每个词带坐标和省去坐标时，前 10 个地点及其顺序均相同，首项分别为广州白云站、上海迪士尼度假区。两个测试中心的坐标与高德官方 GPS 转换结果分别相差约 0.14 米和 0.05 米。[高德坐标转换](https://lbs.amap.com/api/webservice/guide/api/convert)

在 Pixel 的 Maps 26.49 键盘提交「肯德基」后，高德来源交付 10 条，首屏可见 8 家。旧版首项显示超过 5 公里，8 家中有 1 家在 5 公里内；0.11.4 的首项显示不足 1 公里，8 家都在 5 公里内。用同机高德客户端已有的 4 张门店卡对照 Maps 前 4 项，统一标题的半全角、大小写及空格后，首项相同，4 家均匹配；旧版同一对照中没有匹配。距离取自 Maps 界面，门店对照只记录汇总。随后提交「广州 白云火车站」，列表首项和点开后的卡片主标题均为广州白云站，搜索框保留了完整原词。
