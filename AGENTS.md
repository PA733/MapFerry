# Google Maps 大陆地图引擎项目

本仓库面向用户自己的 Android / LSPosed 设备。长期目标是在 Google Maps 中按大陆区域选择高德或百度的地点、路线和底图。先读 README.md 了解当前能运行的功能，再读 docs/roadmap.md 了解尚待验证的集成点。

## 代码与验证

- Xposed 实现使用 **LSPosed 现代 API 102**，以 Maven Central 的 `io.github.libxposed:api:102.0.0` 作为 `compileOnly` 依赖。模块注册在 `META-INF/xposed/`，构建后检查 APK 中的入口、作用域和 API 版本。
- `app/src/main/java/cn/mapsbridge/hook/` 适配 Maps 主进程。按已验证的宿主 versionCode 和签名识别键盘提交及表示执行文字搜索的联想动作。区分正式文字提交、填词箭头与点选具体地点。0.4.0 的可选供应商联想在原生编辑器和联想列表内工作；关闭或不满足条件时沿用 Maps 联想。未知版本或无法关联的操作交由宿主处理。
- Maps 首页「最近搜索」中的文字查询按这次点击与宿主请求上的来源对象关联。历史地点卡、删除和路线目的地沿各自的原生入口处理。地图标记只接受模块交付的坐标对象，复测时分开检查结果条数、原生图层绘制数、平移及返回后的清理。地点卡测试需从卡片内读取主标题，逐字对照所选门店，并独立核对搜索框；覆盖单结果、多结果和输入联想。
- `ipc/` 负责 Maps 与模块进程的 Messenger 通信。服务在模块进程校验 Maps 调用方 UID、读取配置并检索。按同一提交的搜索请求与回调交付类型化响应；处理取消、重复提交、过期结果和供应商失败。
- `ui/` 负责桌面配置与独立试搜。`core/` 负责服务商请求和解析、坐标、边界判断与回归。保留服务商地点 ID 和坐标系标签，数值落针和 Google 原生地点卡片应分别验收。
- 宿主搜索分流依据前台 Maps 的近期定位、上报精度和离线边界。定位尚未就绪或过期时，正式提交最多等待新定位 2.5 秒。仍未确认大陆、位于境外或边界不确定时走 Google。显式城市优先按城市检索。城市留空时默认全国搜索。开启「优先搜索附近地点」且取得有效大陆中心时，先搜 5 公里，附近为空再由同一供应商逆地理识别城市并做市内关键词检索。市内也为空或逆地理不能确定城市时才查全国。文档与测试须分别描述“手机在哪”和“要查哪里”。底图视口和跨区域路线另行定义。
- 仅当用户点击「保存到本机并设为默认来源」才保存来源配置。城市及凭据按来源用 Android Keystore 加密，存于模块私有免备份目录。只点试搜时凭据保存在内存中。测试样例、日志、IPC 与文档应排除密钥、签名和含凭据的请求 URL。区域判断在宿主本地完成。供应商联想和附近检索分开授权、默认关闭；仅开启联想后可在输入停顿时向选定来源发送关键词。开启附近检索、城市留空且确认近期大陆定位时，正式提交及已授权的联想才可请求定位。切换来源、关闭开关、清空或退出后不得继续展示旧联想。测试与日志使用固定地标或汇总结果，避免记录用户中心坐标及输入历史。发布真机记录时用 `SERIAL` 代替设备连接地址，附近搜索用匿名门店和汇总结果，避免从店名和距离推断设备位置。
- 调整搜索服务时，以固定输入验证显式城市、全国和附近检索，覆盖距离稳定排序、5 公里筛选、附近空时市内命中、市内为空与逆地理不可用时转全国，以及经纬顺序、错误和签名。调整宿主时，记录 Maps 版本，覆盖大陆/境外/无定位、进入和返回、原生联想、明确提交、原生结果列表及图钉、错误回退、未知版本和停用模块。旧版独立按钮和搜索面板的结果保留为历史记录，新入口每轮另记实际跑过的场景和环境阻塞。

# User-Facing UI Semantics

When implementing frontend features, distinguish the user's
mental model from the internal implementation model.

## Rules

1. UI text MUST describe user intentions, choices,
   states, and observable outcomes.
2. NEVER use backend operations, database mutations,
   API actions, or implementation steps as UI labels
   unless users explicitly interact with those concepts.
3. Derive UI labels from product requirements and
   user workflows, not from function or variable names.
4. A technically accurate label is NOT necessarily
   a usable label.
5. Prefer concise, domain-appropriate language.
   Do not add unnecessary explanations.
6. Preserve semantic distinctions between operations.
   Do not simplify labels in ways that change meaning.

## Examples

Bad:  "Clear existing SMTP password"
Good: "Use an empty password"

Bad:  "Delete the stored TOTP secret"
Good: "Disable two-factor authentication"
      (only if that is the actual result)

Bad:  "Persist configuration changes"
Good: "Save changes"

## Mandatory UI Copy Review

Before completing frontend changes, inspect all newly
added or modified user-visible strings.

For each control, verify:
- What does the user think this control does?
- Does the label express that intention or state?
- Is it exposing an internal implementation detail?
- Could the wording suggest a different operation?
- Is the wording consistent with the surrounding UI?

Fix problems before delivering the implementation.
