# 城市轨道交通线路色

APK 内的[最终线路色表](../../app/src/main/assets/transit/metro-colors.tsv)覆盖 **59 城、405 条城市/线路记录**。用高德公开线网识别线路，并用用户指定的 RMG Palette 补色。355 条高德记录匹配到同城 RMG 色，其中 350 条的色值发生变化；32 条沿用高德色。另收录 18 条单独核对过的线路，其中包括镇江宁句线和香港轻铁。最终表内广州 1 号线为 `#F3D03E`，上海 1 号线为 `#E3002B`，香港迪士尼线为 `#E66EA5`。运营线网和配色会随资料更新。[RMG 来源、版本与许可](rmg-palette.md)

[高德全国地铁图](https://www.amap.com/ssr/subway)提供分城市的公开线网图。[城市索引](https://m.amap.com/subway/data/citylist.json)与城市图一起更新。2026-12-09 的索引收录 58 座城市，包含地铁以及线网图中标出的轻轨、市域线等。模块查表使用城市和线路名，也保留图上可核实的高德线路 ID。只有线路名、所属城市、颜色及 ID 写入 APK。

| 范围 | 高德城市图 | 高德城市/线路记录 | 合并后城市 | 合并后记录 |
| --- | ---: | ---: | ---: | ---: |
| 大陆 | 52 | 354 | 53 | 361 |
| 香港、澳门、台北、高雄、台中、桃园 | 6 | 33 | 6 | 44 |
| 合计 | 58 | 387 | 59 | 405 |

### 高德输入

城市图的 `i` 与索引的 `adcode` 对应。`l[].ln` 是图上的线名，`l[].cl` 是该线的六位 RGB。`li`、`ls` 和方向分支的 `f[].li` 提供高德线路 ID。源图共 401 个线路条目。上海、广州、香港等城市中，同名同色的支线或分段合并为一条，保留各方向的 ID。例如，广州、上海的 1 号线在两张图中分别为 `FCD600` 和 `E3002A`。这些数值描述高德图上的颜色，运营商的标识规范可能选用不同的 RGB。[广州线网数据](https://m.amap.com/subway/data/4401_drw_guangzhou.json) · [上海线网数据](https://m.amap.com/subway/data/3100_drw_shanghai.json) · [香港线网数据](https://m.amap.com/subway/data/8100_drw_xianggang.json)

生成器遇到同城同名却颜色不同的条目时会报错，供更新者复核。此次输入中有四个线路 ID 在不同城市图中指向不同颜色，已从 ID 列排除。合入 RMG 色后有 20 个原本同色的跨城 ID 又出现歧义，也从 ID 列剔除。对应线路仍可按城市及线名查询。此目录用于线路配色，国内供应商的路线适用范围继续按端点边界判断。

### 生成

生成器使用 Python 标准库，在仓库根目录运行。默认读取仓库中固定的[高德事实快照](amap-metro-colors.tsv)和固定版本的 RMG Palette，写出 `app/src/main/assets/transit/metro-colors.tsv`。TSV 无标题行，每行依次为六位城市编码、城市名称、线路名称、六位 RGB、以竖线分隔的高德线路 ID。图源未提供 ID 时保留空列。

```sh
python3 core/data/generate-metro-colors.py
```

此次合并产物 SHA-256 为 `cfc955713a549335367fcaebfbc4a411e00278c5d7eae8845d0e1eb21371e084`。高德快照 SHA-256 为 `5e1b1c758e93091a6b25dc89d64d7be10c81aa757f13f423949c4a985424a5ae`。使用已有的 RMG 检出目录时传入 `--rmg-dir /path/to/rmg-palette` 即可离线生成。

更新高德快照时使用 `--refresh-amap`，也可以用 `--input-dir` 指向含 `citylist.json` 和全部 `<adcode>_drw_<spell>.json` 的目录。审查更新时可用 `--amap-snapshot` 和 `--output` 指定两个临时文件，对比版本差异。上游发布新的城市或线路后需要重新生成、审查并构建模块。
