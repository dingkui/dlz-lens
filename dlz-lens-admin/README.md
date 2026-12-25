# Lens Admin

独立 Java 17 Spring Boot 服务：接收 Agent 上报的事实，持久化并构建内存索引、故事编译/比较/验收、调查工作区、控制台页面/REST、WebSocket 与 MCP 工具。

Admin 只接收与分析，不加载业务采集插件；查询视图（`SqlRecord`/`RuntimeEvent`）由 Admin 从协议事实派生。部署与配置见[部署指南](../deploy/README.md)、[配置参考](../docs/06-参考手册/配置参考.md)及[通信协议](../docs/06-参考手册/通信协议.md)。

## 设计目标

1. **事实与派生分离**：客户端只上报脱敏后的原始事实；N+1、慢 SQL、故事、比较、验收、业务目录都在 Admin 基于事实计算，规则可演进、可重算。
2. **未知不能解释为零**：缺失事件、异步未完成、丢弃与截断通过完整性/计数标记表达；不完整故事不能成为基线，不能产出验收 PASS。
3. **先持久后确认**：数据接收以明细库事务提交为确认前提，索引与故事投影异步进行；重启后未完成任务可继续。
4. **有界与保守隐私**：内存索引、故事目录、保存证据、MCP 输出都有容量/长度上限；默认不导出绝对路径或可执行 SQL；未认证默认失败关闭。
5. **确定性身份**：Story Type 基于精确指纹与规范化 token，故意不做模糊匹配；相似度只用于建议谱系。

## 包结构与职责

| 包 | 职责 | 关键类 |
| --- | --- | --- |
| `ingestion` | 上报入口、有界解码管线、持久确认与投影 | `EventIngestionController`、`FastIngestion`、`EventIngestionService`、`PackedBatch`、`AdminEventProcessor` |
| `persistence` | 文档存储、双库 SQLite 明细/元数据与目录仓储 | `EvidenceDatabase`、`EvidencePersistence`、`SplitJournal`、`LensStorePair`、`CatalogRepository` |
| `storage` | 内存环形缓冲、Trace 聚合、风险检测 | `InMemoryStorage`、`RunCleanup` |
| `analysis` | 归一化、故事编译、目录、Diff、验收、业务路由 | `DefaultEventNormalizer`、`StoryCompiler`、`StoryCatalog`、`StoryEngine`、`StoryDiffService`、`StoryAcceptanceService`、`BusinessRouteService` |
| `workspace` | 业务目录、调查对比、保存证据、请求检索、SQL 导出 | `BusinessCatalog`、`InvestigationService`、`SavedStoryStore`、`TraceSearchService`、`CaseSql` |
| `security` | 访问控制、安全过滤、默认凭据检测、脱敏 | `ConsoleAccessControl`、`ConsoleSecurityFilter`、`DefaultCredential`、`DefaultLensSanitizer` |
| `api` / `mcp` / `ws` / `web` | 浏览器 REST、MCP 工具、WebSocket、静态页面与自动配置 | `ConsoleController`、`StoryWorkspaceController`、`LensMcpTools`、`SqlWebSocketHandler`、`AdminWebConfiguration` |
| `feature` / `model` / `config` | 展示与分析工具、查询视图模型、配置条件 | `SqlDigest`、`SqlFormatter`、`IdeUrlBuilder`、`SqlRecord`、`RuntimeEvent`、`LensAdminProperties` |

## 核心设计思路

### 1. 接收链路：先持久化，后投影

```mermaid
flowchart LR
    A[Agent POST /api/ingest/v1/events] --> F[ConsoleSecurityFilter<br/>Agent Token]
    F --> C[EventIngestionController]
    C --> FI[FastIngestion<br/>有界解码/限流]
    FI --> S[EventIngestionService]
    S -->|事务提交 明细库| J[SplitJournal / 单库 EvidenceDatabase]
    J -->|返回确认| ACK[EventAcknowledgement]
    J -.异步投影.-> P[EventPersistence 索引 + InMemoryStorage<br/>StoryEngine 编译/目录]
```

- 认证与安全头由 `ConsoleSecurityFilter` 的 Agent Token 分支统一处理，与浏览器会话隔离。
- 校验协议版本（`SCHEMA_VERSION=2`）、身份字段、事件/完成 ID 非空长度、批次计数（≤1000）与内容指纹；重复批次内容一致时幂等返回原回执，不一致拒绝。
- `SplitJournal` 双库模式：明细库保存事实、回执、字典（引用计数触发器自动回收）与投影任务；明细库同一事务提交后才返回 `durable=true`；投影按修订号幂等更新主库，旧修订不覆盖新修订。
- `FastIngestion` 用 compute 线程池解码、单 writer 线程落盘，并用 Semaphore 限制内存字节、输入/输出队列、并发读文件；文件接管内容落 inbox 后定时重放。
- 确认内容包含 bootId、batchSequence、accepted/duplicate/rejected 计数与 durable；客户端只有在校验通过后才清理批次。

