---
name: java-architecture-guard
description: 新增 Java 类、调整包结构或新增类依赖后，宣布任务完成前必须运行 ArchitectureGuardTest（2A 零循环 + 2B 严格分层）与 PMD 耦合检查（2C 类出度/import 上限）；只能靠抽公共服务、接口/事件解耦、拆分上帝类修复，严禁改规则、加 @Lazy 或抑制注解。
whenToUse: 在 src/main/java 下新增或修改 Java 类、调整包结构、新增跨类/跨模块依赖，或用户要求验证架构与耦合门禁时。
---

# Java 架构与耦合门禁

本仓库是 Maven 单模块项目，架构门禁由三部分组成，规则文件是 `src/test/java/com/locallife/ArchitectureGuardTest.java` 和 `config/pmd-ruleset.xml`：

| 门禁 | 实现 | 拦什么 |
| --- | --- | --- |
| 2A 零循环依赖 | ArchUnit `slices().matching("com.locallife.(*)..").should().beFreeOfCycles()` | 一级业务包（admin、order、payment 等）之间的循环依赖 |
| 2B 严格分层 | ArchUnit `layeredArchitecture()`（只看 Controller/Service/Repository 三层之间的依赖） | Controller 跳过 Service 直接依赖 Mapper、Service 依赖 Controller、Mapper 依赖 Service/Controller |
| 2C 类出度/import 上限 | PMD `CouplingBetweenObjects`（threshold=15）+ `ExcessiveImports`（minimum=35） | 单类依赖的外部类型超过 15 个、单类 import 达到 35 条 |

`pmd:check` 还会同时跑原有的复杂度（CognitiveComplexity、CyclomaticComplexity、TooManyMethods）和死代码规则，不能只盯着 2C 的数字。

本 Skill 规定：**改完 Java 代码、在说「完成」之前，必须自己跑完架构测试和 PMD 检查，把本次改动带来的违规修干净；当前基线全绿，不允许新增违规，不许改规则、加抑制或挪包绕过。**

## 触发时机

- 新增 Java 类（controller、service、mapper、entity、support、job、listener、gateway 都算）。
- 调整包结构、移动类、改变类的切片归属。
- 新增或修改类依赖：`@Autowired` 注入、import、字段/方法参数/返回类型、父类与接口、泛型参数、静态调用。
- 只改资源、SQL、前端、文档、构建脚本不触发。
- 同一任务有多次改动时，以**最后一次改动之后**的结果为准；说「完成 / 已修复 / 已实现」之前必须已经跑过并贴出结果。

## 检查命令

本机默认 `JAVA_HOME` 指向 JDK 8，项目要求 JDK 21，先切：

```powershell
$env:JAVA_HOME = "$env:USERPROFILE\.jdks\openjdk-21.0.2"
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
```

三条**分开跑**：

```powershell
mvn -B -DskipTests compile
mvn -B test -Dtest=ArchitectureGuardTest
mvn -B pmd:check
```

- 必须先 `compile`：PMD 没有 `target/classes` 时会把只被重载用到的私有方法误报成死代码（所以 `compile` 带 `-DskipTests`）。
- 三条必须分开：`test` 失败后 Maven 不会继续执行 `pmd:check`，合并成一条会漏掉 2C 的结果。
- 跑 `ArchitectureGuardTest` 和 `pmd:check` 时不要用 `-DskipTests`、`-Dmaven.test.skip=true`、`-Dpmd.skip=true`、`-Dtest=!ArchitectureGuardTest`，也不要换成不触发门禁的 goal。
- 精确结果看报告：`target/surefire-reports/com.locallife.ArchitectureGuardTest.txt`、`target/pmd.xml`。
- `mvn -B -DskipTests verify` 也能触发全部门禁，但会重新打包 jar；后端运行中 jar 被占用会先失败，这种情况以上面三条 direct goal 为准。

### 怎么读结果

- 2A 失败时，报告里每个 `Cycle detected: Slice a -> ... -> Slice a` 是一条循环。循环超过 100 条时 ArchUnit 只输出到上限，并提示 `maximum number of cycles to detect has been reached`；这表示**至少** 100 条，不是真实总数。快速计数：

  ```powershell
  (Select-String -Path target\surefire-reports\com.locallife.ArchitectureGuardTest.txt -Pattern '^Cycle detected:' -Encoding UTF8).Count
  ```
- 2B 失败时，报告直接给出「哪个类的哪个依赖违反了哪条层规则」。
- 2C 失败时，`target/pmd.xml` 里每个 `CouplingBetweenObjects` / `ExcessiveImports` 是一条；控制台会打印 `PMD Failure: 类名:行号 Rule:规则名`。

## 当前基线（2026-12-08 CBO 清零后实测）

- 2A：**通过**，0 循环。原 14 模块巨型 SCC 已拆成无环图；coupon/order 不再反向依赖 merchant；merchant 单向依赖 coupon/order；payment 与 order 互不 import，订单操作走 `common.payment.OrderPaymentPort` / `PaymentRefundQuery` / `RefundApplication`。
- 2B：**通过**，0 违规。
- 2C：**全部清零**。原 27 个 `CouplingBetweenObjects` 超标类已全部拆到 ≤15，`ExcessiveImports` 0，其余 PMD 规则 0；`mvn pmd:check` 已 BUILD SUCCESS。
- 全量测试 74 个通过；compile / Checkstyle / PMD / CPD / ArchUnit 全绿。

