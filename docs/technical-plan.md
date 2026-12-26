# 校园资源服务平台 MVP 技术方案

版本：0.2；日期：2026年10月10日；状态：技术栈与单台华为云服务器约束已确定，业务及资源待确认项见第十一节。

依据：[校园资源服务平台 MVP 产品设计](product-design.md)及[课程任务书](taskbook.pdf)。本文约定首版技术路线与实现原则，用于拆分开发任务和制定验收标准；具体建表脚本、接口字段和部署配置随实现纳入版本管理。

## 一、目标与范围

首版采用 Web 应用，完成公共账号与权限、M1 座位预约、M2 整教室审批、M3 报修工单，以及三者对座位可用性的联动。学生、申请人、管理员和维修人员使用同一个前端，通过角色展示各自功能。

技术工作的优先级是业务正确性、可演示流程、自动测试和可重复部署。关键目标包括：

- 并发情况下不重复预约，个人预约和整室审批不形成冲突占用。
- 维修下架和审批占用记录来源，解除一项限制时保留其他限制。
- 权限、院系限制、时间和状态校验由服务端执行。
- 未签到预约可在应用重启后继续处理，不重复产生违约记录。
- 数据库变更、测试环境版本和发布结果可追溯到 Git commit。

首版后置但期末必须交付的功能包括：预约前 15 分钟提醒、开始后 10 分钟未签到提醒、未签到取消通知，历史复用、运营查看，动态角色权限，多级审批与超时撤销，维修超时升级与评价。为这些功能维护明确的验收标准和需求到实现、测试的追踪记录。图片附件和校园统一登录按实际需要安排，自然语言 Agent 单列附加项，不代替基础交付。

## 二、技术栈与版本策略

| 层次 | 选型 | 使用方式与理由 |
| --- | --- | --- |
| 前端 | Vue 3、TypeScript、Vite | 单页应用，按业务功能组织页面，类型检查随构建执行 |
| 界面 | Element Plus、Vue Router | 提供表单、表格、弹窗与路由；学生端布局兼顾手机浏览器 |
| 状态管理 | Pinia | 保存登录用户和少量跨页面状态，业务记录以服务端查询结果为准 |
| 后端 | Java 21、Spring Boot 4.1 稳定版本、Maven Wrapper | 同一仓库中的两个后端应用，通过真实 HTTP 协作，各自使用本地事务 |
| 认证授权 | Spring Security | 预置账号登录、会话管理、角色及记录访问校验 |
| 数据访问 | Spring JDBC | 使用参数化 SQL；显式表达冲突查询、行锁和条件更新，便于审查并发行为 |
| 数据库 | PostgreSQL 18、Flyway | 保存业务数据与约束；以版本化迁移脚本维护结构 |
| 定时处理 | Spring Scheduling | 扫描未签到预约，执行幂等取消与违约记录 |
| 后端测试 | JUnit Jupiter、Spring Boot Test、Testcontainers | 单元测试、真实 PostgreSQL 集成测试及真实 HTTP 测试 |
| 前端测试 | Vitest、Vue Test Utils、Playwright | 交互测试及三条主流程的浏览器验收 |
| 部署 | 单台华为云服务器、Docker Compose、Nginx | 容器内运行应用，隔离开发、测试与生产的配置、网络和数据 |
| 持续集成 | GitHub Actions | 仓库托管在 GitHub 时执行检查、构建和测试；其他平台使用等价流水线 |

