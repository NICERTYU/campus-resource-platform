# 运行与部署

采用Java21、Spring Boot4.1.1、PostgreSQL18.6及Node24 LTS。选型依据[Spring系统要求](https://docs.spring.io/spring-boot/system-requirements.html)、[Node官方LTS下载](https://nodejs.org/en/download/)与[PostgreSQL版本记录](https://www.postgresql.org/docs/18/release.html)。具体依赖由Maven Wrapper和前端锁文件固定。

## 本地运行

前置：Docker引擎、Java21、Node24 LTS、Python3。Mac使用 `/usr/libexec/java_home -v 21`，其他系统设置 `JAVA_HOME`。Maven由仓库Wrapper自动下载，无需安装全局Maven。

```bash
./scripts/dev.sh
```

脚本生成 `.local/dev.env` 随机凭据，启动 `campus-dev` 数据库（仅本机54329）、构建后端、显式初始化样例数据、启动8081/8082后端及5173前端。按Ctrl+C停止应用；数据库与数据卷保留，再次运行不覆盖已修改账号/教室。日志在 `.local/resource.log`、`.local/workflow.log`。确认数据库数据无需保留后才使用 `docker compose ... down -v`。

学生 `student`、`student2`，艺术学院学生 `outsider`，申请人 `applicant`，管理员 `admin`，维修员 `technician`。演示密码 `Campus123!`。学生/申请人属于CS；教室为公共图书馆、CS专属、ART专属各24座。演示初始化设置当天签到码246810，跨天需管理员重新设置。账户仅由显式初始化建立；普通启动不会造数据或重置状态。以上固定口令仅用于本地演示；云测试环境的六个预置账号已改用独立随机强口令。

## 预约邮件提醒

资源应用启动时通过 [Flyway V6](../backend/resource-app/src/main/resources/db/migration/V6__reservation_email.sql) 创建订阅、验证频率记录和投递字段。旧账号默认不订阅，旧通知不补发。无需手工改表。配置项见 [环境模板](../deploy/.env.example)。

1. 在部署环境的私有环境文件中设置 `SMTP_HOST` 和 `SMTP_FROM`，发件地址必须获邮件服务商授权。启用认证时同时设置 `SMTP_USERNAME`、`SMTP_PASSWORD`，按服务商要求使用应用授权码。禁止在 Git、截图或日志中公开这些值。使用本地开发脚本时，可在启动前设置对应环境变量。
2. 默认使用 `SMTP_SECURITY=starttls`、`SMTP_PORT=587`，强制升级 TLS。服务商使用隐式 TLS 时改为 `ssl` 和 `465`。确认服务器能访问目标端口。仅本地无认证测试允许 `local`，且主机必须为 `127.0.0.1`。容器内回环地址指向容器自身。
3. 通过现有发布流程让资源应用加载新配置。学生打开“我的预约 → 站内提醒 → 设置邮件提醒”，输入本人邮箱，获取六位验证码并选择“验证并开启”。验证码 10 分钟有效，每账号及目标邮箱每分钟最多请求一次，最多尝试 5 次。更换邮箱前选择“停用邮件并解绑”。
4. 用测试账号预约即将开始的时段，对照站内事件、邮件状态和收件箱，核对教室、座位及北京时间。预约前 15 分钟、开始后 10 分钟仍未签到、实际未签到取消时分别有邮件。已错过窗口的提醒、维修免责取消均不发送对应邮件。邮箱停用后未领取的任务会跳过，已提交的邮件无法撤回。

留空 `SMTP_HOST` 即停用发送，其他预约流程和站内提醒正常工作。邮件任务默认每 5 秒扫描，单轮最多处理 30 条。失败后分别等待 30 秒、60 秒，最多尝试 3 次，重试前重新检查投递资格。处理中断的任务在 120 秒后可重新领取。若 SMTP 已接受但本地状态尚未写回，恢复后可能再次发送。ACCEPTED 只说明服务器接受，仍应检查退信、垃圾邮箱和真实收件结果。

## Windows / WSL 2 开发

Windows 使用 Ubuntu 内的 Java21、Node24、Python3、Docker Engine 和 Compose；前后端与数据库在同一个 Linux 环境运行。Windows 的 Node、Java 安装不替代 Ubuntu 内的工具。已有 WSL Docker Engine 时无需再安装 Docker Desktop，也无需安装 Windows PostgreSQL 或全局 Maven。

安装 Ubuntu 的 `openjdk-21-jdk-headless`、`docker.io`、`docker-compose-v2`、`python3`、`curl`、`xz-utils`；Docker 服务需可用，当前用户需有访问 Docker 的权限。将用户加入 Docker 组相当于授予 Linux 管理员级能力，应由使用者明确同意。Ubuntu 启动时可由 systemd 启动 Docker，无需将 Windows 设置为自动启动整个项目。

Node 按根目录 `.node-version` 从 [Node 官方下载目录](https://nodejs.org/dist/)下载 Linux x64 压缩包，使用同版本 `SHASUMS256.txt` 验证后，解压至 `~/.local/share/campus-tools/`。启动器优先选用该目录的项目版本，也接受 PATH 中的 Node24。不同项目无需共享或覆盖系统 Node。

在 Windows PowerShell 中进入仓库根目录后运行：

```powershell
# 检查 Ubuntu 内的版本、Docker 连接和 Maven Wrapper；不启动项目。
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\windows.ps1 check
# 启动数据库、构建并初始化后端、启动前后端；Ctrl+C 停止应用，保留数据库。
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\windows.ps1 dev
```

浏览器打开 `http://localhost:5173`。命令只为本次脚本执行设置策略，不改变 Windows 的全局执行策略。发行版不是 Ubuntu 时，加 `-Distribution 发行版名称`。脚本按独立参数传递路径，支持中文和空格。凭据写入被 Git 忽略的 `.local/dev.env`，不要上传；不会连接云端数据库或自动推送代码。

启动器为本次进程补充 `127.0.0.1,localhost,::1` 代理排除项，避免 Windows 的 `127.*` 排除写法被 Linux curl 忽略而导致本地健康检查超时。仓库的 `.gitattributes` 为 Linux 脚本和前端源码固定 LF 换行，避免 Windows 检出产生解释器错误或整库格式检查失败。

开发服务器运行时，在第二个 PowerShell 中执行真实 HTTP 与数据库权限验证：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\windows.ps1 http
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\windows.ps1 database
```

停止开发服务器后运行 `windows.ps1 test` 执行 Python、后端 PostgreSQL 集成测试及前端测试/构建。`windows.ps1 browser-install` 安装 Chromium 与 Linux 浏览器依赖，安装系统依赖时可能需要 Ubuntu 管理员密码。浏览器验收按下节准备相同的 `E2E_CLOCK`，再运行 `windows.ps1 e2e`。不要在同一目录混用 Windows 和 Linux 的 `node_modules`；本启动方式使用 Linux 依赖。

VS Code 可通过已安装的 WSL 扩展选择“在 WSL 中重新打开文件夹”，再在该远程窗口安装 Java Extension Pack 和 Vue - Official。这样编辑器使用的 Java、Node 与实际运行环境一致。

## 自动验证

```bash
./scripts/test.sh
CAMPUS_BASE_URL=http://127.0.0.1:5173 PYTHONDONTWRITEBYTECODE=1 python3 -m unittest discover -s tests -p test_system_http.py -v
cd frontend
npx playwright install chromium
npm run test:e2e
```

第一条执行文档/部署边界、JUnit与真实PostgreSQL/HTTP测试、Vitest与类型检查/构建。系统HTTP用例需启动真实双应用；未配置CAMPUS_BASE_URL时明确跳过，不能将跳过记录当通过。浏览器签到要求固定的测试时钟，以覆盖窗口而不等待现实整点。

单独启动浏览器验收环境（用新的终端；先停止正常开发应用避免端口冲突）：

```bash
export E2E_CLOCK=2026-10-12T01:50:00Z
./scripts/dev.sh
```

另一个终端使用相同E2E_CLOCK运行Playwright。日期应为现实日期之后、30天之内，CI动态取未来两天。只有资源应用显式 `e2e` profile使用固定Clock；正常启动和部署使用服务端真实时间。测试创建独立教室，不依赖固定座位编号。

PostgreSQL Testcontainers使用与Compose相同的数据库版本。Docker Hub暂时不可用时可从官方镜像镜像源下载并按原标签加载；不能以H2代替数据库测试。关闭Ryuk仅用于本地下载异常时的排障，手动清理测试容器，CI默认开启资源清理。

## Compose部署与环境隔离

```bash
mkdir -p .local
cp deploy/.env.example .local/test.env
# 编辑4个随机密钥、WEB_PORT及绑定地址
docker compose --env-file .local/test.env -p campus-test -f deploy/compose.yml up -d --build --wait
./scripts/seed.sh .local/test.env campus-test
```

生产另用 `.local/prod.env`、`campus-prod` 项目与不同Web端口，设置 `COOKIE_SECURE=true`，在外层Nginx配置HTTPS、域名和受控路由。业务数据库与两个内部应用没有宿主机端口映射；仅Web入口对外。内部 `/internal/` 及actuator路径不经公共入口暴露。初始数据库脚本为资源/流程建立各自owner及schema并撤销互访，业务操作不使用超级用户。

每项目独立数据库卷、网络与随机凭据。应用内存上限640MiB/个、数据库768MiB、Web128MiB为起始配额，单环境约2.1GiB上限；还须给操作系统留余量。这些配置上限不代表已经验证的负载容量。本次云主机仅运行一套测试环境；同时常驻测试与生产仍须另行评估和实测，1200元预算没有被当作已验证报价。

`scripts/deploy.sh ENV_FILE campus-test COMMIT` 可在干净、指定提交的Linux工作目录构建并部署。`scripts/seed.sh` 是显式演示初始化，不属于每次发布的动作。首次管理员账号和签到码由运营者初始化；后续学生从登录页自行注册，管理员在“账号管理”维护账号和角色。云主机、SSH、HTTPS等配置不保存于Git。

## 注册与账号使用

学生在登录页点击“注册学生账号”，填写用户名、姓名、所属院系、密码及确认密码，注册成功后使用新账号登录。用户名3至32位英文字母、数字或下划线且必须以字母开头；密码至少8个字符，UTF-8最多72字节。注册仅获得学生权限，不直接授予管理员、维修或整室申请权限。

管理员登录后从侧栏进入“账号管理”，可搜索全部账号、新增账号、编辑角色/院系和启停状态、重置密码。编辑和改密对话框显示明确的目标账号；不能停用自己或取消自己的管理员角色。账号停用后保留历史记录，重新启用即可再次登录。改密、角色、院系或状态变化会注销该账号原有登录；仅姓名修改不注销。重置自己的密码后应使用新密码重新登录。

V3迁移保留现有用户及业务数据，增加大小写不敏感的用户名唯一索引；正常发布不会重置原有密码。新增维修账号时分配TECHNICIAN角色并保持启用，即可在派单选择器中使用。云端初始随机密码保存在部署者本地私有凭据文件中，不在网页或仓库公开。

## 2026-10-15云测试部署记录

已在Ubuntu24.04 x86_64主机完成一套测试环境部署，主机具有1.6GiB内存及2GiB swap，运行Docker29.1.3与Compose2.40.3。Web、资源应用、流程应用及PostgreSQL四个服务均为healthy，公开HTTP入口可达。六个预置账号已分别设置不同的随机强口令，旧演示口令登录已验证被拒绝。

真实云端HTTP验证已通过：个人预约及取消；整室申请审批后阻止个人预约，撤销后恢复；报修派单、进入维修后建立限制，提交完工仍保留限制，验收后解除对应来源；公共入口访问内部接口返回404。

修正后的远程安装脚本已经通过真实SSH的 `bash -s` 模式重跑：两个应用的健康检查均实际执行，部署current记录写入 `af35206`，资源和流程共4条迁移记录均为 `success=t`，迁移记录文件已保存，四个容器仍为healthy。

此主机当前仅承载一套测试环境。后续已启用受信任的公网IP HTTPS证书和HTTP跳转，配置见下节。独立域名、生产审批发布、线上回退和实际负载容量尚未验证，现有启动与业务冒烟结果不构成这些项目的验收结论。

## HTTPS入口与证书续期

云端使用宿主机Nginx终止TLS，再代理到容器Web。服务器环境文件应设置 `WEB_BIND=127.0.0.1`、`WEB_PORT=8080`、`COOKIE_SECURE=true`，应用接口及数据库仍不直接映射公网。HTTP仅保留ACME验证目录，其余请求308跳转到固定HTTPS地址。GitHub环境的 `SMOKE_URL` 同时改为HTTPS入口。

[Nginx模板](../deploy/https/nginx.conf.template)使用 `${PUBLIC_HOST}` 和 `${ACME_CERT_NAME}` 两个占位。只替换这两个变量，保留 `$request_uri` 等Nginx变量。证书私钥留在服务器，不进入仓库或发布制品。首次启用先使用仅监听80的ACME验证配置，签发后再启用包含443和证书路径的完整模板。

Let’s Encrypt已支持公网IP证书，要求短期证书profile；使用Certbot5.4及以上版本的webroot功能，见[官方IP证书说明](https://letsencrypt.org/2026/03/11/shorter-certs-certbot/)。本次客户端固定为5.8.0，安装在服务器 `/opt/certbot` 虚拟环境。签发示例（替换为运营者控制的公网IP和证书名称）：

```bash
export PUBLIC_HOST=YOUR_PUBLIC_IP
export ACME_CERT_NAME=campus-ip
/opt/certbot/bin/certbot certonly --non-interactive --agree-tos \
  --register-unsafely-without-email --preferred-profile shortlived \
  --webroot --webroot-path /var/lib/letsencrypt \
  --ip-address "$PUBLIC_HOST" --cert-name "$ACME_CERT_NAME"
envsubst '${PUBLIC_HOST} ${ACME_CERT_NAME}' < deploy/https/nginx.conf.template \
  > /etc/nginx/sites-available/campus
nginx -t
systemctl reload nginx
```

可用 `--email` 登记运营邮箱，替换不登记邮箱选项。IP证书有效期约六天，必须自动续期。将[重载hook](../deploy/https/reload-nginx.sh)安装为root所有的 `/usr/local/sbin/campus-reload-nginx`（0755），将[service](../deploy/https/campus-certbot-renew.service)及[timer](../deploy/https/campus-certbot-renew.timer)安装到 `/etc/systemd/system/`，启用 `campus-certbot-renew.timer`。定时器每六小时检查，成功续期后先验证Nginx配置再重载。用 `certbot renew --dry-run --run-deploy-hooks --no-random-sleep-on-renew` 验证续期链路；测试证书不替换现有正式证书。

部署后验证证书信任和IP匹配、HTTP跳转、HTTPS登录及Secure Cookie、内部路径404和自动续期状态。生产构建隐藏演示账号和固定密码，使用实际配置的随机口令登录。前端请求编号支持缺少 `crypto.randomUUID` 的浏览器，并保留失败重试的幂等键；浏览器回归覆盖登录、退出及错误口令反馈。

## CI与发布

[CI配置](../.github/workflows/ci.yml) 对提交/PR执行静态、业务、真实HTTP、浏览器验收，然后构建3个镜像，以Git commit命名，打包镜像及源码为制品。只有全部检查通过才可发布。

CI首次启动双应用时最多等待前端入口300秒，覆盖镜像下载、构建和初始化。`scripts/wait-health.sh HTTP_URL [TIMEOUT_SECONDS]` 默认等待60秒，超时参数为1–86400的正整数；每次连接及请求最多5秒，并限制在剩余等待时间内。就绪退出0，超时退出1，参数错误退出2。

测试自动部署：`AUTO_DEPLOY_TEST=true` 必须配置为GitHub仓库变量或组织变量，不能仅配置在environment中；`deploy-test` 的job-level `if` 在进入environment前求值，读取不到仅在该environment定义的变量。创建 `campus-test` environment，在其中设置 `SSH_HOST, SSH_USER, SSH_PORT, SSH_KEY, SSH_KNOWN_HOSTS, DEPLOY_ROOT, DEPLOY_ENV_FILE` Secrets，并将 `SMOKE_URL` 配置为该environment的变量，供HTTP冒烟步骤读取。SSH known_hosts需运维预先核对，执行器及成员的SSH来源须加入云安全组。服务器需Docker Compose、Python3、flock，实际部署文件路径必须为绝对路径，凭据文件留在服务器。本次测试主机和SSH部署配置已接入，`AUTO_DEPLOY_TEST` 仓库变量已启用，测试environment的发布分支限定为main。

远程脚本通过SSH的 `bash -s` 从标准输入执行。Compose的 `exec` 即使使用 `-T` 也可能读取标准输入，必须同时指定 `--interactive=false`；后台 `up` 使用 `</dev/null` 隔离标准输入，防止吞掉后续健康检查和版本记录语句。[远程安装回归测试](../tests/test_remote_install.py)新增4项检查，覆盖完整安装记录、`up` 不能消耗脚本输入、首次安装记录及失败时保持既有版本记录；标准输入修复及4项回归已提交为 `8807b5a`；这些本地回归已通过，真实SSH重跑结果见上节。

每次自动发布的触发提交、verify和deploy-test结论、部署HTTP冒烟结果，均以[GitHub Actions实际运行记录](https://github.com/NICERTYU/campus-resource-platform/actions/workflows/ci.yml)为准。

### 部署长时间没有输出时

测试与生产发布共用 `scripts/install-verified-release.sh`。日志明确区分SSH连接、上传、远程安装，每15秒输出当前阶段及耗时。SSH连接限制15秒、仅尝试一次，启用非交互认证、严格主机密钥检查和15秒保活（连续3次无响应则断开）；连接命令总时限30秒。只上传当前提交的两个制品，不上传目录中的其他文件。临时私钥与known_hosts为私有文件，正常结束或失败后清理，不输出秘密内容。

上传默认最多600秒；如实测带宽需要更长时间，可显式设置 `DEPLOY_UPLOAD_TIMEOUT_SECONDS`（1–3600秒），同时评估工作流安装步骤22分钟及部署任务25分钟的总时限。超时会打印具体阶段并失败，不会在上传未完成时执行安装。不要连续启动多次部署来掩盖等待。

远程安装分别记录等待锁、解压、镜像加载、容器启动、应用健康及迁移查询。锁最多等待180秒，镜像加载最多300秒，容器启动命令最多210秒；两个应用健康检查及数据库查询也有独立时限。只有健康检查和迁移查询全部成功，才更新current/previous版本记录；命令超时不等于自动回滚容器或数据库，需按实际状态检查。

排查时先看最后一个 `START` / `WAIT` 阶段：连接超时检查云安全组是否允许本次GitHub执行器来源、SSH地址端口及服务状态；上传超时检查链路带宽及服务器磁盘；镜像加载或启动超时检查服务器内存、磁盘及容器健康。不要公开私钥、环境文件或完整Compose配置，也不要为排查关闭主机密钥校验。仓库内测试覆盖真实连接拒绝、上传超时、远程安装失败、镜像加载超时和迁移失败时不记录成功。

发布只安装CI验证的镜像，不在服务器重新编译。测试任务串行，并在执行前核对main最新提交，避免旧流水线覆盖新版本。全组3个镜像一次更新，迁移自动执行；应用健康检查、Flyway历史与提交记录随发布保存。`/actuator/info` 在容器内部提供commit信息。

生产发布：创建 `campus-prod` environment，配置同名Secrets与该环境的 HTTPS `SMOKE_URL`，并在GitHub设置required reviewers。手动运行workflow并勾选production，经平台审批后安装本次已验证制品。测试与生产共用公网检查，确认首页可达、资源服务返回CSRF令牌、流程服务对未登录请求返回401，且公共入口访问 `/internal/v1/identity` 返回404。应为验收版本创建Git tag。仓库门禁设置必须通过verify后才能合并；平台设置不是本地YAML自动配置的能力。

`current` 记录通过内部健康和迁移检查的安装版本，`verified` 记录通过公网检查的版本。重复发布同一提交时保留 `previous`。不同提交发布时优先用上一已验证版本作为回退目标，尚无 `verified` 记录时使用上一个已安装版本。公网检查失败时工作流报错，保留原 `verified` 且跳过清理。

公网检查成功后，服务器自动清理此发布目录中有成功安装记录的旧应用镜像，默认保留5套，每套为同一提交的三个应用镜像。优先保留测试和生产的 `current`、`previous`、`verified` 对应版本，以及运行或停止的容器引用的版本，再按安装时间从新到旧补足5套。受保护的版本超过5套时全部保留。同时在确认成功后同步清理已淘汰版本的 `releases/<commit>` 目录、已确认及已淘汰版本在 `incoming/` 中的上传压缩包（保留非发布归档文件），并在 `$DEPLOY_ROOT/backups/` 中保留最近 10 份生产自动备份。测试和生产共用 Docker 时使用同一个部署根目录，安装、回退、清理共用镜像锁。数据库镜像与数据卷由运维流程管理。单个镜像或文件删除失败会在流水线中显示警告。

## 备份与回退

对存量 `campus-prod` 执行升级发布时，[remote-install.sh](../deploy/remote-install.sh) 会在 `docker compose up` 启动迁移前自动执行 `pg_dump -Fc`，并将私有权限（`0600`）备份写入 `$DEPLOY_ROOT/backups/campus-prod-<UTC时间>-before-<commit前12位>.dump`；若备份失败或为空，立即中止安装，不触发容器重建或迁移。全新空环境首次安装 `campus-prod` 时尚无既有数据库容器，脚本明确记录并跳过升级前备份。也可随时手工创建备份：

```bash
docker compose --env-file .local/prod.env -p campus-prod -f deploy/compose.yml exec -T db pg_dump -U campus_owner -d campus -Fc > campus-backup.dump
```

服务器保存环境的current/previous提交与迁移记录，保留旧镜像。确认schema向后兼容后执行回退（可附带第 5 参数 HTTPS `SMOKE_URL`，在双应用内部 `/actuator/health` 均通过后再执行公网冒烟并更新 `verified`）：

```bash
./scripts/rollback.sh /srv/campus /srv/campus/secrets/prod.env campus-prod PREVIOUS_COMMIT https://YOUR_PUBLIC_HOST
```

回退前脚本校验绝对路径与目标版本 `compose.yml` 存在；内部健康检查失败时不会覆盖 `current`/`previous`。回退只切换应用，不逆向执行Flyway迁移；破坏性schema修改必须先备份并另行恢复数据库，不能承诺换旧镜像就恢复数据。云测试部署和SSH安装已实际完成；生产审批发布及线上回退演示尚须在相应目标环境实际完成。

## 期末五项实演检查单（对照课程任务书第七节）

| 实演项 | 演示入口与命令 | 现场可核验输出 |
| --- | --- | --- |
| 1. 全新环境经流水线部署 | 清空或使用全新 `DEPLOY_ROOT`/独立 Compose 项目（如全新 `campus-prod` 空数据卷），通过 CI `verify` → `install-verified-release.sh` 安装 | 日志显示首次安装跳过升级前备份、Flyway 从空库执行全部迁移、`migrations-*.txt` 全部 `t`、公网 HTTPS 冒烟与 `/internal/v1/identity` 404 通过 |
| 2. 提交变更自动触发构建与测试 | 推送提交至 `main`，打开 [GitHub Actions](https://github.com/NICERTYU/campus-resource-platform/actions/workflows/ci.yml) | 自动依次跑通 Python 文档/边界、双后端真实 PostgreSQL `verify`、前端 Vitest/构建、真实 HTTP/故障恢复/数据库隔离、Playwright 浏览器与 3 镜像打包 |
| 3. 含 schema 变更的部署与数据演化 | 展示历史 Flyway 版本化迁移（资源 V1→V5、流程 V1→V7）及真实旧库升级集成测试 `versionOneDatabaseUpgradesWithoutLosingBusinessData`、`upstreamVersionFourUpgradePreservesExistingDataAndSupportsLocalEvents`、`upgradeFromV2PreservesLegacyApprovalAndDataAndReplaysCleanly` | 空库一次性重放成功、旧库业务数据逐项保留、已发布迁移校验和不变、重复迁移 0 变动 |
| 4. 生产环境审批发布与回退 | 打附注 tag（`git tag -a v1.0.0 -m "..."`），手动触发 `workflow_dispatch`（勾选 `production`）并在 `campus-prod` environment 人工审批；部署后检查 `/actuator/info` 与自动生成的 `$DEPLOY_ROOT/backups/*.dump`；再运行 `scripts/rollback.sh ... PREVIOUS_COMMIT https://...` | 审批日志可追溯、发布前自动留存 `0600` 备份、回退使用 `--pull never` 零重新编译切换旧镜像并通过双应用健康与公网冒烟检查 |
| 5. 跨模块真实网络调用与状态写回 | 在浏览器或 HTTP 验收中演示 M2 审批通过 / M3 开工维修 → `workflow-app` 经 HTTP 调用 `resource-app` `/internal/v1/restrictions/*` → M1 座位查询显示 `M2`/`M3` 来源限制；展示 `test_network_recovery.py` 断网/丢响应/重启恢复与 `mutation-probe.py` 破坏性验证 | 两侧审计日志与错误提示共享同一 `requestId`，多来源逐一解除互不误清，移除来源过滤时测试必败 |
