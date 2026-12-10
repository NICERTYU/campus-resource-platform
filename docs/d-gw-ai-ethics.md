# 郭威：AI 协作记录与工程伦理材料

整理日期：2026-12-10。

> 真实性说明：本文由 AI 根据仓库提交历史、源码、测试及部署脚本整理起草，作为郭威个人过程材料及课程论文的事实底稿。文中“待郭威本人核对与补记”的部分必须由本人亲自阅读、核实并补充真实判断，AI 不代签人工审阅或课堂答辩责任。

## 一、人机协作过程与规则演进

### 1. 规则供给与约束固化

- **初版阶段（2026-10-10，`c3e04e1`）**：在根目录建立 [AGENTS.md](../AGENTS.md)，仅固化了“每次改动创建 Git commit”与“每次改动更新测试并全部通过”两条通用底线；其余架构、锁协议、迁移和文档约束分散在 [technical-plan.md](technical-plan.md)、[api-contract.md](api-contract.md) 与 [小组任务书](../校园资源服务平台小组任务书.docx) 中。
- **过程反思与改进（2026-12-10）**：复核 [课程任务书](taskbook.pdf) 第三节“规则供给”要求后，发现仅 2 条规则不足以让 AI 在多轮跨成员协作中持续遵守双 schema 隔离、契约先行、禁改已发布迁移、禁止自动合并冲突等项目硬边界；因此将上述约束精炼补入 [AGENTS.md](../AGENTS.md)，并配套增加自动化文档校验。

### 2. 典型任务委派、质量隐患识别与人工验证迭代

以下记录均对应仓库内可核查的真实提交与代码位置：

| 阶段 / 提交 | 目标与约束 | AI 协助内容 | 暴露的质量隐患与修正方式 |
| --- | --- | --- | --- |
| MVP 架构与联动（`80e83e8`..`18830bf`） | 先定产品设计与技术方案，再实现双应用、双 schema 隔离与真实 HTTP 联动 | 搭建双 Spring Boot 应用、教室锁协议、Outbox 重试、Testcontainers 与 Playwright 验收 | 为验证测试确实检测行为而非“空断言”，编写 [mutation-probe.py](../backend/resource-app/scripts/mutation-probe.py) 故意将按来源解除改为整室解除，确认核心多来源测试必然失败 |
| 公开仓库与云测试部署（`03bae50`..`8807b5a`） | 清理非项目文件、通过 SSH stdin 部署验证镜像且不污染生产/隐私数据 | 编写 `test_repository_scope.py`、`remote-install.sh` 及远端安装回归测试 | 真实 SSH 部署发现 `docker compose up/exec` 吞掉脚本标准输入导致跳过健康检查与版本记录；通过 `--interactive=false` 与 `</dev/null` 修复并新增 [test_remote_install.py](../tests/test_remote_install.py) |
| 公网 HTTP 登录故障与 HTTPS（`21e6380`..`5751168`） | 排查公网非 HTTPS 登录报错并接入受信任 IP HTTPS 与自动续期 | 定位前端直接调用 `crypto.randomUUID` 在非安全上下文抛异常；配置 Nginx TLS 模板与 Certbot 6 小时定时器 | 暴露“仅靠后端 HTTP 脚本不能替代真实浏览器验收”的盲区；新增缺失 `randomUUID` 时的真实浏览器回归，并在生产构建中隐藏演示账号与默认密码 |
| 注册与账号管理（`20444b3`） | 匿名注册固定 `STUDENT`；改密/改权后注销旧会话；保护最后一个管理员 | 实现 `AccountService`、V3 大小写不敏感索引、用户名分段锁与前后端测试 | 重点防范“旧密码登录与管理员改密并发竞争”及“超过 200 名学生后派单遗漏维修员”两个隐蔽边界，补充双会话浏览器验收与 `/admin/users?role=TECHNICIAN` |
| 失权操作者重放与镜像清理（`f7723d6`、`9b243a6`） | 防止已提交的跨模块命令在操作者随后被停用后永远卡死；防止云主机磁盘被镜像打满 | 调整 `ResourceRestrictions` 先比对 `(version, command_hash)` 幂等确认再校验当前角色；引入公网检查后确认发布并保留 5 套镜像 | 实测补齐 [test_network_recovery.py](../tests/test_network_recovery.py) 的“停用维修员后已提交开工仍能恢复”用例，并保护 `current`/`previous`/`verified` 与容器占用镜像不被误删 |
| 模块拆分与追踪（`87b8250`、`609815a`） | 降低单文件耦合，使 M3 业务与公共协调层各自清晰可维护 | 拆出 `RepairOrderService`、`ResourceRestrictions`、`ClassroomOccupancy`、`WorkflowWrites`、`RestrictionCommands` 并更新追踪表 | 拆解重构体量较大（16 文件），后续复盘发现未走 PR 双人评审，已列为过程改进项 |

