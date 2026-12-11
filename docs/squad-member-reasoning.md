# 群聊成员推理设置

在群内点成员头像/成员详情编辑称呼、头像和推理档。不需要暂停讨论。姓名、头像和选择按群内稳定成员 ID 一起保存在手机；不会因改名或换档而分裂会话。已经开始的回复使用原来的档位；还没开始的成员步骤从最新设置取一次快照。回复标签标识本次请求，不代表读取了模型的私有推理。

- **自动**：每次出场在本地按协作环节、任务与附件选择。简短点名优先低，分工通常中，审阅/汇总或复杂任务优先高。只选本模型可用的常规档，不偷偷启用超高、Max 或并行。没有适合的档就保留服务商默认。
- **手动**：优先使用模型目录明确声明、内核也识别的档位。支持字符串以及含 `effort` 字段的模型目录格式。少数固定官方直连适配器复用本地已经实现的等级/预算映射，不按中转服务的模型昵称猜档。模型不支持、能力未知或旧选择已消失时不发送强制档位、不换模型、不靠追加提示词冒充。部分接口能聊天但无法手动调节推理。自动不等于关闭；未覆盖时不发送 `reasoningEffort`。没有额外的模型请求或托管服务，实际正常回复仍按用户所配供应商计费。
- **迁移**：278 的成员保留原来保存的档（旧版已把“默认”转换成固定值，无法追溯当时意图）。新建成员默认自动；显式选择的最低档 `minimal` 不和 `low` 混淆。档位编辑不会更改模型总输出预算、提高权限或开启二次分派。
- **核对**：`SquadEngineTest.liveProfileEditsAreAtomicAndApplyOnlyAtNextDispatch` 走实际应用调度入口；`SquadMemberReasoningTest` 验证跨模型筛选、自动、真实序列化和自动决策范围；`SquadModelDiscoveryTest` 使用本地 HTTP 模拟服务验证目录解析，无真实供应商费用。协议参考：[Gemini 思考](https://ai.google.dev/gemini-api/docs/thinking)、[Anthropic 预算](https://platform.claude.com/docs/en/build-with-claude/extended-thinking)、[OpenAI 推理](https://developers.openai.com/api/docs/guides/reasoning)；本机实际适配仍受随包 DSH 和用户配置限制。
