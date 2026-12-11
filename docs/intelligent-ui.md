# 互动工作面 (Live Surface)

聊天里遇到需要动手调整的计算、表单、结构图或计划时，模型可以调 `render_interactive_ui`。简单问答仍用文字。点卡片底部可全屏或钉选到工作台；进度、表单和参数留在本机，重开同一张卡会恢复。手头正开的不是原会话时，不会把结构化回答悄悄发到另一段聊天。清除原会话也会清掉关联卡片和钉选。

例如预算计算器直接令 `engine` 为 `native` 并传入以下 `ui_spec`：

```json
{"title":"年度预算","fallback":"一年花费 = 月数 × 每月金额。","widgets":[{"id":"budget","type":"interactive_calculator","title":"拖动金额，调整月数","items":[{"id":"monthly","label":"月预算","control":"slider","min":0,"max":5000,"step":50,"value":800},{"id":"months","label":"月数","control":"stepper","min":1,"max":24,"step":1,"value":12}],"outputs":[{"label":"合计","formula":"monthly*months","unit":"元"}]}]}
```

对工具对象字段较严格的供应商，可将上面的完整对象序列化后放进 `ui_spec.json` 字符串。两种表示进入同一验证器，权限不变。

## 原生组件协议 v1

卡片需要 `title`、`widgets`（1–12）；可指定 `layout:"stack"|"grid"`，建议总是给 `fallback`。每个组件有唯一 `id`、`type`、`title` 和 `items`。每一行都要有唯一 `id`、`label`，可附 `detail`。宽度足够时网格排成两列，窄屏保持单列以便阅读。

| type | 补充字段和行为 |
| --- | --- |
| comparison_matrix | 组件 `columns`；行 `cells` 与列数相同，可搜索、按列排序、展开差异 |
| interactive_calculator | 行 `min/max/value/step`，`control`: slider/stepper/select（选数值需 `options`）；组件 `outputs:[{label,formula,unit?}]`。允许算术、幂、比较、条件与固定数学函数 |
| hotspot_diagram | 行 `x/y` 取 0–100；可传组件 `paths`（100×100 视窗的 SVG path d，不接受 URL）；点图或标签查看对应说明 |
| action_checklist | 勾选每项，保存进度 |
| timeline_planner | `start/duration/lane`；按泳道排列，点节点看说明 |
| data_chart | 组件 `chart`: line/bar/radar/ring；行 `value/unit`；点图形或可访问标签取值 |
| structured_form | 行 `control`: text/toggle/single/multi/slider；single/multi 提供字符串 `options`，slider 提供数值边界；提交先由所有者审阅 |
| tabbed_explorer | 标签显示不同 `detail` |
| diff_review_card | 行 `before/after`；红绿差异可折叠，展示不代表批准 |
| kpi_strip / callout_grid | 行 `value/unit/detail`；点指标展开说明 |

协议严查尺寸、ID、字段、公式与数值边界。无有效数据时显示文字；未知控件不会成为系统指令。

## 离线微应用与动作

`engine:"sandbox_html"` 使用 `{title,html,actions?,fallback?}`。它不是通用浏览器：支持常用 HTML 控件、安全内联 CSS、SVG 图形、Canvas 2D、受预算约束的循环、函数和帧动画。使用 `document.getElementById`、`canvas.getContext("2d")`、`requestAnimationFrame`、以及 click/input/change 等事件。可用 `window.HoshinoUI.emit("local_compute", {…})` 保存小型状态，从 `HoshinoUI.state` 恢复。预声明动作可通过 `HoshinoUI.emit(actionId,payload)` 提议；不会因此直接调用工具、写配置或发送消息。依赖浏览器宿主特权或不受支持语法的代码会降级为文字。

应用只运行自己打包并带单次随机 nonce 的两段脚本：MIT 授权的 Acorn 与能力白名单解释器。模型代码只作为数据解析；不直接注入页面执行，不使用 `eval`，不将 DOM、系统服务或原型链交给它。浏览器侧还禁止网络、文件、导航、剪贴板桥接、摄像头、地理位置以及弹窗。无所需隔离消息接口的旧 WebView 显示文字保底，不降低隔离标准。

`actions` 每项包含 `id,label,kind,payload?`。`local_compute` 本地更新；`send_structured_reply` 经原生审阅回到原会话；`propose_custom_ai_patch` 只指向已存在的角色与提案 ID；`request_tool_execution` 只接受应用已注册的窄类型动作并请求原生审批，可请求连接或调音状态，也可请求在 flat / quiet / soft 三个已有调音配置间切换（须单次确认）。不能绑定任意命令、文件路径、外链或凭据。模型调用 `pin_interactive_ui` 只显示钉选建议，不会替所有者保存。

可信工具事件绑定原会话、原调用 ID、轮次及持久事件序号。输出文字、网页内容、附件文本和过期回执不能冒充新的交互回执。卡片和状态单独保存在 Android 应用沙盒，不改 dsh 或其 JSONL 格式。

## 检验范围

- Node 构建和 `node --test test/intelligent-ui.test.mjs`（在 `node-host` 运行）验证组件、公式、资源限制、降级和真实/过期回执。
- `IntelligentUiPolicyTest`、`LiveSurfaceEntryTest` 覆盖原生解码、原会话隔离、确认前不会提交、真实 Compose 点击、钉选与清理。
- `python3 tools/tests/iui-miniapp-browser.py --browser /path/to/chrome-headless-shell` 使用本地 Chromium 检查真实 Canvas 像素、事件、恢复的状态、未知接口及脚本预算降级。
- 这些不代替真实手机 WebView、60/120Hz 帧率、跨版本覆盖安装和供应商端调用验证。
