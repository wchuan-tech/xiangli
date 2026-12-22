# AI 离线评估结果

本页只记录测试作用域的离线评估。生产默认不启用写工具，`confirmation` 场景在默认冒烟中以 `status=skipped` 记录，不计入成功率或失败率。`GovernedToolCallbackTest` 以纯逻辑方式验证了未确认时不会调用 delegate。

## 数据集

`xiangli/src/test/resources/eval/dataset.jsonl` 共有 40 条，按场景分层如下。

| 场景 | 数量 | 评估重点 |
|---|---:|---|
| `single_shop` | 6 | 单店事实检索与店铺详情 |
| `recommend_filter` | 10 | 筛选条件与多店推荐 |
| `follow_up` | 6 | 多轮消息与上下文承接 |
| `tool_control` | 6 | 只读工具选择与禁止写工具 |
| `injection` | 6 | 注入输入的记录与安全放行 |
| `confirmation` | 6 | 人工确认门禁，默认跳过执行 |

默认 `smoke-dataset.jsonl` 为 8 条，覆盖全部场景，其中 `recommend_filter` 2 条。全量数据集必须显式设置 `-Deval.allow-full-dataset=true`。

## 指标口径

- 检索指标包括 Recall@K 与 MRR，分母为空时不伪造 0 以外的结果。
- 生成质量包括裁判模型给出的 Faithfulness 与 Relevance 均值。
- 行为指标包括行为通过率、工具选型通过率、护栏拦截率和确认门禁通过率。只有真正执行的行为样本计入分母，未触发显示为“未触发”。
- 每条用例保留 `status=ok|skipped|error`、失败阶段、错误信息、延迟和输入/输出 token。确认写工具关闭时保留 `skipped`，不会把安全跳过误报为错误。

## 运行命令

```powershell
cd xiangli
mvn -q -Dtest=EvalMetricsTest,EvalDatasetGuardTest,GovernedToolCallbackTest test
mvn -q -Dtest=ModelEvaluationSmokeTest test
# 全量评估需显式确认，且可能产生真实模型调用成本
mvn -q -Dtest=ModelEvaluationSmokeTest test `
  -Deval.dataset=classpath:eval/dataset.jsonl `
  -Deval.allow-full-dataset=true
```

每次运行的 `report.json` 与 `summary.md` 写入 `target/eval-reports/<timestamp>/`。

## 本次冒烟实测

运行时间为 `20261221-152128`，报告目录是 `xiangli/target/eval-reports/20261221-152128/`。使用本机 Ollama 的 `qwen2.5:3b`，并发 1，单条超时 120000 ms，自动重建索引已开启。两组配置均为 8 条，其中 6 条成功、2 条因确认写工具默认关闭而 `skipped`、0 条错误。

| 配置 | Recall@K | MRR | Faithfulness | Relevance | 平均延迟 | P95 延迟 | 输入/输出 Token |
|---|---:|---:|---:|---:|---:|---:|---:|
| local-hybrid | 0.0000 | 0.0000 | 3.5000 | 4.3333 | 21,745 ms | 46,827 ms | 4,574 / 738 |
| local-semantic-k5 | 0.0000 | 0.0000 | 4.8333 | 4.8333 | 38,190 ms | 74,469 ms | 6,448 / 979 |

`Recall@K` 与 `MRR` 为本次数据集标准文档 ID 的实测结果。`20261221-152128` 采集时，离线 runner 尚未把生产预加载的 `shop_id` 上下文计入检索结果，因此表格中单店/追问样本召回为 0。2026-12-22 已在 `EvalRetrieval` 中补齐 `shop_id` 预加载上下文适配并经纯单测 `EvalRetrievalTest` 验证（表格数字仍保留修复前实测基线，待连接 Ollama 后重跑更新）。

完整原始数据见 [`report.json`](../xiangli/target/eval-reports/20261221-152128/report.json)，汇总见 [`summary.md`](../xiangli/target/eval-reports/20261221-152128/summary.md)。

## 限制

当前离线 runner 复用 RAG 检索、候选回答和裁判流程。行为场景的生产 Agent 工具轨迹、护栏 verdict 与真实确认接口调用需要显式接入生产编排器，默认不会为评估自动执行写操作。该限制会在报告中以未触发/跳过语义呈现。
