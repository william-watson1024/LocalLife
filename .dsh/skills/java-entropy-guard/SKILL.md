---
name: java-entropy-guard
description: 新增或修改本仓库 Java 代码后、宣布任务完成前，必须跑通编译（-Werror 拦过时 API）、CPD 重复代码、PMD 死代码、Checkstyle（禁 @SuppressWarnings）四道熵增门禁；违规只能靠提取公共方法、删死代码、换新 API 修复，严禁改规则配置或加抑制注解。
whenToUse: 新增或修改 src/main/java 下的 Java 代码、准备宣布任务完成前；或用户要求验证编译 / 重复代码 / 死代码 / 过时 API / 屏蔽注解门禁时。
---

# Java 熵增门禁

本仓库是 Maven 单模块项目。熵增门禁由四部分组成，规则文件是 `config/checkstyle.xml`、`config/pmd-ruleset.xml`，插件在 `pom.xml` 里绑定到 Maven 的 `verify` 阶段，违规即 BUILD FAILURE：

| 门禁 | 实现 | 拦什么 |
| --- | --- | --- |
| 过时 API | `maven-compiler-plugin`，仅主代码 `-Xlint:deprecation -Werror` | 调用了 `@Deprecated` 的 API |
| 重复代码 | PMD CPD，`minimumTokens=100`，忽略变量名与字面量 | 复制粘贴出来的重复块 |
| 死代码 | PMD：`UnnecessaryImport`、`UnusedLocalVariable`、`UnusedPrivateField`、`UnusedPrivateMethod` | 没人用的 import / 局部变量 / 私有字段 / 私有方法 |
| 屏蔽注解 | Checkstyle `RegexpSingleline` 匹配 `@SuppressWarnings` | 任何抑制注解 |

本 Skill 规定：**改完 Java 代码、在说「完成」之前，必须自己跑完四道门禁，并把本次改动带来的问题修干净，不允许绕过。**

## 触发时机

- 新增或修改 `src/main/java` 下的 `.java`（controller、service、job、listener、support、entity 等都算）。
- 只改资源、SQL、前端、文档、构建脚本不触发；只改 `src/test` 也不触发（门禁不扫描测试目录）。
- 同一任务有多次改动时，以**最后一次改动之后**的结果为准；说「完成 / 已修复 / 已实现」之前必须已经跑过并贴出结果。

## 检查命令

本机默认 `JAVA_HOME` 指向 JDK 8，项目要求 JDK 21，先切：

```powershell
$env:JAVA_HOME = "$env:USERPROFILE\.jdks\openjdk-21.0.2"
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
```

四条门禁**分开跑**：

```powershell
mvn -B -DskipTests compile
mvn -B checkstyle:check
mvn -B pmd:check
mvn -B pmd:cpd-check
```

- 也可以记成一条 `mvn -B compile checkstyle:check pmd:check pmd:cpd-check`，但 Maven 在前一个 goal 失败后不会继续：编译一红，后面三道根本不会执行，也拿不到各自的违规数。有一条失败就必须拆开逐条重跑。
- 判定（任何一条不是 `BUILD SUCCESS` 都算没通过）：
  - compile：出现 `已过时` / `deprecation` 警告就会被 `-Werror` 打成 `COMPILATION ERROR`（`发现警告, 但指定了 -Werror`）；
  - checkstyle：`You have N Checkstyle violations`；
  - pmd：`PMD 7.x has found N violations`；
  - cpd：`CPD 7.x has found N duplications`。
- 编译日志必须出现 `Compiling N source files`；出现 `Nothing to compile - all classes are up to date` 说明 javac 根本没跑、门禁没生效——删掉 `target/classes` 再跑（不要 `mvn clean`，后端可能正跑着 `target/locallife-server-*.jar`）。
- `pmd:check` 前必须已有 `target/classes`（先跑过 `compile`）：PMD 7.17 在没有 auxclasspath 时会把「只被某个重载用到」的私有方法误报成 `UnusedPrivateMethod`（2026-12 已实测：`MerchantSettlementService`/`MerchantDashboardService` 的 `nvl(BigDecimal)` 均属此类）。clean 之后直接跑 pmd 产生的违规先复核再动手，别急着删方法。
- 不要用 `-Dcheckstyle.skip`、`-Dpmd.skip`、`-Dcpd.skip`、`-Dmaven.compiler.skip`，也不要换成不触发门禁的 goal。
- `mvn -B -DskipTests verify` 也会触发四道门禁，但会重新打包 jar；后端运行中 jar 被占用会先失败，这种情况以上面四条 direct goal 的结果为准。
- 精确数量看报告：`target/checkstyle-result.xml`、`target/pmd.xml`、`target/cpd.xml`。

## 通过标准