### 3. 过程管理中识别到的真实偏差（不回避、不美化）

1. **公共变更直推 `main`**：2026-11-23 至 2026-12-02 的 4 个提交（`f7723d6`、`9b243a6`、`87b8250`、`609815a`）直接推送到主分支，违背了小组任务书“公共层、跨模块、CI 变更至少两人评审”的约定。应对措施：从本次分支 `feature/gw-d-01-process-docs` 起严格走 PR 评审，并对上述 4 个提交补做合并后团队复核。
2. **版本 tag 滞后与文档同步缺口**：截至 2026-12-10 尚未打基线或发布 tag，且 `docs/layer-d-decision.md` 与郭威个人材料晚于代码落地才补齐。后续应在每次里程碑或发布前同步更新文档与 tag，不留到期末集中补写。

## 二、结合公共层 D 与发布工程的工程伦理分析

### 1. 权限边界、会话安全与防误操作责任

校园资源系统直接决定学生与社团对公共空间的公平使用权。公共层 D 的权限失误具有全局放大效应：
- **即时失效而非等待过期**：管理员停用账号、降权、改院系或重置密码后，如果在途 Session 仍可继续审批或操作工单，会形成越权窗口。因此 [AccountService.java](../backend/resource-app/src/main/java/cn/campus/resource/AccountService.java) 与 [Sessions.java](../backend/resource-app/src/main/java/cn/campus/resource/Sessions.java) 在事务提交后立即注销目标会话，并用用户名锁隔绝“旧密码认证与改密并发”。
- **防自我锁死与兜底治理**：系统拒绝管理员停用自己或移除自己的 `ADMIN` 角色，且强制保留至少一名启用管理员，防止单一误操作导致整个平台丧失管理能力。
- **存疑与局限**：目前登录端点 [AuthController.java](../backend/resource-app/src/main/java/cn/campus/resource/AuthController.java) 尚未设置连续失败锁定/限流，且固定四角色尚不能把“教室维护”与“统计查看”细粒度拆权；这些限制如实公开，不宣称系统已经达到生产级安全认证。

### 2. 隐私保护与数据最小化

- **凭据与密钥隔离**：密码与教室每日签到码仅存 BCrypt 摘要；包含密码的幂等指纹改用服务端密钥 HMAC，审计日志与幂等结果严禁记录明文密码或签到码；生产构建隐藏演示账号与默认密码，云端 6 个预置账号使用独立随机强口令。
- **公开仓库边界**：前期清理本地个人简历和代理工具后，固化了 [test_repository_scope.py](../tests/test_repository_scope.py) 自动阻断无关个人文件、`.local/` 和非示例 `.env` 进入 Git 索引，防止在公开发布与课程展示中意外泄露个人隐私或服务器密钥。
- **最小可见性**：座位可用性查询只返回 `restrictionTypes`（如 `M1`/`M2`/`M3`），不向普通学生泄露占用者姓名、申请用途或故障隐私细节；两个应用使用无超级权限的独立数据库账号，互相撤销对方 schema 读权限。

### 3. 可靠性、诚实状态表达与运维风险透明

- **绝不谎报状态**：在跨应用 HTTP 通信中，网络超时或响应丢失不等于远端未执行。系统在未获资源应用确认前将申请或工单标为 `PROCESSING` 并保留 `requestId`，由 `OutboxProcessor` 按版本幂等重试，避免“界面显示成功而教室实际未锁”或“界面显示已释放而学生仍约不到座位”。
- **不以内部状态冒充外部结果**：公网 HTTPS 冒烟失败时，[install-verified-release.sh](../scripts/install-verified-release.sh) 拒绝写入 `verified` 标记并跳过镜像清理，保留可回退版本；同样，站内通知记录落库不宣称短信/邮件/微信已送达。
- **资源与故障域诚实披露**：团队仅在单台 1.6 GiB RAM 云主机上完成了一套测试环境部署；文档明确指出该实测不代表可同时承载测试与生产高负载，也不将 1200 元预算写成已核实的长期规格报价。

### 4. 数据演进与不可逆变更的审慎原则

