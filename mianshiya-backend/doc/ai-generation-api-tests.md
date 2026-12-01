# AI 生成接口测试与验收说明

日期：2026-11-30。与 `AiGenerationController`、`GenerationApplicationService`、`AiReviewService` 实现对照。

## 1. 测试范围与执行事实

- 后端新增 JUnit 5 / Mockito / MockMvc 样例，默认 Mock SDK，不需要真实密钥，不产生模型调用费用。
- 当前环境 Maven 执行受限，未完成后端编译和 JUnit 运行，本文的“预期”不代表实际测试通过。
- MockMvc standalone 样例不包含真实 Sa-Token 拦截链；鉴权必须用启动后的应用补充验证。
- 用户已执行 `sql/20261130_ai_generation.sql`；不要为了测试重复执行一次性 DDL。
- 前端构建规范检查与后端数据库/Redis/ES真实联调是不同验证层，不能相互替代。

## 2. 运行准备

1. 测试库准备有效管理员、普通用户、题库B、题目Q（无答案）和题目A（已有答案），保存其真实ID。不得在生产库执行破坏性测试。
2. 先保持 `ai.enabled=false` 验证关闭行为；再在测试环境按 `application-ai-example.yml` 配置测试适配器或受控模型。
3. 真实 HTTP 请求沿用项目登录态 Cookie 或 Sa-Token 请求头；不要把示例中的 `<...>` 当成真实值。
4. 后端正常开发环境可执行 `mvn -Dtest="com.ljx.mianshiya.ai.**.*Test,QuestionSearchTest" test`。这是待用户环境执行的命令，不声称本机已运行。
5. 测试付费路径优先替换 `AiProviderAdapter` 为固定返回结果的测试 Bean；不得仅为跑样例直接批量调用真实模型。

## 3. 统一协议

- 路径前缀：后端 `/api/ai/generation`；前端通过现有 `/api` 代理，不修改后端端口约定。
- 响应体：`{code,data,message}`。业务成功 `code=0`；参数 `40000`；未登录 `40100`；非管理员 `40101`；不存在 `40400`；状态冲突/服务暂不可用 `50001`。
- 正常提交返回 HTTP 202，其他成功通常 HTTP 200；不要仅看 HTTP 200/202 判断业务成功，必须检查 code。
- ID 在响应中为字符串；提交 JSON 的 Long ID 支持数字字符串，建议前端始终传字符串。
- POST 提交携带 `Idempotency-Key`，同管理员同键同规范化输入返回原任务，同键不同输入拒绝。

## 4. 每个接口的输入、调用与预期

| 编号 | 调用方式与输入 | 正常预期 | 边界/异常样例与预期 |
| --- | --- | --- | --- |
| C01 | GET `/config` | data含enabled、方向字典、maxCount，不含密钥/endpoint | 未配置时enabled=false；未登录40100、普通用户40101 |
| Q01 | POST `/questions`，key=q01；`{"description":"集合基础","directionCode":"JAVA","count":20,"questionBankId":"<B>","generateAnswers":false}` | 202/code0，taskId字符串；任务与20个QUESTION项持久化；请求线程不等待SDK | count=0/-1/51、方向UNKNOWN、描述空/超2000、非法ID、key缺失均40000；不存在题库40400 |
| Q02 | 同上generateAnswers=true，count=2 | 类型QUESTIONS_WITH_ANSWERS；2个QUESTION及2个依赖ANSWER项 | 模型失败题解依赖项不发调用；部分成功显示PARTIAL_FAILED；题目与关联同事务 |
| A01 | POST `/answers`，key=a01；`{"questionIds":["<Q>"],"notes":"面试口述版","overwriteExisting":false}` | 202/code0，保存题目内容版本快照，创建ANSWER项 | 空数组/>50/非法ID40000，不存在题目40400；重复ID去重后只生成一次 |
| A02 | 对已有答案A提交，overwriteExisting=false/true | false拒绝40000；true仅生成候选版本，不改原answer | 任务失败/取消不得覆盖已有答案 |
| T01 | GET `/tasks?current=1&pageSize=10&status=RUNNING&taskType=QUESTIONS` | data为records/total/current/size；无输入快照或租约内部字段 | current=0、pageSize=101、未知状态/类型40000；空结果records=[] |
| T02 | GET `/tasks/<taskId>` | 状态/计数/费用及stageCounts；组合计数按QUESTION/ANSWER解读 | 不存在40400；超Long/非数字ID40000；不泄露inputSnapshot |
| T03 | GET `/tasks/<taskId>/items?current=1&pageSize=20` | 逐项类型、序号、状态、题目/候选题解ID、错误摘要 | 不存在任务40400、非法分页40000；不返回完整输入/输出快照 |
| T04 | POST `/tasks/<taskId>/cancel` | code0/data=true；停止新增调用，已存结果保留 | 重复取消不删数据；不存在40400；取消与保存竞争由租约/事务校验 |
| T05 | POST `/tasks/<taskId>/retry` | 仅失败且未耗尽次数的项回队列；成功项不重跑 | 已取消、无可重试项、次数耗尽返回明确业务错误；重试不清总次数 |
| P01 | GET `/questions/<questionId>` | 管理员可预览待审核题目及contentVersion | 不存在/删除40400，普通用户不可绕过权限预览 |
| P02 | GET `/answers/<answerVersionId>` | 返回候选Markdown、questionVersion、reviewStatus | 不存在40400，不输出SDK配置/调用原文 |
| R01 | POST `/questions/<id>/review`；`{"approved":true,"expectedVersion":1,"comment":"通过"}` | 审核为APPROVED，记录审核者并写Outbox，题干版本不因审核改变 | approved/版本缺失40000；版本过期或相反重复审核50001；同结论重复调用幂等 |
| R02 | POST `/answers/<id>/review`；`{"approved":true,"expectedVersion":1,"overwriteExisting":false}` | 无旧答案且版本匹配时发布，原子更新candidate/question/Outbox | 已有答案但未明确允许替换40000；题目已编辑50001；同结论重复审核不重复发布 |
| R03 | R02允许overwriteExisting=true | 先保存旧正式答案历史，再发布新答案；版本号在题目行锁下分配 | 并发审核/人工编辑不得丢失答案；拒绝审核不改正式answer |
| S01 | GET `/statistics?days=7` | 聚合调用、质量、审核、队列、Outbox和P95，不含原文 | days=0/91或非数字40000；没有数据时P95=null |

