# 来源图标

所有图标随 App 本地打包，运行时不访问图标 CDN 或各机构网站。

- 支付宝、微信、币安：来自 [Simple Icons](https://github.com/simple-icons/simple-icons)，固定提交 `4d29a35c954699b389a834aacc97dd6e7e74143c`，以品牌色着色。保留原项目 `CC0-1.0` 许可于 `SIMPLE-ICONS-LICENSE.txt`。
- 银行：来自 [cellier/bank-icon-cn](https://github.com/cellier/bank-icon-cn)，固定提交 `f345fe3b420e7ab2d069967cb2d1f53d3d51b7d1`。保留原始图形与颜色，移除编辑器元数据。原仓库未声明许可；标识的商标权归各机构所有。
- 东方财富：来自 [东方财富网](https://www.eastmoney.com/) 的网站图标，原文件 `https://www.eastmoney.com/favicon.ico`，原图为 32 × 32。
- 众安银行：来自 [ZA Bank 官网](https://bank.za.group/) 使用的银行标识；汇丰银行和嘉信证券分别来自 [汇丰香港](https://www.hsbc.com.hk/) 与 [Charles Schwab](https://www.schwab.com/) 官网的 Apple Touch 图标。原图与处理后摘要、资源地址记录于 `provenance.json`。
- 四个通用图标（支付、银行、投资、其他）为本项目绘制。

原始标识保持比例和透明背景，栅格化为 96 × 96 PNG 供原生 ImageView 使用。各文件上游 URL、原始与栅格化资源的摘要记录在 `provenance.json`。这些图标仅用于标识来源，不表示机构提供自动同步或背书。

银行覆盖：工商、农业、中国、建设、交通、邮储、招商、中信、浦发、兴业、民生、光大、平安、广发、华夏、北京、众安、汇丰。投资来源包含东方财富、币安和嘉信证券。


新增来源覆盖港美银行与券商（如第一证券 Firstrade、微牛、华盛、盈立、雪盈、E*TRADE、耀才）、内地券商（含国泰君安、海通、光大、方正、长江）、基金及支付平台，并内置住房公积金，共 94 个可选预设。优先使用对应机构官网公开图标或上述银行图标库；住房公积金及暂缺合适资源时使用项目绘制图标或中性缩写标记，不仿制机构标志。每个文件的来源、处理方式与 SHA-256 见 `provenance.json`，运行时不联网请求图标。

唯一预设目录位于 `server/modules/finance/sources.json`，构建时复制到 APK 的 `assets/finance/sources.json`。新增来源只需补充该目录、对应 PNG 与资源溯源，不需要新增账户专属代码，也不会向用户账本自动添加账户。
