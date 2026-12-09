# RMG Palette 配色来源

`app/src/main/assets/transit/metro-colors.tsv` 的色值优先采用同城同线匹配到的 RMG Palette。跨来源匹配使用线路全名或上游明列的别名。例如，广州图的「APM线」对应 RMG 的「珠江新城旅客自动输送系统（APM线）」；深圳图的「2号线/8号线」只有在两个名称对应同一色值时才采用该色。遇到别名色值冲突保留城市线路图的颜色。[RMG Palette 固定版本](https://github.com/railmapgen/rmg-palette/tree/c0cff2216dae790e90432ab6ed8a592cc8ef7879) · [高德地铁图来源与生成](metro-colors.md)

RMG 的城市表和配色文件分别是 `public/resources/city-config.json` 和 `public/resources/palettes/<city>.json`。上游收录多种交通系统，也保留部分历史和规划配色。本次使用已确认线路的 `colour` 字段，香港迪士尼线为 `#E66EA5`，广州 APM 线为 `#00B5E2`，广州 1 号线为 `#F3D03E`。RMG 是社区维护的配色资源，各地参考资料见上游 README。[香港配色](https://github.com/railmapgen/rmg-palette/blob/c0cff2216dae790e90432ab6ed8a592cc8ef7879/public/resources/palettes/hongkong.json) · [广州配色](https://github.com/railmapgen/rmg-palette/blob/c0cff2216dae790e90432ab6ed8a592cc8ef7879/public/resources/palettes/guangzhou.json)

城市线路图之外，本次还收录下列可独立核验的 RMG 条目。它们使用城市和线路名称识别，表中的高德线路 ID 留空。

| 城市 | 线路 | 运营依据 |
| --- | --- | --- |
| 北京 | 亦庄 T1 | [北京市人民政府](https://www.beijing.gov.cn/renwen/rwzyd/qxdw/lsychmqdd/jkqT1x/202309/t20230927_3268022.html) |
| 上海 | 松江有轨电车 1、2 号线 | [上海市政府公开答复](https://www.shanghai.gov.cn/gwk/search/content/1f78ebcd25944e9996b61589168f982d) |
| 镇江 | 宁句线，服务句容 | [句容市 2026 年政府工作报告](https://www.jurong.gov.cn/jurong/c100307/202601/491d661d330f49d5862fcafc83634d5d.shtml) |
| 广州 | 海珠有轨 1 号线、黄埔有轨 1、2 号线 | [广州市交通运输局](https://jtj.gz.gov.cn/gkmlpt/content/10/10093/post_10093870.html) · [广州市交通发展年度报告](https://ghzyj.gz.gov.cn/attachment/8/8028/8028118/10830253.pdf#page=41) |
| 香港 | 轻铁 505、507、610、614、614P、615、615P、705、706、751、761P | [港铁轻铁及巴士服务](https://www.mtr.com.hk/ch/customer/services/lt_bus_index.html) |

生成器默认校验 RMG 固定提交的源码包 SHA-256。若上游重打包，可检出上述提交并通过 `--rmg-dir /path/to/rmg-palette` 运行同一生成器。本地离线模式也会校验所有实际读取的资源文件摘要。

RMG 项目元数据标为 `GPL-3.0-only`，资源包元数据标为 `GPL-3.0`。本仓库随附上游许可全文及作者、固定源码位置和转换说明；两者随 APK 中的明文配色表分发。[上游许可](https://github.com/railmapgen/rmg-palette/blob/c0cff2216dae790e90432ab6ed8a592cc8ef7879/LICENCE) · [资源包元数据](https://github.com/railmapgen/rmg-palette/blob/c0cff2216dae790e90432ab6ed8a592cc8ef7879/package/package.json) · [转换程序](rmg_palette.py)