当前没有“存量违规”可以放行：任何一次改动把上述任一指标弄红，都必须在本任务内修回绿，不能以“历史债务”为由跳过。

## 通过标准

1. 三条命令都在最后一次改动之后实际执行过，并贴出结果。
2. 本次改动涉及的文件/类没有新增 2A/2B/2C 违规；能修必须修掉，不能留给下一个人。
3. 2A/2B/2C 现在全绿；本次改动如果把它们弄红，必须在本任务内修回绿，不能以「历史存量」为由放过。
4. 2A 不能只数总数：必须看本次 `git diff` 新增的跨模块依赖（import、注入、方法签名、泛型参数），确认目标模块没有反向回到源模块的路径；新增依赖自身构成环时，即使报告条数没变也要修。若报告达到 100 条检测上限，总数不代表真实环数，按同一方法看新增依赖。
5. 汇报必须包含：执行的命令、2A 是否 0 循环、2B 是否 0、2C 是否 0；若本次新增跨模块依赖，说明为什么不会成环。

## 严禁作弊

以下行为一律视为任务失败：

- 改 `ArchitectureGuardTest.java`：切片 pattern、层定义、规则删改、跳过规则。
- 改 `config/pmd-ruleset.xml` 的 `threshold` / `minimum`、规则开关、exclude、suppressions；改 `pom.xml` 里的 pmd / checkstyle 门禁配置。
- 用 `@Lazy`、`ObjectProvider`、`ApplicationContext.getBean`、`@Autowired(required = false)` 绕过循环依赖报错——`@Lazy` 是明令禁止的，它只是把编译期循环藏到运行期。
- 加任何抑制：`@SuppressWarnings`（含 `"PMD.CouplingBetweenObjects"`、`"PMD.ExcessiveImports"`）、`// NOPMD`、`// CHECKSTYLE:OFF`、suppressions 文件。
- 把类挪到别的包/模块、改切片归属、用反射/字符串/SpEL/MQ 消息把依赖藏起来，骗过静态检查。
- 用 skip 参数、`-Dpmd.failOnViolation=false`、只跑 `pmd:pmd` 不跑 `pmd:check` 等方式让命令「看起来通过」。
- 关掉或放宽原有的复杂度/死代码规则来减少 PMD 违规数。

允许：真正改变依赖结构的重构（抽接口、下沉数据访问、拆类、事件解耦）；不改变语义的格式整理。

## 修复标准

### 2A 循环依赖

- 先定位环：surefire 报告里的 `Cycle detected: Slice a -> ... -> Slice a`，结合 `git diff` 找出本次新增的边。
- 公共逻辑抽到独立的第三方 Service/模块，让两个模块都只单向依赖新模块；不要塞回 `common`——common 已经拆成纯底座，再塞业务依赖会把整张图的底座重新拖进环里。
- 行为通知用 Spring 事件（`ApplicationEventPublisher` + `@EventListener`）或回调接口解耦，禁止两个模块互相注入 Service。
- 接口下沉：调用方依赖稳定模块里的接口，实现留在提供方模块。
- 禁止用 `@Lazy`、`ObjectProvider`、反射、`ApplicationContext` 查 Bean 绕过；这些只是把循环从编译期推到运行期。

### 2B 跨层/反向调用

- Controller 对数据层的访问只能经 Service（Mapper）；需要数据访问时全部下沉到 Service，或由 Service 组合 Mapper。
- 本项目 Controller 目前大量直接使用 entity 作为请求/响应模型：2B 只把 `..mapper..` / `..repository..` 视为数据访问层，不拦截 Controller→entity，不要为了这条规则批量改造老 Controller。
- Mapper 只依赖 entity 与 MyBatis 基础设施，不得 import Service/Controller。
- Service 不得依赖 Controller；需要 Web 语义的参数/返回模型移到 `common.api` 或模块自己的 model 包。
- 改方法签名或移动方法时检查所有调用方（含测试），在同一次改动里迁移。

### 2C 类出度/import 超标

- 按业务职责拆「上帝类」：查询、写入、校验、编排、外部网关、导出各拆成内聚的协作者；禁止 `part1()` / `part2()` 式机械拆分。
- 优先复用项目已有协作者，不要为拆而新建 `XxxUtils` 堆场。
- 用 `record` / 参数对象收敛长参数与泛型依赖；用枚举 + 策略替代散落的类型判断。
- 拆类时保持 `@Transactional`、锁、异常处理的语义不变（注意自调用失效）。

## 与其它 Skill 的关系

- `java-entropy-guard` 是总门禁（编译 + CPD + PMD + Checkstyle）。本 Skill 的 `pmd:check` 与它重叠：一次 `pmd:check` 会同时跑 2C 和复杂度/死代码规则。命令冲突时以两边都覆盖的并集为准（`compile` 必须先过）。
- 复杂度规则的具体重构手法沿用 `java-complexity-guard`；本 Skill 只负责架构与耦合维度。

## 收尾检查单

- [ ] `compile`、`ArchitectureGuardTest`、`pmd:check` 都实际跑过并贴出结果
- [ ] 本次 diff 新增的跨模块依赖没有形成新环（不能只看报告里的循环条数）
- [ ] 本次改动没有新增 2A/2B/2C 违规；全部门禁为绿
- [ ] 没改 `ArchitectureGuardTest.java`、`config/pmd-ruleset.xml`、`pom.xml` 门禁配置
- [ ] 没用 `@Lazy`、抑制注解/标记、挪包、skip 参数
- [ ] `git status` 干净，没有临时验证文件
