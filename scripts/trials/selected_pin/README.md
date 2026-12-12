# 选中地点与列表图钉的位置对照

从含选中图钉修复的源码树构建一次。脚本在临时目录添加探针，使用该源码树的 Android SDK 构建脚本及原签名。

```sh
python3 scripts/trials/selected_pin/build.py \
    --source-root . \
    --output build/pin-alignment/selected-pin-ab.apk
```

在已装探针的测试环境，先保存 `adb shell getprop log.tag.MBPinABFix` 的原值。设置为 `INFO` 选 A，设置为 `VERBOSE` 选 B。每次切换均应彻底结束并重新打开 Maps，再提交同一个查询。A 跳过选中图钉修复，B 运行候选实现。属性为空时使用 A。试验结束后还原原值。

探针只登记模块实际画出的预设地点。默认样例是广州塔和两条虚构门店记录。在线复测可以在构建时传入 `--public-titles-file PATH`，UTF-8 文件每行填写一个待测公开地点的完整标题，最多两行。日志用 `tower`、`place-a`、`place-b` 标记三个目标。

直接打开单结果卡片时，可能没有可对照的列表图钉。每种模式都应从同一份结果列表依次选择两条不同结果，分别核对各自的标记和卡片。

```sh
adb logcat -v time -s MapsBridgePinAB:I '*:S'
```

- `list` 只观察生产代码已核对的结果批次。试验包从 `blrh.e` 返回的句柄和对应的标记构建器取得 `cikj.h.c` 的 E7 几何。原生图层返回后按对象身份核对句柄集合，只登记仍在其中且与公开地标匹配的标记。`listFromWgsE/N` 是标记相对地点模型的东、北米差。
- `select` 中 `path=asnf.b` 是选中标记的渲染入口，`path=bkaa.o` 是构建选中标记时的位置 setter。记录范围为同一次 `asnx.bE` 激活。`path=sheet-cache` 读取激活返回后的锚点缓存，只能证明缓存值。
- `selMinusListE/N` 为观测锚点减列表标记的东、北米差。`wgsE/N` 为选中地点模型相对最初列表模型的米差，应与绘制偏移分开核对。`immutableSame` 对照地点协议对象中不可变坐标的引用身份，`modelPointSame` 对照原生模型缓存的坐标对象身份。`argIsModelPoint` 说明观察到的渲染参数或缓存是否就是该模型点。
- `listRoad` 和 `selectedRoad` 是两次取点时宿主地图是否采用道路坐标。只有当两个模式一致，结果才适合判定该模式下的对齐。距离按球面半径 6,371,010 米的局部东、北分量计算。
- `other-anchor` 表示作用域内的目标距已知样例 WGS 和列表锚点均超过 2 米。这种情况省略数值，避免记录其他位置。参考点最多保留三条，三分钟后不再使用。日志只含样例代号、差值、路径与布尔状态。