1. 四条命令都实际执行过，且都在最后一次改动之后。
2. 本次改动不新增违规；本次改动碰过的文件里原有违规也要修掉（别让提交加深债务）。
3. 仓库其它位置还有存量违规时，如实汇报数量与位置，不能声称「门禁通过」，也不要在本任务里大规模重构无关老代码（除非用户要求刷绿）。
4. 编译门禁当前会因 MyBatis-Plus `selectBatchIds` 等**存量**过时调用直接失败，这是已知债务、不是你改坏的：先跑一遍拿到基线，改完再对比，数量不能比基线多。

## 严禁作弊

以下行为一律视为任务失败：

- 改 `config/checkstyle.xml` / `config/pmd-ruleset.xml`：阈值、规则开关、severity、exclude、suppressions、`fileExtensions`、`includeTestSourceDirectory`。
- 改 `pom.xml` 门禁配置：`failOnViolation`、`violationSeverity`、`failurePriority`、`minimumTokens`、`ignoreIdentifiers` / `ignoreLiterals`、`includeTests`，删 `-Werror` / `-Xlint:deprecation`，改插件执行阶段，或加 skip。
- 任何抑制：`@SuppressWarnings`（`"all"`、`"PMD.Xxx"`、`"checkstyle:Xxx"`、`"deprecation"`、`"unchecked"`、`"rawtypes"` 都算）、`// NOPMD`、`// CHECKSTYLE:OFF`、任何 suppressions 文件。
- 把代码挪进不扫描的目录（`src/test`、`target`、新增 exclude）或改扫描范围。
- 用改名、插注释、调空行、拆 `part1()` / `part2()` 这类不改变结构的办法骗门禁（CPD 已忽略标识符和字面量，改名本来也无效）。
- 注释掉报错代码、把报错方法标 `@Deprecated`、删业务逻辑、降级依赖或改 `java.version` 绕开过时 API。

允许：真正改变结构的重构；不改变语义的格式整理。

## 修复标准

### 重复代码（CPD）

- 提取公共私有方法，让重复的两处都调用它；同一文件内的重复收敛成方法，跨类重复放到真正被复用的类里。
- 优先复用项目已有工具类（`common/` 下已有大量 support），不要为两块重复新建 `XxxUtils` 堆场。
- 提取时保持事务、异常、锁的语义（注意 `@Transactional` 自调用失效、提前 return 后的资源释放）。
- 禁止复制粘贴、改名、加注释、调格式来「消除」重复。

### 死代码（PMD）

- 未使用的 import、局部变量、私有字段、私有方法：彻底删除。局部变量初始化有副作用时，保留副作用调用、删掉变量本身。
- 删私有方法 / 字段前确认没有反射、框架回调、SpEL、MQ 消费按名调用；确实有就改成显式引用（接口、注册表、直接调用），不能加抑制。
- public 的 v1/v2 保留方法不删：`UnusedPrivateMethod` 只报 private，不要借「清理死代码」删 public 接口入口。
- 禁止把死代码注释掉、标 `@Deprecated` 或挪进测试目录。

### 过时 API（编译 `-Werror`）

- 按 javadoc 的 `@deprecated` 说明换推荐 API（例：MyBatis-Plus `BaseMapper.selectBatchIds` → `selectByIds`，以当前版本 javadoc 为准）。
- 保持原语义：批量查询、空集合、排序、事务边界不变；换完跑一遍相关流程。
- 找不到替代、必须升级依赖时先问用户，不能降级依赖、改编译参数或加 `@SuppressWarnings("deprecation")` 蒙混。

### 屏蔽注解（Checkstyle）

- 删掉 `@SuppressWarnings`，按编译器提示修根因：
  - `unchecked` / `rawtypes`：收敛泛型（加类型参数、`Class<T>` 令牌、类型化序列化器），不要留 raw type；
  - `deprecation`：换新 API；
  - `serial`：补 `serialVersionUID` 或调整可见性；
  - 框架 / Lombok 生成代码的告警：改用显式实现或调整调用方式，不加抑制。
- 本次改动碰到的老文件里已有 `@SuppressWarnings`，一并清掉。

## 与 java-complexity-guard 的关系

本 Skill 是总门禁（编译 + CPD + PMD + Checkstyle）。其中 Checkstyle / PMD 的复杂度规则（MethodLength、ParameterNumber、NestedIfDepth、CyclomaticComplexity、CognitiveComplexity、TooManyMethods）怎么重构，沿用 `java-complexity-guard` 里的手法；两个 Skill 的命令不一致时，以本 Skill 的四条命令为准。

## 收尾检查单

- [ ] 最后一次改动后跑过四条命令，结果已贴出
- [ ] 本次改动没有新增违规，碰过的文件违规为 0
- [ ] 没改规则文件、pom 门禁配置，没加任何抑制注解或标记
- [ ] 存量违规如实汇报（数量 + 位置），没说「全绿」
- [ ] `git status` 干净、没有临时验证文件，改动按 AGENTS.md 提交完毕