所有接口都需额外执行：无会话、普通用户、管理员撤权后旧会话、管理员删除后旧会话。预期只有当前数据库仍为admin的用户可调用。

## 5. 提交与查询手工调用示例

以下示例仅描述调用，不由本任务执行；使用测试管理员会话及测试题库。

```http
POST /api/ai/generation/questions
Content-Type: application/json
Idempotency-Key: qa-java-20-001
Cookie: <测试管理员会话>

{"description":"Java集合基础，适合初级面试","directionCode":"JAVA","count":20,"questionBankId":"<B>","generateAnswers":true,"notes":"先总结后详解"}
```

预期返回 `{"code":0,"data":{"taskId":"...","status":"QUEUED"},"message":"ok"}`。随后GET `/tasks/<taskId>`及`/items`查看持久化进度。

同键重复提交必须返回相同taskId；只改count再用同键应返回50001。成功后即使题库删除、答案已变化，同规范化请求重放仍返回已有任务；不重新读取变化资源来误判成新生成。

## 6. SDK、解析与故障注入

| 场景 | Mock输入/操作 | 预期 |
| --- | --- | --- |
| 正确编号 | `1. 什么是HashMap？`，期望1题 | 获得一条规范化题目；标签由JAVA映射为Java |
| 错误编号/说明 | 从2开始、额外标题、JSON/外层围栏、多余答案 | INVALID_OUTPUT，不当作成功入库，受总次数限制重试 |
| 数量/重复/超长 | 少于要求、同题重复、标题257字符 | 拒绝/受限补题，不无限调用；已有输出保存失败时优先重试落库 |
| 正确题解 | 两个必要Markdown二级标题、有内容、平衡内部代码围栏 | 校验通过，仅保存候选；保留正常泛型与代码 |
| 空核心结论 | 核心结论标题后立即详细解析 | 受控INVALID_OUTPUT，不抛StringIndexOutOfBoundsException |
| 超长/危险Markdown | 超60000 UTF-8字节、脚本、危险协议 | 拒绝候选；普通`content=`代码不误判为HTML事件 |
| 429/临时5xx | SDK抛可重试异常，带Retry-After | 持久化退避与抖动；不阻塞HTTP线程；次数/费用有界 |
| 内容拒绝 | content_filter/refusal | 不切备用模型绕过拒绝，不发布内容 |
| 主模型不可用 | 临时服务异常，备用启用 | 主备每次均独立预算和审计；可用备用返回实际provider/model |
| Redis故障/预算耗尽 | Lua执行异常/返回0 | 停止外部付费调用，不能绕过预算 |
| DB落库失败 | 输出保存后模拟事务失败 | 题目与关系不产生半写；恢复优先使用outputContent |
| 双Worker | 旧租约过期、新Worker领取后旧Worker提交 | fencing拒绝旧提交，只保留一次结果 |
| 取消竞争 | SDK运行时取消 | 停止后续调度、旧租约无法落库；已付费调用可能仍计费 |
| 题目编辑竞争 | 生成后、审核前修改题干/正式答案 | 版本冲突，不覆盖人工新内容 |
| 审核隔离 | PENDING/REJECTED题目从公开详情/列表/题库/ES/DB降级访问 | 均不可见；管理员可预览，历史APPROVED仍可见 |
| ES历史无审核字段 | 用旧ES文档执行公开搜索 | 以数据库审核为准，不依赖旧索引字段；超过有界授权集合时DB降级，避免伪分页 |

## 7. 自动化样例定位

- `src/test/java/com/ljx/mianshiya/ai/application/GenerationApplicationServiceTest.java`：正常提交、组合依赖、方向/数量/ID边界、幂等重放与变更资源、旧答案保护。
- `.../AiGenerationControllerTest.java`：所有核心路由、202响应、长ID、分页、错误脱敏；standalone不验证真实鉴权链。
- `.../AiReviewServiceTest.java`：审核参数、版本冲突、旧答案保护及事件。
- `.../AiOperationsServiceTest.java`：统计窗口及空数据、关闭监控。
- `.../core/*Test.java`：Prompt、解析、SDK调度、主备与provider限流。
- `.../store/*Test.java`、`.../worker/*Test.java`：预算、幂等、恢复及执行边界，具体以落地测试文件为准。
- `.../QuestionVersionGuardTest.java`、`esdao/QuestionSearchTest.java`：手工历史与审核搜索隔离。

## 8. 上线前必须完成的验证

- 在正常Maven环境编译并运行全部新增及旧回归测试，核对SDK依赖与现有Jackson/OkHttp等依赖兼容。
- 在真实MySQL/Redis/ES测试环境验证事务、租约、Lua、审核隔离和旧业务CRUD，Mock不能证明数据库方言/并发正确。
- 浏览器验收 `/admin/ai` 三模式、幂等重试、任务刷新、候选预览、审核及统计卡；未配置时保持可读历史、不可提交。
- 核实供应商授权、真实模型/价格、计价币种与外传范围，再用最小额度开启真实调用；密钥不写入文档或前端。
