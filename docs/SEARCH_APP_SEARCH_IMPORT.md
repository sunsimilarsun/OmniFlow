# 应用内搜索 JSON 导入接口

软件优先使用应用主动公开的 Android 标准搜索和快捷方式。特殊 URI 在外部配置后，通过现有“导入应用搜索适配器 JSON（候选规则）”导入，不新增城市、地图 Key 等应用内配置页面。

## 格式与使用

入口：设置 → 来源与快捷入口 → 高级编辑与应用创建器 → 备份与维护 → 导入应用搜索适配器 JSON（候选规则）。该操作替换自定义候选库，保留内置候选、已保存搜索来源和默认来源；先用“复制自定义适配器 JSON”保留原候选。

```json
{
  "schemaVersion": 1,
  "adapters": [{
    "id": "my-baidu-map-search",
    "name": "百度地图 · 上海地点搜索",
    "packageName": "com.baidu.BaiduMap",
    "urlTemplate": "baidumap://map/place/search?query={query}&region=%E4%B8%8A%E6%B5%B7&src=andr.omniflow.search",
    "evidence": "user_supplied",
    "referenceUrl": "https://lbsyun.baidu.com/docs/webapi?title=mapadjustment%2Furi%2Fandriod"
  }]
}
```

上例明确选择上海，只是格式示范，不会自动导入。完整外部模板见 [地图模板](../examples/search/app-search-adapters.template.json)：填好自己的城市和腾讯开发者 Key，或删除不用的条目；仅保留 `{query}`，其余花括号占位符必须替换。未填完的模板会被拒绝。

- `id`：3–64 位，以小写字母开头，之后为小写字母、数字、`_`、`-`，不得和内置或其他候选重复。
- `name`：1–60 字符；`packageName`：实际 Android 包名，决定唯一目标应用。
- `urlTemplate`：一个 `{query}`，必须位于查询参数值中。搜索时 Search 对关键词进行一次 UTF-8 百分号编码；城市等固定参数需在外部编码好。JavaScript 可使用 `encodeURIComponent(city)`。
- `evidence`：自定义 URI 必须写 `user_supplied`。导入不提升来源可信度，也不代表目标 App 已经兼容。
- `referenceUrl`：可留空；有值时必须是 HTTPS 说明地址。固定六字段，不接收额外 Intent、组件或执行指令。

支持 HTTPS 或明确标注的公开 App 搜索 URI。拒绝本地文件、内容提供器、Intent 指令、电话、短信、邮件等非搜索协议。所有 App URI 始终绑定指定包；失败不会去掉包名再交给浏览器。

导入后进入目录试运行，输入可辨认的关键词，返回确认真实结果后保存。导入本身不会发送查询、启动其他应用或启用新来源。不要将“从 JSON 导入（会覆盖）”的完整规则备份入口与候选导入混用。

## 本轮核实的地图协议

| 应用 | 可用方案与限制 |
| --- | --- |
| 高德 | 已有内置候选。官方明确给出不带坐标的关键词搜索示例，当前模板吻合；无需在 Search 增加城市配置。[官方文档](https://developer.amap.com/api/amap-mobile/guide/android/search) |
| 百度地图 | 官方提供 `baidumap://map/place/search`，搜索范围可选城市、边界或中心点加半径；本模板选择固定城市，避免依赖未明确说明的全空范围行为。[官方文档](https://lbsyun.baidu.com/docs/webapi?title=mapadjustment%2Furi%2Fandriod) |
| 腾讯地图 | 官方提供 `qqmap://map/search`，`keyword` 和开发者 Key（`referer`）必填，`region` 可选。需自己的有效 Key，不能用应用名称或示例 Key 代替。[官方文档](https://lbs.qq.com/webApi/uriV1/uriGuide/uriMobilePoisearch) |

以上是官方协议依据，尚无用户手机上的三地图实际搜索验收。应用版本、安装状态及服务授权仍需本机试运行确认。地图协议不是 Android 通用搜索接口；目标 App 没有发布标准搜索时，软件不能凭名称自动推导其内部页面。
