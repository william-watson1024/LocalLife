---
name: java-complexity-guard
description: 改动 src/main/java 下的 Java 业务代码后，在宣布任务完成前必须运行 Checkstyle + PMD 复杂度门禁；报错只能按卫语句、Record 参数对象、业务语义拆分重构，严禁改规则文件或加抑制注解绕过。
whenToUse: 当你在本仓库新增或修改 Java 业务代码、准备宣布任务完成前；或用户要求验证复杂度门禁时。
---

# Java 复杂度门禁

> 门禁已升级：完整跑法与通过标准见 `java-entropy-guard`（编译 + CPD + PMD + Checkstyle）。
> 本 Skill 不再单独作为门禁入口，只保留下面复杂度类规则的重构手法；仓库存量违规尚未清零，
> 不要按旧版「仓库已经清零」的标准去改无关老代码。

本仓库的复杂度门禁由 Checkstyle + PMD 组成：规则文件是 `config/checkstyle.xml` 和 `config/pmd-ruleset.xml`，插件在 `pom.xml` 里绑定到 Maven 的 `verify` 阶段，违规即 BUILD FAILURE。本 Skill 规定：**改完 Java 业务代码、在宣布完成之前，必须自己跑一遍门禁，并把本次改动带来的违规修干净。**

## 触发条件

- 新增或修改 `src/main/java` 下的 `.java` 文件（controller、service、job、listener、support 等都算业务代码）。
- 只改资源、SQL、前端、文档、构建脚本时不触发；只改 `src/test` 也不触发（门禁不扫描测试目录）。
- 同一任务有多次改动时，以最后一次改动后的检查结果为准；在向用户说「完成 / 已修复 / 已实现」之前，必须已经跑过并贴出结果。

## 检查命令

本机默认 `JAVA_HOME` 指向 JDK 8，而项目要求 JDK 21，先切换：

```powershell
$env:JAVA_HOME = "$env:USERPROFILE\.jdks\openjdk-21.0.2"
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"

mvn -B checkstyle:check
mvn -B pmd:check
```

- 两条必须**分开**执行：Maven 在前一个 goal 失败后不会继续执行后面的 goal，合并成一条会漏掉 PMD 的结果。
- 判定：两条都 `BUILD SUCCESS` 才算通过。出现 `You have N Checkstyle violations` 或 `PMD 7.x has found N violations` 都算失败。
- 不要用 `-Dcheckstyle.skip=true` / `-Dpmd.skip=true`，也不要为了「跑出绿色」换成别的 goal。
- 改了方法签名或代码结构后，先 `mvn -B -DskipTests compile` 确认能编译，再跑门禁。
- `mvn -B -DskipTests verify` 也能触发门禁，但它会重新打包 jar；后端正在运行时 jar 被占用会先失败，这种情况下以上面两条 direct goal 的结果为准。

## 通过标准

1. 两条命令都必须 `BUILD SUCCESS`；仓库已经清零，任何一条失败都必须在这个任务内修掉，不能留给下一个人。
2. 不允许只修「本次改动文件」就宣布完成；门禁失败就是没完成。
3. 汇报必须贴出实际执行命令与结果；没跑过、没通过，不得声称完成。

## 严禁作弊

以下行为一律视为任务失败，禁止用它们「让命令变绿」：

- 改 `config/checkstyle.xml` 或 `config/pmd-ruleset.xml`：阈值、启用的规则、severity、exclude、suppressions。
- 改 `pom.xml` 里的门禁配置：`failOnViolation`、`violationSeverity`、`failurePriority`、`includeTests`、插件执行阶段，或加 skip。
- 加抑制：`@SuppressWarnings("PMD.Xxx")`、`@SuppressWarnings("checkstyle:Xxx")`、`@SuppressWarnings("all")`、`// NOPMD`、`// CHECKSTYLE:OFF`，以及任何 suppressions 文件。
- 把代码挪到不扫描的目录（`src/test`、`target`、被 exclude 的路径）或改扫描范围。
- 无意义拆分：把原代码原样搬进 `part1()` / `part2()` 只为缩短方法，或靠调整空行、注释凑行数。
- 删业务逻辑、把报错方法标成 `@Deprecated`、或注释掉报错代码来规避。

允许：真正改变结构的重构；不改变语义的格式整理。

## 重构标准

按报错规则选手法，禁止机械应对。

### NestedIfDepth（if 嵌套超过 3 层）

- 卫语句（Early Return）：反转条件，先处理失败或边界并 `return` / `throw` / `continue`，主流程留在最外层。
- 循环里用 `continue` 拍平嵌套；把复合条件抽成 `isXxx()` / `canXxx()` 这类有业务名的判定方法。
- 分支属于状态或类型分派时，改用枚举 + 策略/多态或 switch 表达式，而不是继续套 if。

### ParameterNumber（参数超过 5 个）

- 封装成强类型 `record`（项目已是 Java 21，代码里已有大量 record 可参考）或 DTO，放在 service 同包或 `model` 包；参数对象用有名字段，而不是 `Map<String, Object>`。
- Controller 查询参数用 query record 绑定；禁止用 Map/String 透传参数。
- 需要校验的字段放进 record 的紧凑构造器，或改成请求 DTO + Bean Validation。

### MethodLength（超过 50 行）/ CyclomaticComplexity（超过 10）/ CognitiveComplexity（超过 15）

- 按业务语义提取私有方法：每个方法对应一个业务步骤（如 `lockStock()`、`buildOrderItems()`、`markPaid()`），拆分依据是语义边界而不是行数。
- 多分支、多状态用策略类、枚举分派、表驱动替代长 if-else 链。
- 拆分时保持事务、异常、锁的语义不变（注意 `@Transactional` 自调用失效、循环内异常处理、提前 return 后的资源释放）。
- 禁止 `part1` / `part2` 式机械拆分，也禁止把代码改写成更绕的写法来降低复杂度。

### TooManyMethods（单类超过 20 个方法）

- 按职责拆类：查询与写入、校验与编排分开；把无状态辅助方法移到真正使用它的领域类，不要堆成 `XxxUtils`。

## 收尾检查单

- [ ] 本次改动文件没有新增违规（已全部重构掉）
- [ ] `mvn -B checkstyle:check`、`mvn -B pmd:check` 都实际跑过
- [ ] 没有改规则文件、pom 门禁配置，也没有加任何抑制注解或标记
- [ ] 汇报包含：执行命令、结果（通过或存量数）、重构了哪些点；未通过时给出具体文件与违规
