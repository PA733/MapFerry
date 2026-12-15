# 最近地点的 ID 与持久映射

在 Maps 26.49 和 26.48，具体地点历史可以引用搜索结果里的完整要素 ID。以 26.49 为例，写入器读取地点模型的 `ooi.t()`，把 ID 的两个 64 位部分编码为字符串写进 `cjza.f`，再将地点记录放入本机 `new_recent_history_cache_search` 的文件存储流程。重新点选这条历史时，Maps 从同一字段取回 ID 并重建传给地点卡的模型。纯文字历史有独立的记录类型，点选时重新提交关键词。记录是否写入受宿主设置和流程影响。这里验证的是本地历史。[26.49 DEX 证据](dex-26.49.json) · [26.48 DEX 证据](dex-26.48.json)

## 模块侧映射

Maps 按低 64 位为带有效 ID 的地点历史生成去重键。模块在自己的免备份目录使用 `place-aliases.db` 保存安装级高位、唯一低位、供应商及完整 POI ID。自 v2 起，高位以三个十六进制 `F` 开头，余下 52 位在首次建库时随机生成。低位从 `0xffffffffffffffff` 开始递减。第一次分配和更新下一个编号在同一个事务中提交，重复申请同一来源和 POI 返回原值。数据库和 IPC 都保留全部位模式，零低位表示可用编号已经耗尽。首次打开 v1 测试库会在一个事务中重建两张别名表，旧测试映射作废。[存储实现](../../../app/src/main/java/com/ypemc/mapferry/ipc/PlaceAliasStore.java)

`SearchClient.searchWithAliases` 让有完整供应商 ID 的搜索结果使用本机地点标识。v3 保存经验证的地点名称，长度上限与结果相同。从 v2 升级保留已有绑定和下次分配编号。缺少名称的旧记录在再次检索或取得匹配的详情后补齐。`SearchClient.resolveAlias` 在本机按两段完整标识查询归属，`fetchAliasDetails` 按原来源请求并核对 POI ID。26.49 与已验证的 26.48 单 APK 分别在 `atlo.c` 和 `atiz.c` 处理普通详情。清除模块数据或换设备会失去本机映射。

0.13.1 的首页候选带有完整详情模板。模块优先复用同一 POI 的标识，按 256 个一批预留新编号，只写下一个可用编号。新候选和标识的绑定保留在服务内存中，最多 100 项、有效期两分钟。点选时按详情请求的来源、动作、两段标识以及当前授权和来源复核。只有实际点选和正式检索才能新增持久绑定。预留后过期、取消或尚未登记的编号不能落到 Google 详情。正式搜索的纯坐标行也会取得独立的本地图钉键，这些键不绑定供应商地点。路线联想直接带上所选名称及坐标。

在独立 ART 进程中可用 `run_detail_response_art.py --serial SERIAL --module-apk APK` 对照当前 Maps。加 `--archive-26-48 DEVICE_APK` 可验证该归档的解码链路。两版均执行原生地点构造、成功回调和身份检查。

## 26.49 普通地点详情试验包

