# 模块使用的大陆区域边界

`MainlandRegion.containsLocation(latitude, longitude, accuracyMeters)` 接受 WGS84 经纬度和定位提供方报告的水平精度（米）。模块使用 Natural Earth 的 1:1000 万 Admin 0 Countries 陆地区划数据，固定在 `v5.1.2` 发布标签，选取 `ADM0_A3=CHN`。这份数据将香港、澳门、台湾分别列为 `HKG`、`MAC`、`TWN`。海南岛属于所选几何。海岸线之外的海域不触发切换。Natural Earth 数据属于公有领域，可以修改及再分发。[数据下载说明](https://www.naturalearthdata.com/downloads/10m-cultural-vectors/10m-admin-0-countries/) · [使用条款](https://www.naturalearthdata.com/about/terms-of-use/)

生成器保留所选几何中的 70 个环和 14,048 个顶点（不重复存储闭环终点），以十万分之一度量化并压缩到模块自身的 DEX。运行时在内存中解压一次，无需联网、宿主资源或外部 GIS 库。搜索区域判断使用逐边射线法，并计算定位点到海岸和陆界各线段的距离。

全国判据要求定位点位于所选多边形内，且与边界的保守距离大于上报精度半径加 2 公里。2 公里是为小比例尺制图选取的缓冲值，无法保证底图和实时海岸的误差一定小于它。广州内河的补充判据见下文。近海小岛、港口、口岸及其他沿岸城区仍可能继续使用 Google。Android 上报的是带置信水平的定位精度，实际位置仍有误差。区域选择沿用 Natural Earth 的实际控制边界口径。[数据边界说明](https://www.naturalearthdata.com/about/disputed-boundaries-policy/)

## 广州珠江水道

Natural Earth 的中国陆地多边形在珠江三角洲切去了部分水道。例如公开的沙湾大桥、黄埔大桥坐标分别落在该陆地轮廓外约 740 米和 140 米。模块同时核对 geoBoundaries gbOpen 县级行政面，让这些城市过江道路可以使用大陆搜索。[沙湾大桥](https://mapcarta.com/W927109263) · [黄埔大桥](https://en.wikipedia.org/wiki/Huangpu_Bridge)

数据集为 `CHN-ADM2-17275852`，标示年份 2017，来源为 National Administration of Surveying, Mapping and Geoinformation of China、Revolutionary GIS，经 geoBoundaries 整理。该发布项标注 Open Data Commons Public Domain Dedication and License (PDDL) v1.0。补充面由三个历史区划 `Guangzhoushi`、`Panyushi`、`Shundeshi` 拼接构成，去除共同边界后外环有 97 个顶点，均存于模块 DEX 中。这些旧区名仅用于识别来源要素。该面只覆盖珠江三角洲的一部分。[发布元数据及原始来源](https://www.geoboundaries.org/api/current/gbOpen/CHN/ADM2/) · [PDDL 1.0](https://opendatacommons.org/licenses/pddl/1-0/)

仅当上报精度圆完整位于补充行政面内，且误差圆内的位置向全国陆地轮廓外的可能偏离均不超过原有 2 公里制图缓冲，才补充判为大陆。外海与港澳不在这个补充面内。此行政面用于搜索分流，实际定位精度及导航仍需独立验证。

## 重建和验证

Natural Earth 输入文件的 SHA-256 为 `239eec57ac17f100a11e2536cffc56752c318b50ae765b0918ff7aab4ce8f255`，geoBoundaries 输入文件为 `ebc259316773470c93d3340da9e47fd94bf3ef9ff1b103a7f3fb894e64a340a1`。生成器先核验摘要，只需 Python 标准库运行。在仓库根目录执行以下命令。

```sh
curl -fL 'https://raw.githubusercontent.com/nvkelso/natural-earth-vector/v5.1.2/geojson/ne_10m_admin_0_countries.geojson' -o /tmp/mapsbridge-ne-5.1.2.geojson
python3 core/data/generate-mainland.py /tmp/mapsbridge-ne-5.1.2.geojson
curl -fL 'https://www.geoboundaries.org/data/snapshots/1c423398df24ddf6e730b116567d2181c9782778d0459c3f3b76ca2f9f12b6bc/gbOpen/CHN/ADM2/geoBoundaries-CHN-ADM2.geojson' -o /tmp/mapsbridge-gb-chn-adm2.geojson
python3 core/data/generate-pearl-river.py /tmp/mapsbridge-gb-chn-adm2.geojson
./core/test.sh
```
