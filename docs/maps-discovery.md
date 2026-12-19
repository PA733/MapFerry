# Maps 更新后的搜索适配

模块在 Maps 主进程启动时检查宿主。发布适配配置时，工具逐个核对经过测试的 base 和 split APK 的完整 SHA-256，并从同一文件计算长度和整个 APK 签名块的 SHA-256。启动时的快速匹配只读取 Android 包管理器已验签安装的只读 APK。签名块包含签名者及其签署的内容摘要。每个包的长度和签名块摘要都与配置一致时，模块可在地图首次显示前装入适配。签名格式不支持、缺少拆分包或快速匹配失败时，后台仍会核对完整文件摘要。[Android APK 签名方案](https://source.android.com/docs/security/features/apksigning/v2)

身份核对通过后，模块解析目标成员，用固定地标在内存中构建、解析一条结果和一条联想，核对名称、地址、经纬顺序、分页状态与地点图标。搜索结果通过检查后启用正式搜索。授权联想时再检查候选模型。26.49 基准版本也必须匹配已审查的代码 APK 身份。

遇到没有配置的版本，模块在后台扫描 base 和 split 中的 DEX，按声明形状、方法体和访问成员的指令寻找候选。结果存入 Maps 自己的 `no_backup/mapsbridge-locator.properties`。缓存按 Maps 安装和模块安装区分，记录成员名与候选数。扫描期间及候选不完整时，搜索继续由 Maps 处理。手机无需联网来完成扫描。

## Maps 26.51 五包安装

本次从 Pixel 提取 **26.51.00.1043628008**（`1068941386`）。[真机验收与复现](verification/1068941386/README.md)列出完整的 base 和 split 组合、对照及限制。只有该安装通过校验后才使用[打包映射](../app/src/main/assets/locator/verified/1068941386.json)。

- 原有 197 个基准角色，设备扫描 177 个唯一、11 个缺失、9 个有歧义。设备扫描文件与相同 Java 算法在桌面逐项一致。桌面定位器原先匹配 190 项。新版把联想消息和当前请求合成一个类，回调移除了最后一个列表参数。按新签名核对 74 个类、55 个方法和 67 个字段，共 **196 项**，没有未决项。原扫描中的 177 个唯一结果与新版共同项逐一相符。
- 最近查询增加一个可空坐标。只跟踪文字入口传入空值、任务保存同一请求构造器和坐标、执行时走无坐标分支的路径。正式请求另检查加载页面的持有者与调用 `start` 的订阅者相同，且控制器收到的是该订阅者读出的当前请求。
- 地点详情的取消登记方法改为包内可见。图层控制器按 Activity 中的目录和控制器表匹配。卫星图恢复入口、路线、附近标注等附加成员另行核验。打包时 `--services` 重新核对 APK 集、路线发送、回调、预览与重算的归属以及地图选点资源。

## 0.13.1 的传输映射

[本轮调整](hook-audit.md)将完整搜索检查缩至 75 个类、55 个方法和 67 个字段。编辑器、历史点击等对照所需的成员只用于桌面交叉验证。26.48 的运行配置包含 68 个类、49 个方法和 66 个字段。这些是读取宿主对象、解析回包及核对签名的依赖。实际注册的拦截器另行计数。

| 版本 | 桌面定位 | 手机算法唯一 / 缺失 / 歧义 | 使用范围 |
| --- | ---: | ---: | --- |
| 26.49 | 197/197 | 197 / 0 / 0 | Pixel 前台，含地点详情和路线 |
| 26.48 | 197/197 | 183 / 7 / 7 | 已验证单 APK，正式搜索、联想、普通详情及地图校正 |
| 26.47 | 184/197 | 162 / 28 / 7 | 仅静态检查，交由 Google 处理 |
| 26.46 | 183/197 | 156 / 30 / 11 | 仅静态检查，交由 Google 处理 |

手机算法的数字来自 Java 扫描器在桌面 JVM 对真实 APK 的运行。联想发送对象、请求消息、回调及响应页必须能互相核对。普通详情通过回调中解码器和接收者的实际用途区分多个 Object 字段。26.46 和 26.47 的成功回调有内联解码，缺少这条独立的解码方法。两版的纯文字判断及三参数坐标构造器也未通过。

26.48 的[本轮映射](verification/1068905304/transport-bindings.json)与[已打包配置](../app/src/main/assets/locator/verified/1068905304.json)对应同一份已验证 APK。本轮在 Pixel 的独立 ART 进程里分别加载两个版本的宿主代码，检查应用对象、联想、结果、图钉和地点详情。26.48 详情用原生 `atja.b → asqv.a` 验证基本字段。未降级安装 Maps。路线分发与缓存级别另用[路线定位工具](routes.md#升级-maps-时)检查，只有 26.49 启用路线适配。

## 早期归档版的静态结果

用 26.49.00.1032234246 作基准，检查了 96 个类、71 个方法和 75 个字段。下表手机端算法的数字来自同一份 Java 扫描器在桌面 JVM 对真实 APK 的运行。桌面工具另用资源引用、调用点、构造器赋值及消费路径做交叉检查。三个归档包均含 arm64 代码，APK 签名已与 Pixel 上的当前版本比对。

| Maps 版本 | 手机端算法唯一定位 | 桌面唯一定位 | 键盘提交 → 正式请求 → 回调 | 结果列表绑定 / 卡片主标题 |
| --- | ---: | ---: | --- | --- |
| 26.49.00（基准） | 242/242 | 242/242 | `aymz.b → awnr.e → awnr.c` | `awfr.aX / ooi.aQ` |
| [26.48.01](https://apkpure.net/google-maps-app/com.google.android.apps.maps/download/26.48.01.1027729593)（1068905304） | 227/242 | 242/242 | `aykb.b → awky.e → awky.c` | `awcy.aX / ooa.aQ` |
| [26.47.01](https://apkpure.net/google-maps-app/com.google.android.apps.maps/download/26.47.01.1022347503)（1068892692） | 218/242 | 240/242 | `ayhm.b → awhv.e → awhv.c` | `avzv.aX / onl.aQ` |
| [26.46.00](https://apkpure.net/google-maps-app/com.google.android.apps.maps/download/26.46.00.1016872485)（1068880506） | 216/242 | 240/242 | `ayds.b → awdb.e → awdb.c` | `avuv.aX / olr.aP` |

26.48 的图层对象仍有名为 `a`、`b`、`c` 的三个字段，但与基准对应的顺序已变成 `c`、`a`、`b`。保留旧字段名会读错对象。26.46 和 26.47 缺少基准中完整的“纯文字请求”判断。它们的坐标编码构造器只接受经纬度，固定生成 10 位码，地点选择入口也缺少基准中把无商户标识的坐标转换为 12 位码身份的分支。这两版继续由 Google 处理用户搜索。

在 Pixel 11 Pro XL（Android 17，API 37）的独立 ART 进程里，三个旧版都用自己的解析器读回了联想文字、标题和地点图标。26.48 还读回了正式结果的地址、坐标和分页标志，构建了实际的图钉适配器，并从宿主地点模型的主标题与工具栏 getter 分别读回带括号的完整门店名。故意将标题映射到地址字段后，检查拒绝了该映射。26.46 和 26.47 均在寻找三参数构造器时被拒绝。

## 早期 Pixel 上的操作记录

三个归档版本均在保留原 UID 和应用数据的情况下安装过。26.46 的手机端扫描得到 216 个唯一、18 个缺失、8 个有歧义的点位，26.47 分别为 218、15、9，26.48 分别为 227、8、7。三个版本的设备报告均与桌面运行相同算法的结果逐项一致。26.48 的两次冷启动使用了不同的 Maps 进程，第二次启动后缓存的内容、安装标识、修改时间和 inode 均相同。

三个版本分别用「星巴克」完成了停顿、软键盘、最近文字查询、填词箭头和具体门店五组原生对照。每版的键盘与最近查询均各执行一次，管理器持有同一请求，该请求消费同一个响应并进入原生列表。Google 响应中检查的地点行字段为 0，屏上可确认的门店标题也为 0。停顿和填词均未执行正式请求。点具体门店的联想后，卡片主标题使用英文品牌名，中文副标题与所点行相符，实际标题绑定的地点标识与所点地点两段标识均相等。报告只保存是否相等和计数。[26.46 对照](verification/1068880506/observation.json) · [26.47 对照](verification/1068892692/observation.json) · [26.48 对照](verification/1068905304/observation.json)

0.6.0 已内置本次验证的 26.48 单 APK 配置。其完整反射映射与从目标 APK 独立追出的路径均随验证记录保存。[26.48 定位报告](verification/1068905304/static.json) · [26.48 调用和字段路径](verification/1068905304/feature-relations.json)

在 26.48 上用 0.6.0 正式构建，冷启动首次用软键盘提交「星巴克」，以及从最近搜索点击同一文字查询，分别从高德附近检索收到 6 条结果，并观察到原生回调完成交付。每次列表当屏有 5 个门店标题。点门店 A 后，卡片内路线操作上方的主标题与所点门店逐字一致，搜索框仍显示「星巴克」。此前台实验使用手机现有定位和已保存的来源。[首次冷启动](verification/1068905304/provider-keyboard-cold.json) · [最近文字查询](verification/1068905304/provider-recent-release.json)

地图图层另作了对照。初版等待整个归档包哈希计算完才装载适配，首次进入时漏掉了宿主报告地图类型的时机。同一进程退到桌面再回到 Maps 后，相同查询创建了 6 个可点击图钉。加入安装包快速匹配后，正式构建首轮查询即创建 6 个可点图钉。平移地图前后的 6 个红色标记均随同一位移移动，返回首页后原图层清理完成。[平移和清理记录](verification/1068905304/pan-return.json)

手机已有的供应商联想开关处于开启状态。正式构建输入「星巴克」后返回 10 条联想；点门店 B 触发供应商联想点选，卡片主标题与所点门店逐字相同。这次搜索框显示输入提示。[供应商联想记录](verification/1068905304/provider-suggestion.json)

这轮 26.48 在线验收覆盖了高德和真实大陆定位。百度、境外或无定位时的宿主行为、供应商故障回退及停用模块后的前台操作尚待在该版本上单独复测。已有版本的记录见[项目验证范围](../README.md#验证范围)。

## 复现实验

准备已实测的 26.49.00 基准 APK 集和待测 APK 集。每个目录只放同一次安装的 base 与 splits。单 APK 版可以直接传文件路径。桌面静态工具使用 Python 3 和 Android SDK 的 `aapt2`。手机端同一匹配器也可以用 JDK 在电脑上运行，以便检查归档包。

```sh
python3 scripts/locator/device_scan.py scan device-candidates.properties target/*.apk
python3 scripts/locator/locate.py --baseline baseline/ --target target/ --output static.json
python3 scripts/locator/relations.py target/ --output relations.json
```

`static.json` 给出基准到目标的类、方法和字段映射、证据及未决项。`relations.json` 从目标包自身的资源和语义锚点重建调用与字段关系，包括最近搜索的任务构造、保存来源的字段、执行器上的任务分支、持有当前请求的管理器、回调和列表模型。地点卡从主标题绑定反向追到读名称或格式化坐标的位置，另查工具栏和模型重建时的字段复制。

还可以在 Android ART 中单独验证响应格式。把目标 APK 暂存到设备后，以下命令使用该 APK 自己的解析器读取模块生成的结果与联想，核对名称、地址和经纬度。它随后故意读错标题字段，确认检查能识别这项错误。对拆分安装需传入全部 APK 路径。

```sh
python3 scripts/locator/art_projection.py --serial SERIAL --profile static.json /data/local/tmp/target.apk
```

验证路线起终点候选时，可在上述命令中加入 `--route-suggestions-only`。这个检查在 26.49 基准和受支持的 26.48 单 APK 上分别通过了起点、终点两种模式，逐条核对 Maps 读出的候选名称、顺序和 WGS84 经纬度。路线页点选回填另在 26.49 真机核对。[路线起终点验收](roadmap.md#地点搜索)

在开着待测 Maps 的设备上运行以下首页搜索对照。设备须能提供正常的 Google 搜索结果与联想。每轮五项操作使用同一个公开词。默认使用「广州塔」；传入 `--trial coffee` 则使用「星巴克」。地标有时会写成具体地点历史，最近文字查询应选确实产生多结果列表的词。Frida 客户端与设备端服务需版本匹配，Python 环境还需安装 `frida-tools`。将 `SERIAL` 替换为目标设备的 ADB 序列号。观察工具先核对安装包集合，并按操作窗口收集汇总计数。

```sh
.venv/bin/python scripts/locator/observe.py --serial SERIAL --profile static.json --output observation.json
```

也可以直接检查 Pixel 用户 0 上本轮自动扫描的结果。以下命令只读取模块写出的符号报告；同时提供桌面报告后，同一次操作实验也可用于后续构建。应在五组实验期间保持待测版本停留在 Google 原生搜索路径。

```sh
adb -s SERIAL exec-out "su -c 'cat /data/user/0/com.google.android.apps.maps/no_backup/mapsbridge-locator.properties'" > on-device.properties
.venv/bin/python scripts/locator/observe.py --serial SERIAL --scan on-device.properties \
  --profile static.json --relations relations.json --output observation.json
```

在支持现代 API 102 的 root 测试设备上，也可以临时安装只注册观察入口的 LSPosed 诊断构建。运行前先保留正式模块安装包，保持同一份调试签名和 Maps 作用域。重新启动 Maps 后开始观测；结束后装回正式模块并重新启动 Maps。这个流程只在桌面生成诊断 APK，正常 Gradle 和离线构建均使用正式入口。

```sh
python3 scripts/locator/lsposed_trial.py --trial coffee --profile 1068905304 static.json \
  --relations 1068905304 relations.json --output build/locator-trial.apk
adb -s SERIAL install -r build/locator-trial.apk
adb -s SERIAL shell am force-stop com.google.android.apps.maps
adb -s SERIAL shell am start -n com.google.android.apps.maps/com.google.android.maps.MapsActivity
python3 scripts/locator/observe.py --lsposed --trial coffee --serial SERIAL --scan on-device.properties \
  --profile static.json --relations relations.json --output observation.json
```

| 操作 | 观察依据 |
| --- | --- |
| 输入后停顿 | 编辑器保留公开关键词，原生联想列表有匹配项，本次没有执行正式搜索 |
| 键盘提交 | 出现键盘提交事件，执行请求与成功交付结果的回调属于同一个管理器和请求，界面显示结果 |
| 最近搜索 | 点击文字历史行，点击来源沿请求对象传递，在该请求的回调和结果界面核对 |
| 填词箭头 | 编辑框变成所点补全文字并保持焦点，未执行正式搜索 |
| 首页具体地点联想 | 进入地点卡后在卡内独立核对主标题；同名门店可比较联想与卡片实际使用的地点标识。另记搜索框状态 |

三个报告对同一安装包和映射给出完整证据后，可生成该次安装的配置并构建模块。完整配置放在 `app/src/main/assets/locator/verified/` 下。随后仍须在大陆定位、配置好来源的设备上验收高德或百度结果的列表、图钉及地点卡。五组原生操作单独记录。

```sh
python3 scripts/locator/publish.py --profile static.json --relations relations.json --observation observation.json --apks target/
./gradlew :core:check :app:assembleDebug
```

更新基准时，用新基准重审反射契约后生成模块内置指纹。以下命令读取当前仓库的契约和指定 APK。

```sh
python3 scripts/locator/device_scan.py seed app/src/main/assets/locator/baseline.bin baseline/*.apk
python3 -m unittest discover -s scripts/locator
```