Java 21 与上述 Spring Boot 主线兼容，依据为 [Spring Boot 系统要求](https://docs.spring.io/spring-boot/system-requirements.html)。前端项目使用 [Vue 官方基于 Vite 的搭建方式](https://vuejs.org/guide/quick-start)。数据访问使用 [Spring JDBC](https://docs.spring.io/spring-framework/reference/data-access/jdbc/core.html)，数据库迁移遵循 [Spring Boot 的 Flyway 集成说明](https://docs.spring.io/spring-boot/how-to/data-initialization.html)。

项目初始化时锁定框架补丁版本、Node.js 受支持的 LTS 版本、前端包锁文件、Maven Wrapper 和容器镜像版本。依赖采用稳定版本，Spring 相关依赖优先交由 Spring Boot 管理；Flyway 同时配置 PostgreSQL 支持依赖。本地、CI 和测试环境使用相同数据库主版本，镜像避免使用 `latest`。

## 三、总体结构与模块协作

采用前后端分离、同一仓库管理的两个后端应用：资源应用承载 M1、资源可用性和公共身份/空间数据；业务流程应用承载 M2、M3。两个应用在同一台华为云服务器的不同容器中运行，通过 HTTP 调用。各应用内部仍按业务 Module 组织，通过小而明确的 Interface 协作；SQL、锁、限制合并和状态校验保留在 Implementation 内。

每个环境使用一个 PostgreSQL 实例，资源应用与业务流程应用使用独立 schema 和数据库账号，账号只拥有所属数据的业务访问权限。共享主机和数据库实例不代表共享业务表写入权，也不代表跨应用共享事务。公共层 D 的模块组归属、备选方案对比、契约治理与故障责任定界见 [公共层 D 决策记录](layer-d-decision.md)（待全组成员签字确认）。

```mermaid
flowchart TD
    U[浏览器：学生、申请人、管理员、维修人员] -->|HTTPS| W[Nginx：前端静态文件与同源入口]
    W -->|账号与座位端点| C[资源应用：Spring Boot 容器]
    W -->|申请与工单端点| F[业务流程应用：Spring Boot 容器]
    C --> D[公共账号、权限与空间数据 Module]
    C --> M1[M1 座位预约 Module]
    F --> M2[M2 整教室审批 Module]
    F --> M3[M3 报修工单 Module]
    M1 --> R[资源可用性 Module]
    M2 -->|HTTP| R
    M3 -->|HTTP| R
    F -->|受限身份校验 Interface| D
    D --> PC[(资源 schema)]
    R --> PC
    M1 --> PC
    M2 --> PF[(业务流程 schema)]
    M3 --> PF
```

| Module | 负责的行为 | 对外 Interface 的主要能力 |
| --- | --- | --- |
| 公共层 D | 账号、角色、院系、教室、座位、开放时间、参数、签到码和操作日志 | 校验操作者资格，查询或维护空间数据 |
| M1 座位预约 | 预约生命周期、签到、历史、未签到取消和违约 | 创建或取消预约、签到、查询个人记录 |
| M2 整教室审批 | 申请、审批、驳回和撤销 | 提交申请、审批、撤销与查询进度 |
| M3 报修工单 | 上报、派单、维修、完工和验收 | 执行工单状态转换与查询工单 |
| 资源可用性 | 汇总占用来源，执行并发协议，查询和变更有效占用 | 查询可用性、建立占用或限制、按来源解除 |

资源可用性 Module 是占用与限制的统一写入入口。M1 在资源应用内调用它，M2/M3 经受限 HTTP Interface 调用它；各模块不直接修改对方的业务表，也不自行维护“教室可预约”布尔值。资源占用、冲突检查和来源限制在资源应用的一个本地事务内完成，各模块的业务状态与操作日志在所属应用的本地事务内完成。

可用性查询只反映查询时的结果，不构成预留承诺。创建预约和建立审批占用仍须在资源应用事务内重新检查。网络调用在本地事务外执行，两个应用之间不能依靠一个数据库事务实现整体回滚。

跨应用动作先在业务流程应用的本地事务内保存操作意图和待处理记录，再通过 HTTP 变更资源占用，确认结果后完成本地状态转换。审批未确认占用前显示为处理中，维修限制未确认建立前不能宣布进入维修中。请求超时不能当作远端未执行：使用来源 ID、操作版本和幂等键重试或查询结果，并由定时任务补处理未完成操作。资源应用保留来源版本及解除记录，防止撤销或验收后的旧请求重新建立限制。跨应用故障恢复测试是发布门禁。

### 期末模块分工与需求追踪

分工以期末任务书为准。下表按职责定位需求、实现和回归测试，并包含 M3 与公共层 D 拆分后的代码入口。交互规则集中在[业务决策与验收](acceptance.md)，接口字段和错误码集中在[接口契约](api-contract.md)。本节表内编号沿用已有验收编号，D 的条目按职责命名。

| 分工 | 维护范围 | 数据归属 |
| --- | --- | --- |
| M1 张子杨、程一帆 | 张子杨负责预约规则和运营数据，程一帆负责交互和浏览器验收 | `resource` 中的预约、时段占用、违约和预约通知 |
| M2 乔梦涵、杨臻 | 乔梦涵负责审批状态及迁移，杨臻负责页面、权限和验收 | `workflow` 中的教室申请、审批历史和审批期限 |
| M3 宋诺金、郭威 | 宋诺金负责工单业务，郭威负责资源联动协议、故障恢复和发布 | `workflow` 中的工单、处理期限、升级、处理历史和评价 |
| 公共层 D 郭威牵头 | 账号与空间、统一占用裁决、跨应用接口、数据库迁移和发布 | 账号、空间与限制由 `resource` 写入，待同步命令由 `workflow` 写入，发布记录由服务器保存 |

#### M1 座位预约

M1 与公共层 D 同属资源应用的 `cn.campus.resource` 包。M1 负责预约生命周期、提醒规则与运营统计。公共层 D 负责身份、空间、教室锁和跨模块限制。两者共用 `ResourceController` 和 `ResourceService`，按方法区分职责。例如 `reuse` 和 `reserve` 属于 M1，`updateRoom` 和 `updateSeat` 属于空间维护。两类写操作都要在同一教室锁下复核可用性。

| 需求与验收结果 | 当前实现入口 | 必跑回归 |
| --- | --- | --- |
| T01、T02、T10、T14。按时段和插座查询。提交时重新校验院系、整点、开放时间、30 天及单次时长上限。同一用户的有效预约互斥。同座位同一时段的并发请求只能成功一次。 | [Seats.vue](../frontend/src/pages/Seats.vue) 发出查询和预约。[ResourceService](../backend/resource-app/src/main/java/cn/campus/resource/ResourceService.java) 的 `availability`、`reserve` 裁决，`TimeRules` 提供时间规则。 | [资源集成测试](../backend/resource-app/src/test/java/cn/campus/resource/ResourceIntegrationTest.java)、[系统 HTTP 预约与审批竞争](../tests/test_system_http.py) |
| T06、T07。本人可取消有效预约。签到窗口为开始前 15 分钟至开始后 15 分钟，含起点、排除终点。超时释放座位且只记一次违约。维修覆盖截止时间时记维修取消。 | [Bookings.vue](../frontend/src/pages/Bookings.vue) 展示个人状态。[TimeoutScanner](../backend/resource-app/src/main/java/cn/campus/resource/TimeoutScanner.java) 触发扫描，资源应用事务负责状态、占用和违约。 | [时间规则测试](../backend/resource-app/src/test/java/cn/campus/resource/TimeRulesTest.java)、[浏览器三条主流程](../frontend/e2e/flows.spec.ts) |
| M1-F01。只复用本人历史预约，重新选时段，经过普通预约的全部校验。 | [ResourceService](../backend/resource-app/src/main/java/cn/campus/resource/ResourceService.java) 的 `reuse` 读取原座位并复用预约规则。[Bookings.vue](../frontend/src/pages/Bookings.vue) 处理确认和失败反馈。 | [真实浏览器复用与越权](../frontend/e2e/m1-live.spec.ts)、[资源集成测试](../backend/resource-app/src/test/java/cn/campus/resource/ResourceIntegrationTest.java) |
| M1-F02、F03。本人查看通知，管理员按教室和统计时间查看聚合数据。[通知处理](../backend/resource-app/src/main/java/cn/campus/resource/ReservationNotifications.java)统一判定计划和站内事件。两个统计接口共用开放区间与有效预约，分别计算预约占用率与签到预约时长占比。维修座位小时按启用座位合并本座与整室维修区间后求和，教室维修小时对所有工单按时间去重。学生可验证邮箱并订阅三类预约邮件。 | [ResourceController](../backend/resource-app/src/main/java/cn/campus/resource/ResourceController.java) 和 [ReservationStatistics](../backend/resource-app/src/main/java/cn/campus/resource/ReservationStatistics.java) 提供查询。[Statistics.vue](../frontend/src/pages/Statistics.vue) 展示自然日统计。 | [统计计算测试](../backend/resource-app/src/test/java/cn/campus/resource/ReservationStatisticsTest.java)、[M1 浏览器筛选与状态反馈](../frontend/e2e/m1-fixture.spec.ts) |

#### M2 整教室审批

| 需求与验收结果 | 当前实现入口 | 必跑回归 |
| --- | --- | --- |
| T22、T26。院系初审通过后系统直接检查并占用；明确时段冲突或院系注明原因时进入资源协调，协调确认仍需校验占用。退回、重提和驳回按节点权限执行。旧单级申请沿用历史流程。 | [Applications.vue](../frontend/src/pages/Applications.vue) 消费后端策略。[WorkflowService](../backend/workflow-app/src/main/java/cn/campus/workflow/WorkflowService.java) 的 `createApplication`、`applicationAction` 执行流转，[ApprovalPolicy](../backend/workflow-app/src/main/java/cn/campus/workflow/ApprovalPolicy.java) 管理审批范围。 | [多级审批集成测试](../backend/workflow-app/src/test/java/cn/campus/workflow/MultilevelApprovalIntegrationTest.java)、[真实浏览器权限与期限](../frontend/e2e/m2-live.spec.ts) |
| T23、T24、T25。审核使用确认时的版本，过期版本拒绝。截止时间后停止审核，待审和退回可直接过期，终审同步中的申请先解除对应限制再确认过期。升级保留旧单。 | [ApplicationExpiryScanner](../backend/workflow-app/src/main/java/cn/campus/workflow/ApplicationExpiryScanner.java) 扫描期限，[WorkflowService](../backend/workflow-app/src/main/java/cn/campus/workflow/WorkflowService.java) 生成补偿命令，[流程 V3](../backend/workflow-app/src/main/resources/db/migration/V3__multilevel_approval.sql) 持久化节点、期限和历史。 | [多级审批旧库、冲突与补偿测试](../backend/workflow-app/src/test/java/cn/campus/workflow/MultilevelApprovalIntegrationTest.java)、[系统 HTTP 审批与重试](../tests/test_system_http.py) |

#### M3 报修工单

| 需求与验收结果 | 当前实现入口 | 必跑回归 |
| --- | --- | --- |
| M3-03、M3-04。报修后派单，改派校验原负责人和原因。仅当前维修员可开工和完工。开工建立维修限制，完工继续保留，返修返回维修中，验收只解除本工单。 | [Repairs.vue](../frontend/src/pages/Repairs.vue) 提交流转。[RepairOrderController](../backend/workflow-app/src/main/java/cn/campus/workflow/RepairOrderController.java) 接收工单请求，[RepairOrderService](../backend/workflow-app/src/main/java/cn/campus/workflow/RepairOrderService.java) 校验权限并管理流转和历史。 | [流程集成测试](../backend/workflow-app/src/test/java/cn/campus/workflow/WorkflowIntegrationTest.java)、[真实 HTTP 多工单联动](../tests/test_system_http.py)、[浏览器维修闭环](../frontend/e2e/flows.spec.ts) |
| M3-01。上报时保存期限，默认 24 小时。超期只产生一次管理员站内升级记录。升级不改变工单状态或教室限制。 | [RepairTimeoutPolicy](../backend/workflow-app/src/main/java/cn/campus/workflow/RepairTimeoutPolicy.java)、[RepairEscalationService](../backend/workflow-app/src/main/java/cn/campus/workflow/RepairEscalationService.java) 和 [RepairTimeoutScanner](../backend/workflow-app/src/main/java/cn/campus/workflow/RepairTimeoutScanner.java) 分别负责期限、升级和扫描。 | [流程集成测试](../backend/workflow-app/src/test/java/cn/campus/workflow/WorkflowIntegrationTest.java)、[真实进程重启恢复](../tests/test_network_recovery.py) |
| M3-02。仅报修人能评价已验收工单，每单一次。仅报修人和管理员能查看评价。 | [RepairReviewService](../backend/workflow-app/src/main/java/cn/campus/workflow/RepairReviewService.java) 执行授权和写入，[流程 V7](../backend/workflow-app/src/main/resources/db/migration/V7__repair_reviews.sql) 保存评价并保证唯一。 | [评价权限与并发测试](../backend/workflow-app/src/test/java/cn/campus/workflow/WorkflowIntegrationTest.java)、[评价页面测试](../frontend/src/tests/repairs-review.test.ts) |

#### 公共层 D 与发布工程

| 需求与验收结果 | 当前实现入口 | 必跑回归 |
| --- | --- | --- |
| T08、T16 至 T21。登录、CSRF、院系、角色以服务端为准。停用账号或改权限后旧会话失效。教室与座位维护保护现有有效占用。 | [AuthController](../backend/resource-app/src/main/java/cn/campus/resource/AuthController.java)、[AccountService](../backend/resource-app/src/main/java/cn/campus/resource/AccountService.java)、[Sessions](../backend/resource-app/src/main/java/cn/campus/resource/Sessions.java) 和 [ResourceController](../backend/resource-app/src/main/java/cn/campus/resource/ResourceController.java) 下的管理路由。 | [账号集成测试](../backend/resource-app/src/test/java/cn/campus/resource/AccountIntegrationTest.java)、[数据库账号隔离](../tests/test_database_boundary.py) |
| T02、T04、T05、T09、T15、M3-04。资源应用统一裁决冲突。流程应用保存待执行命令并重试。重复或过期命令不重复修改已确认的占用。 | [ResourceClient](../backend/workflow-app/src/main/java/cn/campus/workflow/ResourceClient.java) 调用 [InternalController](../backend/resource-app/src/main/java/cn/campus/resource/InternalController.java)。[ResourceRestrictions](../backend/resource-app/src/main/java/cn/campus/resource/ResourceRestrictions.java) 按来源和版本变更限制，[ClassroomOccupancy](../backend/resource-app/src/main/java/cn/campus/resource/ClassroomOccupancy.java) 为限制写入、预约和空间维护提供同一教室锁。 | [真实 503、响应丢失、停用操作者及重启](../tests/test_network_recovery.py)、[同源版本和多来源隔离](../backend/resource-app/src/test/java/cn/campus/resource/ResourceIntegrationTest.java) |
| T11、T25。空库可初始化，旧库升级保留数据，迁移记录与发布版本可追溯。 | [资源迁移](../backend/resource-app/src/main/resources/db/migration/)、[流程迁移](../backend/workflow-app/src/main/resources/db/migration/)。两应用使用各自的数据库账号。 | [旧库预约与通知保留](../backend/resource-app/src/test/java/cn/campus/resource/ResourceIntegrationTest.java)、[旧库申请保留](../backend/workflow-app/src/test/java/cn/campus/workflow/MultilevelApprovalIntegrationTest.java) |
| 发布与回退。CI 验证后安装同一提交的制品。重复部署保留回退版本。公网检查成功后确认发布并保留 5 套应用镜像，保护当前、回退和容器引用版本。 | [CI](../.github/workflows/ci.yml)、[安装](../deploy/remote-install.sh)、[公网检查](../scripts/smoke-release.sh)、[版本确认和清理](../deploy/confirm-release.sh)、[回退](../scripts/rollback.sh)。 | [安装、重复部署与清理](../tests/test_remote_install.py)、[传输和公网失败](../tests/test_release_transport.py)、[云测试发布记录](https://github.com/NICERTYU/campus-resource-platform/actions/runs/45142345040)。生产审批和实际回退仍按[部署文档](deployment.md)实演。 |

#### 维护时的职责与事务

| 变更类型 | 由谁作最终决定 | 改动后必须同时检查 |
| --- | --- | --- |
| 审批或工单状态、节点权限 | M2/M3 各自的流程逻辑。前端负责显示服务端结果。 | 合法流转、越权、并发操作、旧记录兼容。涉及资源限制时补测另一应用状态。 |
| 座位是否可预约、整室何时恢复 | 资源应用在教室锁保护下汇总预约、整室占用和维修来源。 | M1 与 M2 并发争抢、维修覆盖签到截止、两张工单只解除一张。 |
| 远程确认、重试与补偿 | 流程应用保存命令意图，资源应用确认该来源的版本和状态。 | 两边最终状态、限制条数、同一请求编号、响应丢失后的恢复。 |

典型的 M3 开工由三次提交组成。流程应用锁定工单并保存 `PROCESSING` 与待执行命令。资源应用收到 HTTP 命令后在本地事务中建立该工单的限制。流程应用确认返回的版本和状态后写入 `IN_PROGRESS`。响应丢失时以原版本重试。已经提交的相同命令只确认结果，新的变更按当前权限校验。这样可以分别从工单、命令和资源限制定位失败阶段。

#### M3 与 D 的实现职责

| 模块 | 负责的逻辑与调用约定 |
| --- | --- |
| [RepairOrderService](../backend/workflow-app/src/main/java/cn/campus/workflow/RepairOrderService.java) | 决定上报、派单、改派、开工、完工、返修和验收是否合法。维修超时升级和评价分别维护在各自已有模块。 |
| [WorkflowWrites](../backend/workflow-app/src/main/java/cn/campus/workflow/WorkflowWrites.java) | M2、M3 共用的写入。以操作者、动作和请求键锁定请求，将状态修改、审计、待同步命令与幂等记录一并提交。提交后才调用 Outbox 处理器，并保存原响应供重放。 |
| [RestrictionCommands](../backend/workflow-app/src/main/java/cn/campus/workflow/RestrictionCommands.java) | 调用方先锁定业务记录，并在同一事务内标记处理中、增加来源版本和写入待同步命令。HTTP 调用由 [OutboxProcessor](../backend/workflow-app/src/main/java/cn/campus/workflow/OutboxProcessor.java) 发出。 |
| [ClassroomOccupancy](../backend/resource-app/src/main/java/cn/campus/resource/ClassroomOccupancy.java) | 负责教室行锁与占用查询。预约和限制变更须在各自事务内持有同一把教室锁。 |
| [ResourceRestrictions](../backend/resource-app/src/main/java/cn/campus/resource/ResourceRestrictions.java) | 校验来源、版本、操作者和冲突，在资源应用事务内建立或解除对应限制。签到截止清理由预约模块在持锁事务内处理。 |
| [ResourceWrites](../backend/resource-app/src/main/java/cn/campus/resource/ResourceWrites.java) | 管理资源应用请求指纹、幂等锁和审计写入。工单和审批的业务状态仍由流程应用维护。 |

互相依赖的规则留在原事务内。维护 M3 流转从工单模块入手，维护重放与响应从公共写入入手，维护整室限制从资源应用入手。改动共享协议时核对 HTTP 状态及字段、幂等键兼容、预约与限制的并发互斥，以及断网后的恢复。

### HTTP 联动验收的技术基线

任务书第 5 页已经明确要求实际演示模块 A 经网络调用模块 B；这一点不再是待确认事项。首版使用两个独立后端容器和真实 PostgreSQL 验证两条链：

1. M2 审批经 HTTP 请求资源应用建立教室占用，随后通过 M1 查询与预约端点验证对应时段不可预约；撤销时经 HTTP 解除对应来源。
2. M3 进入维修经 HTTP 请求资源应用建立维修限制，通过 M1 验证指定座位或整室下架；验收时经 HTTP 解除对应来源。

两个容器通过 Compose 网络及服务名通信，依据 [Docker Compose 网络说明](https://docs.docker.com/compose/how-tos/networking/)。据任务书对网络调用的表述判断，这种真实 HTTP 通信不要求不同物理服务器。验收记录调用双方的请求标识、结果和状态写回，并验证资源应用停止或响应丢失时的失败与恢复；不使用 mock 或两个前端请求替代模块间调用。

## 四、数据与时间约定

### 主要数据对象

| 对象 | 主要内容与约束 |
| --- | --- |
| 用户、角色、用户角色 | 用户所属院系、启停状态、密码摘要；一个用户可有多个角色 |
| 教室、座位、开放时间 | 教室院系访问规则、开放时段、座位编号和插座标记；编号在所属教室内唯一 |
| 座位预约 | 用户、座位、起止时间、状态、签到时间、取消原因和签到截止时间 |
| 有效座位时段占用 | 按一小时记录 M1 当前有效占用；`座位 ID + 时段开始时间` 唯一，关联预约 |
| 整教室申请 | 申请人、教室、时段、用途、状态、审批人及审批意见 |
| 报修工单 | 上报人、教室、故障内容、分派人员、状态与状态转换时间 |
| 教室限制 | 来源类型、来源记录 ID、教室、有效起止时间、解除时间；M2/M3 各自保存独立来源 |
| 违约记录 | 关联预约、原因、产生时间；同一预约同类违约只保存一次 |
| 每日教室签到码 | 教室、校园日期、码的摘要；同一教室同一天唯一 |
| 写请求结果 | 操作者、动作、请求键、请求摘要和结果；幂等键组合唯一，与成功业务变更一起保存 |
| 操作日志、系统参数 | 操作者、动作、对象、结果、请求标识；单次预约时长等配置 |

业务表保留历史。取消预约时释放有效时段占用，撤销申请或验收工单时标记该来源限制已解除，不删除原始申请、工单和操作记录。

M2 限制覆盖申请的实际时间区间，M3 维修限制从进入维修中开始，结束时间在验收前保持开放。工单、发件箱和限制均记录可空的 seat_id，空值代表整室。单座维修不影响相邻座位的预约、签到或违约判断。一个教室可同时具有多个维修限制。每个来源只能建立一条对应的有效限制，重复操作不能重复建立或解除其他来源。

### 时间与可用性

- 统一使用校园时区 `Asia/Shanghai` 解释开放时间和每日签到码；业务时间以服务端为准。
- 预约与占用采用半开区间 `[开始时间, 结束时间)`，相邻时段不冲突。数据库业务时间使用带时区时间类型，HTTP 时间使用带偏移的 ISO 8601 表达。
- M1 保持产品规定的整点小时粒度，单次最多 4 小时作为默认系统参数。M2 的时段精度需确认；冲突检查按真实区间执行，不能通过截断时间忽略冲突。
- 座位可用需要同时满足开放时间、院系资格、座位启用、无有效 M1 占用、无相交 M2 限制、无相交 M3 限制。
- 可用性结果可返回权限范围内的限制类型和时段；其他用户的身份、预约用途和故障详情不随搜索结果暴露。
- 停用或调整空间数据时，有效关联预约或申请需要先处理。MVP 默认阻止会使既有有效记录失效的配置修改，并保留历史引用；具体维护权限由服务端控制。

## 五、并发控制与业务状态

### 统一事务协议

资源应用内所有影响占用或状态合法性的写操作，包括来自 M2/M3 的 HTTP 命令，遵守相同协议：

1. 开始 `READ COMMITTED` 隔离级别的数据库事务，获取目标教室的行锁；涉及多间教室时按教室 ID 升序加锁。
2. 在取得锁后通过新的 SQL 查询重新读取业务状态、限制和必要的当前权限数据，处理该教室已逾期但尚未释放的未签到预约；不复用等待锁之前的查询结果。
3. 使用资源可用性 Module 检查时间、开放规则与全部相关占用来源，判断该动作是否允许。
4. 原子更新资源应用所属的预约、时段占用或来源限制，并写入成功操作日志；任一步失败则回滚本地变更。
5. 提交后返回结果。状态或占用冲突使用稳定业务错误码，不能向用户暴露 SQL 异常。

这一协议覆盖预约创建、取消、签到、未签到取消、审批占用建立与解除、维修限制建立与解除，以及会改变资源规则的基础数据维护。M2/M3 的申请或工单状态转换遵守第三节的跨应用协议。查询不持有长事务；短时写事务中不执行网络调用。PostgreSQL 行锁行为依据 [官方锁机制说明](https://www.postgresql.org/docs/current/explicit-locking.html)。若改用保留较早快照的隔离级别，需要重新验证整个冲突协议，不能只调整配置。失败与被拒绝请求写诊断日志，不写成已经成功的业务操作记录。

M1 的唯一约束用于兜底同座位同小时的重复预约；它不能单独防止 M1 与 M2 冲突。预约与审批占用建立的互斥由资源应用内共同的教室锁、锁后重新检查和同一事务保证，申请状态仍按跨应用协议完成。首版接受同一教室写操作串行化的取舍，后续只有在测量到瓶颈后再细化锁粒度。

### 主要状态与联动

| 业务 | 状态转换 | 同步资源变化 |
| --- | --- | --- |
| 座位预约 | 待签到 → 已签到；待签到 → 用户取消或未签到取消；有效预约 → 已结束 | 创建时建立时段占用，取消时释放该预约占用；到期后不影响后续时段 |
| 整教室申请 | 待审批 → 已通过或已驳回；待审批/已通过 → 已撤销 | 仅审批通过建立 M2 限制；撤销只解除对应申请限制 |
| 报修工单 | 待派单 → 已派单 → 维修中 → 待验收 → 已验收 | 进入维修中建立 M3 限制，待验收仍保留，验收通过才解除 |

状态名称是实现命名约定。撤销与取消的允许时间范围、验收驳回后的工单去向，按第十一节补充验收标准后实现。接口拒绝跳过必要步骤，维修人员只处理分派给自己的工单。

审批通过前检查个人预约和有效教室限制；首版拟拒绝同一教室与已批准申请相交的新审批，并在第十一节确认后纳入验收标准。维修中能否批准未来申请仍须确认，首版建议维修限制解除前拒绝审批通过。维修启动对已存在预约或申请的处置不作隐式取消，需先确认业务规则。

释放一项限制后重新判断其余来源。两张工单中只验收一张、维修结束但仍有整室占用、撤销整室申请但仍在维修等场景，都不能把座位直接标为可预约。

## 六、登录、权限与 HTTP 约定

首版使用预置账号和服务端 Session 登录。浏览器经 Nginx 同源访问前端与后端，使用 `HttpOnly`、生产环境 `Secure` 和适当 `SameSite` 设置的会话 Cookie，写请求携带 CSRF Token。CSRF 保留 Spring Security 的保护机制，依据 [官方 CSRF 说明](https://docs.spring.io/spring-security/reference/servlet/exploits/csrf.html)。

资源应用维护登录会话，首版可保存在进程内；该应用重启后用户重新登录。业务流程应用通过 D 提供的受限身份校验 Interface 验证会话，不直接读取资源数据库。内部 HTTP 使用单独的模块身份凭据，用户上下文由 D 校验，不能用客户端自报的用户 ID 替代鉴权；业务流程应用仍检查审批权限、记录归属和工单分派关系。密码使用 Spring Security 的自适应哈希，不保存明文。每日教室码同时校验当前用户、预约、日期和签到窗口，并限制连续错误尝试。

浏览器向业务流程应用发起写请求时，D 的身份校验还须验证与该登录会话绑定的 CSRF Token；不能假设两个应用各自默认的 Session/CSRF 配置会自动共享校验结果。内部模块命令使用独立凭据授权并限制可执行动作，模块凭据不替代浏览器请求的 CSRF 验证。

权限分为操作资格和记录访问两层：固定角色决定能否审批、派单和验收，用户 ID、院系、工单分派关系决定能否访问或修改具体记录。操作者身份从登录上下文取得，不能信任请求提交的用户 ID。前端菜单隐藏只改善体验，不替代服务端校验。

HTTP 统一使用 `/api/v1` 前缀，首版采用普通 REST 端点：

| 能力 | 端点示例 |
| --- | --- |
| 登录、退出、当前用户 | `POST /auth/login`、`POST /auth/logout`、`GET /auth/me` |
| 搜索座位 | `GET /seats/availability` |
| 个人预约 | `POST /reservations`、`GET /reservations/mine`、`POST /reservations/{id}/cancel`、`POST /reservations/{id}/check-in` |
| 教室申请与审批 | `POST /classroom-applications`、`GET /classroom-applications`、`POST /classroom-applications/{id}/approve`、`/reject`、`/withdraw` |
| 报修与工单动作 | `POST /repair-orders`、`GET /repair-orders`、`POST /repair-orders/{id}/assign`、`/start`、`/complete`、`/accept` |
| 基础维护 | 教室、座位、开放时间和系统参数的受限管理端点 |

上述路径均位于 `/api/v1` 下，动作路径的简写沿用同一记录前缀。请求与响应使用独立 DTO，统一参数校验、分页和错误结构。未登录、无权限、输入非法和业务冲突分别使用 401、403、400 和 409；错误返回业务码、简短说明和请求标识。

写请求可携带客户端请求键，服务端按操作者、动作和请求键记录结果，同键不同参数拒绝执行。状态转换使用条件更新，重复请求、超时重试和重复定时任务不能重复产生占用或违约。实际字段和幂等保存周期在接口说明中落实。

## 七、未签到任务与故障恢复

使用 [Spring 内置调度](https://docs.spring.io/spring-framework/reference/integration/scheduling.html)，默认每 30 秒分批检查到达签到截止时间且仍为待签到的预约。任务在启动后补扫到期记录，数据库中的截止时间是恢复依据。

每条预约在独立事务内执行取消、释放占用、登记违约和写操作日志；遵守教室锁协议，取得锁后再次核对状态。首版建议签到采用右端开区间，即当前时间小于截止时间才接受签到，到达截止时间即可超时取消；这一边界规则在第十一节确认后定稿。任务与签到并发时只有符合最终窗口及状态的动作成功，任务不能取消已经有效签到的预约。

可用性查询按同一截止规则排除已逾期未签到预约；后续写操作在锁内补处理相应记录，再判断占用。因此任务暂时停机或扫描延迟不会长期误占座位。该逻辑通过同一个资源 Interface 复用，不能在多个模块中各写一套超时判断。

任务扫描的业务落库延迟目标为一个扫描周期加处理耗时，不能宣称每条记录恰在第 15 分钟的同一瞬间完成写入。重复执行通过预约条件更新和违约唯一约束保证幂等；单条失败记录原因并留待下一次重试，不中断整个批次。

首版不依赖 Redis 延迟队列或消息中间件。M1 在本地事务中记录站内事件。已验证订阅的站内事件同时保存邮件任务，沿用预约与类型的唯一约束。仅站内事件对应行有投递状态，计划行不会再次投递。

[邮箱设置](../backend/resource-app/src/main/java/cn/campus/resource/ReservationEmailController.java) 校验登录账号、学生身份和验证码。[投递任务](../backend/resource-app/src/main/java/cn/campus/resource/ReservationEmailDispatcher.java) 用单条 SQL 领取到期任务，提交后复核当前绑定、账号和预约状态，再经 [SMTP 客户端](../backend/resource-app/src/main/java/cn/campus/resource/ReservationMailer.java) 发送。邮件等待不占用预约事务，调度线程池为超时扫描保留并行执行能力。具体配置及重试边界见[运行与部署](deployment.md#预约邮件提醒)。微信推送未接入。

## 八、测试与验收

测试随功能提交；修复缺陷时补充能复现该缺陷的测试。业务测试通过模块 Interface 或真实 HTTP 入口观察结果，避免只验证内部方法调用次数。

| 层次 | 重点 |
| --- | --- |
| 单元测试 | 时间区间、权限判定、允许的状态转换、截止时间和限制合并；使用可注入 Clock 控制时间 |
| 数据库集成测试 | Testcontainers 启动真实 PostgreSQL，应用 Flyway 迁移，验证唯一约束、锁、事务回滚与幂等 |
| HTTP 集成测试 | 启动后端并发送真实请求，验证 Session、CSRF、权限、错误返回及跨模块行为 |
| 前端测试 | 表单校验、错误提示、角色导航和关键交互 |
| 浏览器验收 | Playwright 完成预约签到、申请审批、维修验收三条主流程 |
| 工程验证 | 文档链接、迁移新建库与升级、初始化重复执行、构建、部署后健康检查和流程冒烟 |

最低业务验收集合如下，实现时将每条转为自动测试并记录结果。涉及待确认项的用例，在业务规则定稿后确定期望结果：

| 编号 | 必须验证的结果 |
| --- | --- |
| T01 | 两个用户同时预约同座位同小时，只有一个成功；相邻时段可以分别预约 |
| T02 | M1 创建与 M2 审批并发时，不出现相交个人预约与整室占用同时有效 |
| T03 | M2 通过后阻止对应时段的个人预约，驳回不占用，撤销只解除自身限制 |
| T04 | M3 进入维修中后对应座位或整室下架，提交完工仍下架，验收后只解除对应工单限制 |
| T05 | 两个维修来源逐一解除、维修与审批来源组合解除时，可用性始终正确 |
| T06 | 未签到自动取消并释放全部预约时段，重复扫描只产生一条违约 |
| T07 | 签到与超时任务并发、应用重启补扫、任务失败重试符合截止规则且不误取消 |
| T08 | 院系越权、操作他人预约、非管理员审批、维修人员操作未分派工单均被拒绝 |
| T09 | 模块本地写入中制造失败，所属状态、占用或限制、违约及日志一起回滚；跨应用失败按第三节恢复 |
| T10 | 开放时间、时长参数、整点粒度、每日教室码和签到窗口校验正确 |
| T11 | 初始化脚本重复执行不重复造数据；全新数据库和已有版本数据库迁移均通过 |
| T12 | 三条浏览器流程及第三节所述真实 HTTP 联动链通过 |
| T13 | 重复写请求不重复建记录；按确认后的整室冲突规则测试，首版拟拒绝相交重复批准 |
| T14 | 维修与预约创建并发时，新请求遵守限制；既有记录按确认后的处置规则处理 |
| T15 | 模块间超时、远端已执行但响应丢失、应用重启、重复及乱序请求下，资源与业务状态可恢复且不重复或错误重建限制 |

并发测试使用同步屏障协调请求开始时机，核对数据库最终状态，不靠固定休眠推测结果。PostgreSQL 专有行为使用 [Testcontainers PostgreSQL 模块](https://java.testcontainers.org/modules/databases/postgres/) 验证，不用内存数据库替代。按任务书要求，对关键规则执行受控破坏验证：临时移除冲突判断或来源解除条件，观察对应测试失败，随后恢复实现并确认测试通过。修订第十一节的业务决策后，同步扩充对应验收用例。

## 九、部署、流水线与可追溯性

### 单台华为云服务器与预算

已确认团队自行使用一台华为云服务器，实验预算为 1200 元。按人民币记录预算上限；已发生费用、预算覆盖租期、CPU、内存、磁盘和操作系统尚未提供，不将预算额视为某个规格已核实的报价。

建议使用受支持的 Linux 系统和 Docker Compose。预算优先覆盖服务器租期、磁盘、公网带宽及备份；数据库使用 PostgreSQL 容器，构建和重型测试优先放在团队电脑或外部 CI 执行器。额外云组件按实际需要及剩余预算评估。费用按实际区域、规格和时长在 [华为云定价页面](https://www.huaweicloud.com/pricing/index) 核实，并包含 [实例、云硬盘、公网 IP 和带宽等计费项](https://support.huaweicloud.com/price-ecs/ecs_billing_3000.html)。

### 环境隔离与资源安排

开发、测试、生产分别使用 `campus-dev`、`campus-test`、`campus-prod` Compose 项目；每个项目拥有独立网络、数据库实例、schema、账号、数据卷、配置和访问入口。统一入口 Nginx 可按子域名或受控端口转发，不能让测试迁移修改生产数据库。

测试和生产按服务器容量常驻，云端共享开发环境按需启动；各成员的独立编码和单元测试优先在个人电脑完成。给 JVM、数据库和容器设置内存上限，保留宿主机余量，再通过实际运行确认容量。如果现有规格不能承载测试与生产同时运行，先评估预算内升级并调整常驻开发负载，不能仅靠更改环境名字宣称资源足够。不同环境共享同一宿主机的资源和故障范围，这一取舍记录在课程风险说明中。

华为云安全组公开 Web 入口，通常为 80/443；SSH 仅允许可信开发者及部署执行器来源。数据库与内部模块端口仅在所属环境的容器网络内通信，不绑定到公网。具体规则依据 [华为云安全组配置说明](https://support.huaweicloud.com/intl/zh-cn/usermanual-ecs/zh-cn_topic_0140323152.html)；实际部署同时检查主机防火墙和容器端口映射。

### 流水线、数据与发布

Compose 组织前端入口、两个后端应用和 PostgreSQL。数据库使用持久化卷；演示账号和样例教室由显式初始化命令生成，该命令可以重复执行，不在每次启动时重置数据。迁移按 schema 所属应用管理，由流水线协调执行。

配置区分开发、测试和生产环境。数据库凭据、会话密钥配置及部署凭据由环境或平台 Secret 管理，不提交到仓库。应用提供健康检查和构建版本信息，日志携带请求标识；操作日志避免记录密码、会话标识和签到码明文。

提交与合并请求触发流水线：文档检查 → 前后端静态检查与单元测试 → PostgreSQL/HTTP 集成测试 → 构建镜像 → 浏览器验收 → 发布制品。仅受信任的主分支提交，在全部检查通过后自动部署测试环境，再执行健康检查和流程冒烟。发布任务按环境串行执行，并防止较旧流水线覆盖较新版本。

制品按 Git commit 标识，部署记录保存提交、迁移版本和验证结果。部署失败停止推进并保留日志；应用回退使用上一版本制品。数据库迁移采用兼容扩展优先，不能假定切换旧镜像就能撤销数据库结构变更；破坏性迁移需先备份并准备专门恢复步骤。

测试发布一次更新本组全部模块，并协调迁移与部署窗口；生产经人工审批发布同一套已验证制品。每次发布保存 Git tag、commit、各模块镜像版本和迁移结果，保留上一套制品及数据备份。生产发布、回退、从全新环境部署和 schema 演进是期末必须实际演示的内容，可以分阶段实现，不能当作可选功能。

仓库平台与云主机运行平台分别选择，使用华为云服务器不意味着必须使用某一种代码托管或 CI 产品。明确分支策略和合并请求评审，配置测试通过才可合并的门禁；跨模块、公共层和 schema 变更经组内评审。AI 生成变更按课程要求完成人工验收，代码冲突由成员处理。域名、HTTPS 证书、CI 连接方式、镜像仓库及所需网络可达性在部署实施时确定。

## 十、目录安排与开发顺序

当前文档在 `docs/`；下列应用目录是后续代码初始化时采用的结构，本文不表示这些目录已经实现：

```text
SoftwareProject/
├── AGENTS.md                  # 项目开发规则
├── docs/                      # 产品、技术、接口、验收与部署文档
├── frontend/                  # Vue 应用与前端测试
├── backend/                   # Maven 多模块工程
│   ├── resource-app/           # M1、资源可用性、公共身份和空间数据
│   └── workflow-app/           # M2/M3；每个应用维护自己的迁移及测试
├── deploy/                    # Compose、Nginx 和部署配置
├── tests/                     # 文档检查与跨系统验收脚本
└── .github/workflows/          # 使用 GitHub 时的流水线
```

| 阶段 | 工作与可验证结果 |
| --- | --- |
| 0. 明确规则与搭建基础 | 确认第十一节；初始化应用、账号角色、数据库迁移、样例数据、健康检查与 CI；前端通过 HTTP 调通后端 |
| 1. M1 主流程 | 搜索、预约、取消、签到、历史和未签到处理；并发预约及权限测试通过 |
| 2. M2/M3 简版 | 固定资源 Interface 与 HTTP 契约后并行开发申请审批、工单流转；各自状态及角色测试通过 |
| 3. 跨模块联动 | 完成两个应用之间的真实 HTTP、占用与维修限制、多来源解除、并发竞争及失败恢复验收 |
| 4. 可部署演示 | 自动部署测试环境，三条浏览器流程通过，提交版本与迁移版本可查询 |
| 5. 期末完整交付 | 补齐第一节列明的期末必交功能与验收；实际演示全新环境部署、schema 演进、生产审批发布和回退；提交分工、决策、AI 协作及工程伦理过程记录 |

每次功能或文档变更都更新相应测试或检查，通过后创建对应 Git commit。需求、Interface 约定和实现一起追踪，不能只在演示前补测试。

## 十一、编码前确认事项

业务状态与演示数据已在2026年10月10日实现会话中确认，定稿见[业务决策与验收](acceptance.md)。下表保留原讨论清单；服务器与预算及实际团队分工仍需实际部署/团队协作时补充，其他业务事项以验收文档为准。

| 事项 | 需要确定的内容 |
| --- | --- |
| 服务器与预算细节 | CPU、内存、磁盘、系统、区域、已发生费用和需覆盖租期；据此确定各环境资源配额与容量验证 |
| 公共层与团队分工 | 确定 D 的承担组、职责、契约治理与故障责任，并形成组内一致的书面决策（草稿已整理至 [公共层 D 决策记录](layer-d-decision.md)，待全组确认） |
| 维修对既有记录的处置 | 已有个人预约、已签到预约及已批准教室申请如何处理；是否取消、保留及通知，是否计违约 |
| 取消与撤销截止时间 | 个人预约可取消的时间、签到后是否可取消、已批准教室申请何时仍允许撤销 |
| 签到窗口 | 允许提前多久签到、截止时刻是否可签到；与开始 15 分钟后取消规则使用同一时间定义 |
| 整室申请资格与时间 | 哪些角色或用户可申请、M2 的时段精度；建议拒绝相交已批准申请，确认维修中对未来申请的审批规则 |
| 工单异常流转 | 验收不通过如何回到维修、已派单能否改派、误报是否允许关闭；维修限制随之如何保留 |
| 用户预约限制 | 同一用户是否可在相交时段预约多个座位，以及是否限制预约提前天数 |
| 演示与测试数据 | 院系、开放时段、默认参数、账号角色和教室规模；数据可重复初始化 |

决策确定后优先更新 [产品设计](product-design.md) 和验收标准，再同步本方案与测试。后续的接口字段、索引、配置和部署操作说明继续保存在 `docs/` 并登记到 [文档索引](README.md)。