数据库结构变更具有不可逆性。回退脚本 [rollback.sh](../scripts/rollback.sh) 启动时即显式警示“仅回退应用制品，不逆向执行 Flyway 迁移，破坏性变更须先从备份恢复”。作为发布负责人，必须把“兼容扩展优先、变更前先备份、回退先审迁移兼容性”视为工程伦理底线，避免因为盲目切换旧镜像导致学生预约记录或审批审计受损。

### 5. AI 协作中的归属诚实与责任承担

AI 能够高效生成脚手架、测试和文档草稿，但**AI 不能承担工程质量责任、安全后果或课程署名**。在本项目中，所有 AI 生成代码都以真实数据库/HTTP/浏览器行为测试和受控破坏验证作为门槛；尚未完成的生产审批发布、外部通知送达、动态 RBAC 和同伴正式评审均在文档中如实留痕，不通过改写文案掩盖过程缺口。

## 三、核心代码路径与方案取舍自查导读（基于真实提交与源码整理）

> 说明：本节依据仓库真实源码与提交记录整理了郭威主责模块的关键实现机制与真实迭代取舍，用于辅助本人逐项核对代码与准备课程答辩/论文，**不替代本人通读源码后的独立确认**。

### 1. 公共层与发布核心代码核对路径

| 模块与文件 | 关键函数 / 机制 | 需重点核对的并发、权限与异常路径 |
| --- | --- | --- |
| 统一教室锁与占用查询：[ClassroomOccupancy.java](../backend/resource-app/src/main/java/cn/campus/resource/ClassroomOccupancy.java) | `lockRoom()`、`restrictionTypes()`、`occupied()`、`liveRecords()` | 所有影响可用性的写操作均先对 `classrooms` 执行 `SELECT ... FOR UPDATE` 行锁，保证 M1 预约、M2 审批占用、M3 维修限制和空间维护在同一把教室锁下串行裁决；`occupied()` 排除已过签到截止的 `PENDING` 预约，避免扫描延迟导致误占座 |
| 跨模块限制裁决：[ResourceRestrictions.java](../backend/resource-app/src/main/java/cn/campus/resource/ResourceRestrictions.java) | `restriction(type, sourceId, input)` | 先获取 `advisory("restriction:...")` 与 `lockRoom()`；若 `(source_type, source_id)` 的 `version` 与 `command_hash` 完全一致，直接幂等返回 `applied=false`（即使原操作者随后被停用，也不阻塞已提交命令的丢响应确认）；新版本再校验当前角色、教室不可变更、M2 冲突检查与 M3 多来源并存；解除时写 `released_at` 保留版本墓碑，阻止旧版本重建 |
| 账号权限与会话注销：[AccountService.java](../backend/resource-app/src/main/java/cn/campus/resource/AccountService.java)、[Sessions.java](../backend/resource-app/src/main/java/cn/campus/resource/Sessions.java) | `committed()`、`update()`、`resetPassword()`、`withAccountLock()`、`invalidate()` | 使用 64 桶用户名分段锁覆盖“登录认证 → 登记会话”与“改密/改权提交 → 注销旧会话”，避免旧密码认证跨过改密后建立有效会话；事务内重新校验操作者仍为启用 `ADMIN`，禁止停用自己、移除自己管理员角色或清除最后一个启用管理员；仅修改姓名时保留原会话，幂等重放不重复注销新会话 |
| 流程写入与 Outbox 重试：[WorkflowWrites.java](../backend/workflow-app/src/main/java/cn/campus/workflow/WorkflowWrites.java)、[OutboxProcessor.java](../backend/workflow-app/src/main/java/cn/campus/workflow/OutboxProcessor.java) | `write()`、`process()`、`finish()` | 业务状态与 `outbox` 命令意图在第一段本地事务落库；网络调用故意放在事务外，避免长事务拖死连接池；第二段事务按 `attempt_token` 与 `source_version` 条件提交终态。已知待改进边界：M2 超期自动解除在申请人失权时会返回 403 且被持续重试，且 `retry()` 使用 DB `CURRENT_TIMESTAMP` 与 `due_at` 使用注入 `Clock` 存在基准差异（已记录在 [d-gw-delivery.md](d-gw-delivery.md) 与 [d-gw-peer-review.md](d-gw-peer-review.md)） |
| 远端安装与输入隔离：[remote-install.sh](../deploy/remote-install.sh)、[install-verified-release.sh](../scripts/install-verified-release.sh) | `flock` 双锁、`timeout` 阶段限流、SSH stdin 隔离 | 使用 `release-images.lock` 与 `$project.lock` 串行保护镜像与环境；`docker compose up` 使用 `</dev/null`、`exec` 使用 `--interactive=false` 防止消耗 `bash -s` 脚本输入；仅当两个应用健康检查与 Flyway 迁移记录查询全部成功后才原子更新 `current`/`previous` |
| 公网确认与 5 套镜像清理：[smoke-release.sh](../scripts/smoke-release.sh)、[confirm-release.sh](../deploy/confirm-release.sh) | `verified` 写入与受保护镜像筛选 | 必须先通过公网 HTTPS 首页 200、资源 CSRF 令牌及流程 401 检查才写入 `verified` 并清理旧镜像；保留列表强制保护 `campus-test`/`campus-prod` 的 `current`/`previous`/`verified` 及运行/停止容器引用镜像，再按安装时间补足最近 5 套，防止回退目标被误删 |