以下为正式接入前的隔离验证，与当前正式构建的验收范围分别记录。[当前地点卡适配](../../../docs/roadmap.md#普通地点卡)

普通地点详情在启动本地和在线处理之前经过 `atlo.c()`。试验包在这里增加一个 hook，直接读取当前句柄持有的 `cfts` 请求，历史写入和历史点击继续由 Maps 完成。没有候选别名的请求立即进入原流程。一致的候选 ID 交给模块服务做完整查表。未登记则恢复该句柄的原生请求，已登记则按原供应商的 POI ID 取详情，构造含名称、地址、坐标及同一别名的 `cftt`，再交给该句柄的原回调。离线或前台大陆定位条件不满足时只核对归属。请求的两份 ID 相互矛盾时先查本机归属，避免将已登记地点错误地交给另一来源。[请求分流](../../../app/src/main/java/com/ypemc/mapferry/hook/NativeDetailIdentity.java) · [传输入口](../../../app/src/main/java/com/ypemc/mapferry/hook/NativeDetailTransport.java)

```sh
python3 scripts/trials/transport/build.py --detail-transport receive-only --output build/history-validation/detail-receiver-26.49.apk
python3 scripts/trials/transport/build.py --detail-transport issue-aliases --output build/history-validation/detail-ids-26.49.apk
python3 scripts/trials/transport/build.py --native-renderer --detail-transport issue-aliases --output build/history-validation/native-renderer-detail-ids-26.49.apk
```

`receive-only` 接收已有别名，普通搜索结果仍使用坐标引用。`issue-aliases` 在核对过的 26.49 构建成功安装详情 hook 后，还会为有供应商 POI ID 的搜索结果发号。此变体供隔离设备做端到端验证。Maps 另有绕过该句柄的详情请求，账号同步也有独立路径。这些路径需要另行验证。[两条详情调用路径](card-dispatch-26.49.json)

可在单独的无账号 Android 测试用户中给上述构建增加 `--fixture-pois ANDROID_USER_SERIAL`。该 APK 只在编入的非主用户中安装宿主适配，使用固定的广州地标中心。可以先用普通 Maps 加载公开底图。关闭并核验测试用户的外网访问后，在该用户的 Maps 私有 `no_backup` 目录创建空文件 `mapsbridge-fixture-armed`，即可在同一 Maps 进程启用固定查询。输入“广州塔”得到一条，输入“星巴克”得到两家不同的门店。查询与详情使用本地固定响应，继续经过真实的供应商解析器、调用方 UID 检查、Messenger 和别名数据库。地址与坐标为试验值。[固定地点及响应](live/FixturePois.java)

加入 `--native-renderer` 后，试验包只注册两个 Maps 内部方法，分别是普通搜索启动 `awnt.c()` 和普通地点详情启动 `atlo.c()`。Android 生命周期回调仍用于跟踪前台与定位。图钉与卡片呈现由 Maps 处理。`--frame-results` 可在同一构建上把结果坐标及屏幕大小换算成原生相机视口，用于核对初始显示范围。

v2 在 Pixel 的独立 ART 进程中验证了并发发号、重启、v1 测试库重建、事务回滚和耗尽。写入与读回使用独立进程。新分配的两条同坐标地点在重开历史后各自命中原供应商。完整 ID 与 Messenger 传输的错误、取消、超时对照均通过。[v2 映射与 Messenger](restart-v2-26.49.json) · [v2 原生历史读回](dispatch-v2-26.49.json)

该设备上运行的 20 个请求分流场景覆盖普通结果和具体地点历史、错半段、冲突、取消和服务不可用。另以两个固定供应商样例构造详情响应，交给 Maps 26.49 的原生详情解码器和成功回调。两个地点分别交付一次，卡片及工具栏标题、地址、坐标、完整 ID 和加载状态都匹配。这个实验在隔离进程中截取最终模型，并以测试监听器接收回调。[原生请求和路由](router-art-26.49.json) · [原生详情回调](transport/callback-art-26.49.json)

结果列表与地点卡使用不同的地址字段。原有行地址 `cqyu.s`（字段 4）进入 `ooi.bF()`。手机地点卡的地址组件从 `ooi.bx()` 读取格式化地址 `cqyu.t`（字段 24）。供应商返回非空地址时，详情试验包现在同时填写这两个字段。Pixel 上用同一个地址对照，补写字段 24 后，原生地址组件才返回该文本并允许显示。空地址在两种构建里均保持隐藏。[补写前](transport/address-section-control-26.49.json) · [补写后](transport/address-section-26.49.json)

### Pixel 上的真实界面

Pixel 11 Pro XL、Android 17、Maps 26.49。在无账号用户中使用固定的供应商响应，查询、数据库发号、进程间通信和原生界面均实际运行。首次开卡、从地图点选、从冷启动历史重开分别核对。两条不同门店的具体地点历史可以同时保留。[界面实测记录](pixel-detail-transport-26.49.json)

| 操作 | 屏幕和请求观察 |
|---|---|
| 提交“广州塔” | 原生卡主标题与搜索框均为“广州塔”。补写字段 24 后，地点页正文出现了夹具地址。 |
| 提交“星巴克”，分别点两个列表行 | 两次点选均在卡片中显示所选门店的完整名称。修正后的包在新的测试用户中冷启动后，两张地点卡正文都显示了对应地址。保留上一试验包数据的测试用户曾有一次从列表打开时未见地址，从历史重开后可见。 |
| 结束 Maps 进程后点具体地点历史 | 广州塔及两家门店均能从历史打开对应卡片。重开时命中详情适配，未再提交文字查询。 |
| 平移后点地图上的两个店名 | 先用普通 Maps 加载公开道路底图，再在同一进程中阻断外网并启用固定查询。两条地图文字随平移移动，点选后均打开对应门店的卡片。一条复用了已有详情，另一条交付了新详情。画面中没有识别到传统红色大头针。 |

另用配置好的在线来源，以公开地标“广州塔”和显式查询城市广州做了实测。该请求没有提交设备位置。在线检索返回 10 条。选出名称完全相同的结果后，按供应商 ID 请求详情，地点 ID、名称、非空地址和 GCJ-02 坐标均与搜索结果一致。

桌面 JVM 的 16 个传输场景还覆盖超时、请求替换和并发交付，可与真机证据分别复测。[请求分流结果](router-jvm.json) · [传输验证结果](transport/jvm.json)

```sh
python3 scripts/trials/history/run_request_router.py --jvm
python3 scripts/trials/history/transport/run.py
```

## v1 的跨进程真机验证

在 Pixel 的独立 ART 进程中，两条合成地点记录使用相同名称、坐标和原始 POI ID，来源分别为高德和百度。夹具用 Maps 26.49 的历史编解码器写出两条地点和一条纯文字记录。新进程读回文件、用地点模型还原两段 ID，再反查数据库。两条地点均返回了正确的供应商和 POI，宿主读到两个不同的历史去重键。夹具还覆盖了并发首次分配、完整 ID 对校验和 IPC 数据编解码。实验使用临时目录，没有读取或修改账号的真实历史。[实测记录](restart-26.49.json)

```sh
python3 scripts/locator/history_identity.py /path/to/base.apk
python3 scripts/trials/history/test_history_aliases.py --serial SERIAL --output build/history-alias-validation/restart.json
```

## 真机上的地点 ID 对照

`--history-probe` 构建只在已核对的 26.49 base APK 上启用观察。使用固定公开地标“广州塔景区”作正对照。Google 的地点页和高德结果可以有不同的标题。试验只在指定检索轮次中，给名称精确匹配、WGS84 点距塔楼 200 米以内的唯一供应商结果附上该地标自己的 Google 要素 ID，并将这条结果单独交付，以触发 Maps 的单结果历史写入流程。这个 Google ID 只用于对照。模块私有别名在独立 ART 夹具中验证。[Google 地点页](https://maps.google.com/?cid=9808631856133585935&hl=zh-CN) · [塔楼的地理位置](https://www.geonames.org/8030259/canton-tower.html)

观察点分别核对原生地点历史写入、重启后的历史点击、传入卡片的地点模型和随后可能产生的详情请求。各阶段比较完整的高、低两部分。已有卡片和本地缓存可能满足一次打开操作，所以判断 ID 是否交到卡片与是否启动联网详情要分别记录。

用模块实际分配的别名做了独立对照。一个 ART 进程让 Maps 原生写入器根据模块的搜索结果创建地点记录。另一个进程从文件读回，经原生历史点击方法构造开卡模型，再由 Maps 的详情请求构造器生成并序列化请求。历史记录、开卡模型、请求的外层 `cfts.d` 和内层 `cfts.f.c.c` 都含有最初的完整别名，模块据此查回原高德 POI。坐标型结果的外层值为 `0x0:0x0`，内层没有有效要素 ID。夹具用接收器代替实际历史缓存提交和屏幕启动，用空的通用设备头构造详情请求。它没有连接网络。[两次进程的实测记录](dispatch-26.49.json)

26.49 的普通搜索结果和具体地点历史都经过 `asmz.q`，26.48 对应 `askl.q`。这两个版本都在比较当前卡片之前取得所选地点。宿主比较当前卡片时只看要素 ID 的低 64 位，模块可以从同一模型读取完整 ID 来查自己的持久映射。[26.49 调用关系](card-dispatch-26.49.json) · [26.48 调用关系](card-dispatch-26.48.json)

在真实 Maps 界面，模块交付单条“广州塔”后，地点历史写入器和详情请求都读到了对照 ID。结束 Maps 进程并重新启动，点选本次搜索才出现的 **Guangzhou New Television Tower**，从历史点击、开卡模型到详情请求的两个字段仍是相同的完整 ID。重开时还带有坐标引用。结束进程前后的主标题分别为“广州塔”和“Guangzhou New Television Tower”。本轮在实体机上让 Google 正常交付这个公开地点的详情，没有在正式版启用供应商详情替换。[真实界面实测](pixel-history-26.49.json)

```sh
python3 scripts/trials/transport/build.py --history-probe --output build/history-validation/history-probe-26.49.apk
python3 scripts/trials/history/run_history_dispatch.py --serial SERIAL --output build/history-validation/dispatch.json
```

在试验包已安装的设备上，执行 `python3 scripts/trials/history/probe/arm.py --serial SERIAL select tower`，在两分钟内提交“广州塔”。等地点历史写入后结束 Maps 进程，通过同一命令将阶段设为 `reopen tower`，重新打开 Maps 并点这次新增的具体地点历史。在 `MapsHistoryProbe` 日志中核对 `placeHistoryClick`、`cardDisplay`、`builtDetailRequest` 和 `detailStart` 的 `same`，以及请求内层的 `nestedSame`。阶段 `stop` 会移除诊断开关。

另测公开地点时，可在构建命令中同时传入 `--history-probe --public-titles-file PATH`。UTF-8 文件每行填写一个地点的完整标题，最多两行。设置诊断开关时，第一行使用 `place-a`，第二行使用 `place-b`。

## 从大数倒序分配 ID

在 Pixel 的隔离进程内，使用 26.49 的原生历史缓存依次插入三个记录。第一条是广州塔的公开要素 ID。第二条把高位换为 `0x7fffffffffffffff`，沿用广州塔低位。缓存仍只有一条，保留的是第二条。第三条再把低位减一，缓存才增加到两条。因此即使模块查表时比较完整 ID，Maps 仍会合并低位相同的具体地点历史。原生编解码器支持无符号的两段 64 位数，单段最多 16 个十六进制数字。直接给它 64 个十进制或十六进制的 9 都超出范围。模块持久映射的第一版数据库和 IPC 使用正的有符号 long。[边界和原生去重实测](id-boundaries-26.49.json)

固定高位，分别从 `0x7fffffffffffffff` 和 `0xffffffffffffffff` 开始递减低位，前四个编号在原生历史中分别留下四条记录。可通过 `python3 scripts/trials/history/run_history_dispatch.py --serial SERIAL --boundaries` 重跑。v2 在不同安装上从同一个低位起步。本机完整查表能区分安装；如果两次安装的记录出现在同一个 Maps 历史缓存，Maps 的低位去重仍可能把它们合并。以上 Pixel 记录生成于 v1 阶段。

另外对 UCSD Google Local Data 2021 的阿拉斯加、夏威夷和怀俄明三州商家元数据做了离线比对。46,369 行里有 46,126 个不同的两段 ID。样本里没有高段等于 `0x9999999999999999` 或 `0xffffffffffffffff` 的记录，低段落在无符号上限向下前一百万个数里的记录也为零。仍有 443 个地点的低段位于无符号空间的最高 1%。这些数字描述该历史样本；Google 对外提供按完整 Place ID 查询的接口，所查文档没有约定第三方可保留的高段。[样本统计](id-corpus-2021.json) · [UCSD 数据集](https://mcauleylab.ucsd.edu/public_datasets/gdrive/googlelocal/) · [Google Place IDs](https://developers.google.com/maps/documentation/places/web-service/place-id)

数据集关联研究为 Li、Shang 与 McAuley 的 UCTopic（ACL 2022），以及 Yan 等人的 Personalized Showcases（SIGIR 2023）。[UCTopic](https://aclanthology.org/2022.acl-long.426/) · [Personalized Showcases](https://arxiv.org/abs/2207.00422)