### 2. 内存存储与风险检测（`InMemoryStorage`）

使用 ArrayDeque + ReentrantLock 实现有界环形缓冲，超出容量自动淘汰最旧记录；按 traceId 聚合为 `RequestTrace`，维护按 ID/轨迹/慢记录索引、SQL Digest 热点聚合、延迟分类、N+1 查询检测与事务风险检测（事务内 HTTP、大事务）。所有结构有界并支持快照恢复/并发完成去重。

### 3. 确定性故事编译（`analysis`）

- `DefaultEventNormalizer`：把事件转为规范化 token，具体值（参数、URL 动态段、SQL 字面量）绝不进入路径身份；`SqlDigest` 支持展示/指纹/故事身份三种归一化策略。
- `StoryCompiler`：按 lane 组织事件并折叠重复块（重复次数只进指标）；主 lane/异步 lane 按固定规则拼接；产生规范步骤、因果父关系与确定性 Finding（N+1、重复查询、慢调用、事务风险、长事务、回滚、Redis 重复读）。被捕获的失败事件仍影响故事类型；不完整故事不成为基线。
- `StoryCatalog`：Family → Type → Revision 层次，线程安全、精确指纹匹配；限制 Type/Revision 数量与时效，支持快照持久化。
- `StoryEngine`：协调编译 → 目录 → 可选持久化，关闭时刷盘。
- `StoryDiffService`：行为/实现/指标三层差异与谱系建议（相似度不改变类型身份）；`StoryAcceptanceService` 在此基础上按显式规则与最小样本给出 PASS/FAIL/INCONCLUSIVE，证据缺失绝不视为通过。
- `BusinessRouteService`：由已观测完整路由生成入口 → 数据库/服务 → 仓储来源说明文档。

### 4. 工作区与调查

- `BusinessCatalog`：按应用/构建/入口维护版本化业务目录（知识修订、乐观锁、租约、倒排与 n-gram 搜索、状态 MISSING/CURRENT/UNVERIFIED/STALE）；只有留存态已完成请求贡献实时样本计数。
- `SavedStoryStore`：原子、有界的 JSON 保存/导入/导出（JSON 与 HTML），始终应用保守导出策略；HTML 导出转义防止证据文本执行。
- `InvestigationService`：对比已保存/现场捕获的脱敏观测，严格检查方法/路由/应用/标签/场景/环境一致且非同一实例；状态区分 INCOMPLETE / OBSERVATION_ONLY / NOT_COMPARABLE，**永不给出验收 PASS**。
- `CaseSql`：控制台专用 SQL 重建，拒绝掩码/截断/敏感字段/不支持方言/占位符不匹配，绝不执行 SQL。
- `TraceSearchService`：先过滤全部留存请求再分页；拒绝模糊过滤而非返回未过滤结果。

### 5. 安全与隐私

- 认证：浏览器 Console 使用登录会话（`ConsoleAccessControl`，常量时间比较）；Agent 接收与 MCP 使用各自独立 Bearer Token；未配置时默认拒绝（fail-closed）。
- `ConsoleSecurityFilter`：添加安全响应头；校验 Origin/Referer 同源防 CSRF；MCP 校验协议版本与 JSON Content-Type；WebSocket 握手复用已认证会话。
- 默认凭据：启动时检测打包 YAML 中的默认密码/令牌并告警，访问策略要求持久化开启、用户名/密码/接收令牌非空、禁止不安全本地模式、路径必须为绝对路径。
- 展示隐私：`InvestigationPrivacy` 与 `CaseSql` 阻止可执行 SQL 与绝对路径进入可分享材料；Admin 侧 `DefaultLensSanitizer` 对存储前/派生/导出数据再清理。

### 6. MCP 与离线验收

- `LensMcpConfiguration` / `LensMcpTools` / `CatalogTools`：官方 SDK Servlet 传输、无子进程、不回调自身 HTTP；仅暴露有界只读工具，入参在服务端强制校验，输出裁剪并脱敏。
- `StoryAcceptanceCli`：离线验收 CLI，供 CI 消费导出快照并输出报告与退出码，无需启动应用、数据库或网络。

## 配置要点

`LensAdminProperties`（前缀 `dlz.lens`）覆盖服务端口与路径、认证用户名/密码、`ingestion-token`、MCP 读/写令牌、允许来源、持久化与双库路径、保留天数与容量、性能模式、故事目录与查询上限等。示例与完整项见[配置参考](../docs/06-参考手册/配置参考.md)。

## 构建与测试

```bash
mvn -f dlz-lens-admin/pom.xml test
```

测试覆盖接收与持久化（`AdminPersistenceIntegrationTest`、`SplitStoreTest`、`FastHttpIT`、`SplitHttpIT`）、故事编译/差异/验收（`StoryCompilerTest`、`StoryDiffServiceTest`、`StoryAcceptanceServiceTest`、`StoryGoldenCasesTest`）、控制台与工作区 API/MVC、安全过滤（`ConsoleSecurityTest`）、业务目录/调查/保存故事/检索及 MCP 等。