### 2. 基于真实提交记录的典型方案权衡案例

以下 4 个案例均对应仓库内可查证的提交演进，可作为课程论文“理解并评估 AI 方案而非盲目接受”的真实素材：

1. **单台华为云服务器与双应用折中（`999398e` → `1180431`）**：初版技术方案起草后，结合 1200 元实验预算与单台云主机约束修订，没有按四个模块强拆四个独立后端服务，而是采用 `resource-app` + `workflow-app` 双应用加双 PostgreSQL schema 隔离——既保留课程要求的真实跨网络 HTTP 联动与数据库账号隔离，又避免单机 1.6 GiB 内存下多 JVM 实例 OOM。
2. **契约先行与规则先冻再编码（`9c8a349` → `d71ab27`）**：未在需求模糊时直接让 AI 生成代码，而是先在 [acceptance.md](acceptance.md) 定稿 7 条业务边界（签到窗口半开区间、维修覆盖签到截止免违约、多来源解除等）并在 [api-contract.md](api-contract.md) 锁定接口与状态码，再实施代码与 T01–T15 回归。
3. **以真实环境故障反推测试盲区（`8807b5a`、`21e6380`）**：云测试实操先后暴露了“SSH `bash -s` 下 `docker compose` 吞掉标准输入”与“公网 HTTP 缺少 `crypto.randomUUID` 导致登录前报错”两个纯单测/后端 HTTP 脚本未能覆盖的真实缺陷；修正时均未仅打补丁，而是分别固化为 [test_remote_install.py](../tests/test_remote_install.py) 与 [login-runtime.spec.ts](../frontend/e2e/login-runtime.spec.ts) 回归，并在生产构建中隐藏演示账号口令。
4. **镜像清理策略与模块边界二次演进（`f7723d6` → `9b243a6`、`609815a`）**：首次引入确认清理（`f7723d6`）只保留受保护指针镜像；复核回退缓冲需求后同日演进为保留最近 5 套已安装应用镜像（`9b243a6`）。后期 M1/M2/M3 增量合入导致核心 Service 膨胀后，通过 `609815a` 将工单流转与公共协调层显式拆分并同步更新破坏性探针，提升模块可维护性。

## 四、待郭威本人最终确认与补记项（AI 不代签）

> 以下条目属于个人实操确认或外部真实记录，须由郭威本人亲自完成或核实后补填；在本人未执行前如实保持“待确认”状态：

| 核对项 | 当前状态 | 本人完成后应补记内容 |
| --- | --- | --- |
| 通读核对上述 6 个核心代码路径 | 待本人确认 | 本人通读第三节所列文件后的确认日期与补充理解 |
| 是否有未在 Git 体现的手工修改 / 否决 AI 细节 | 待本人如实说明 | 若有线下手工改稿或对话中否决过 AI 候选方案的细节，补充具体经过；若均以“审阅方案/提约束/验收测试”方式驱动，如实写明即可，不编造 |
| 公共层 D 决策记录与全组确认 | 待确认 | 核对 [layer-d-decision.md](layer-d-decision.md) 并组织全组在 PR 或讨论中签字确认 |
| 真实同伴评审与被评审证据 | 待完成 | 在 GitHub 发布对队友代码的正式评审（见 [d-gw-peer-review.md](d-gw-peer-review.md)），并登记至少 2 名队友对本轮及前期公共层变更的复核链接 |
| 生产发布、tag 与线上回退实演 | 待完成 | 补记验收 tag 名称、生产审批发布 Actions 链接、发布前备份与实际回退验证结果 |
| 个人课程论文定稿 | 待撰写 | 基于本文事实材料与本人真实反思撰写并提交个人课程论文 |
