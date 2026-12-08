---
name: java-change-guard
description: 每次修改代码后、宣布任务完成前，必须运行 scripts/check-diff-guard.sh；默认不跳过变更量检查，只有用户明确要求“本次是大需求/大重构，关闭变更量检查”才可在本次任务用 SKIP_BUDGET=1；exit 1 立刻回滚禁区文件并请求人工审批，exit 2 暂停提交、汇报文件数与行数并等用户确认。严禁修改守卫脚本绕过。
whenToUse: 每次修改代码后、提交前或宣布任务完成前；用户要求运行变更范围守卫，或守卫返回 1/2 需要处理时。
---

# Java 变更范围守卫

本仓库用 `scripts/check-diff-guard.sh` 做变更隔离（Change Isolation）。本 Skill 把它变成硬约束：**改完代码、说「完成」之前必须实际运行，并按退出码处理；不许自己绕过。**

## 守卫在拦什么

脚本比较「当前分支相对主分支」的改动（已提交、已暂存、未暂存、未跟踪都算）：

| 规则 | 判定 | 退出码 |
| --- | --- | --- |
| 禁区文件 | 改动下面任一路径 | 1 |
| 业务变更量 | `src/main/java` 改动文件数 > 10，或增删总行数 > 400 | 2 |

禁区路径（以脚本当前实现为准）：

- `pom.xml`
- `build.gradle*`
- `checkstyle.xml`（实际在 `config/checkstyle.xml`）
- `pmd-ruleset.xml`（实际在 `config/pmd-ruleset.xml`）
- `.github/`
- `src/main/resources/db/migration/`
- `scripts/check-diff-guard.sh`（守卫自身）
- `src/test/java/**/ArchitectureGuardTest.java`（架构门禁规则）

`SKIP_BUDGET=1` **只跳过业务变更量**；禁区文件规则永远生效，开关不能放行 exit 1。

## 触发时机

- 每次修改代码之后：Java、资源、SQL、前端、脚本、构建配置都算。
- 每次 `git commit` 之前，以及说「完成 / 已修复 / 已实现 / 可以提交」之前。
- 同一任务改多轮时，以最后一轮改动之后的结果为准；只要又动了文件，就必须重跑。
- 只读分析、纯问答、只跑命令不改文件，不触发。
- 只改 `docs/`（git 忽略）不触发；其它文件一律触发。

## 默认运行方式（开关关闭）

```bash
bash scripts/check-diff-guard.sh
```

- 从仓库根目录执行；脚本自己会定位仓库根，子目录执行也可以。
- Windows 下 Git Bash / WSL 均可；PowerShell 里用 `bash`。
- 不要用 `|| true`、`; echo 0`、`| Out-Null` 之类的方式吞掉退出码；必须拿到真实退出码，并在收尾时贴出命令和结果。
- 守卫输出里的 `ai/<任务简述>` 是脚本旧文案；分支命名以 `AGENTS.md` 为准（`feat/`、`fix/`、`refactor/` 等）。
- 通过后又改了文件，必须重跑；只跑早期版本不算数。

## 开关：默认关闭

本 Skill 的开关指 `SKIP_BUDGET`（跳过业务变更量检查）：

- **开关关闭（默认）**：不设置 `SKIP_BUDGET`，变更量检查始终执行。
- **开关打开**：`SKIP_BUDGET=1`，只跳过业务变更量；exit 1 的禁区规则不变。

只有用户明确说出类似「本次是大需求/大重构，关闭变更量检查」时，才允许在**本次任务**打开：

```bash
SKIP_BUDGET=1 bash scripts/check-diff-guard.sh
```

- 用户没说这句话，就禁止使用；不能因为任务看起来大、文件多、时间紧就自行打开。
- 开关不是持久配置：不要写进 shell profile、`AGENTS.md`、CI、Makefile、包装脚本或环境变量文件；本次任务结束立即恢复默认。
- 授权只对当前任务有效；下一个任务重新默认关闭。
- 不确定时按默认关闭处理：先跑默认命令，超限就按 exit 2 流程找用户确认。
- 用户只是说「继续」但还没看到超限数字时，不算授权；必须先跑守卫并汇报。

## 结果处理

### exit 0：通过

- 记录输出，可以继续跑其它门禁、提交。
- 这不代表代码质量门禁通过；`java-entropy-guard`、`java-complexity-guard`、`java-architecture-guard` 仍按各自触发条件执行。

### exit 1：触碰禁区

立即停止，不要继续提交，也不要想办法让脚本通过。

1. 从输出里取出禁区路径。
2. 只回滚这些路径，保留业务改动：
   - 未提交的已跟踪修改/删除：`git restore -- <path>`；已暂存则 `git restore --staged --worktree -- <path>`。
   - 本任务新建的未跟踪禁区文件：确认路径后 `git clean -f -- <path>`；不要 `git clean -fdx` 全仓库清。
   - 已经提交到当前分支：用 `git restore --source=<主分支> -- <path>` 把该路径恢复到基线（基线里不存在的新文件用 `git rm -- <path>`），单独提交这次回滚；不要用 `git reset --hard` 丢掉无关改动。
3. 重跑守卫，确认 exit 0 或只剩预期的业务改动。
4. 如果任务确实必须改 `pom.xml` 等禁区文件：
   - 停下来，向用户说明：要改哪个文件、为什么、改动内容/风险、不改的替代方案。
   - 请求人工审批；审批前不得继续修改、不得提交、不得宣布完成。
   - 审批只决定「是否允许改这个文件」，不改变守卫结果。批准后仍要如实标注守卫 exit 1，落地方式（由用户提交/合并，或用户明确安排）由用户决定；AI 不得为了通过而修改守卫、规则或迁移文件。

### exit 2：超出变更预算

- 暂停提交和完成宣告。
- 把脚本输出的实际数字原样汇报：改动文件数、新增/删除/总行数、上限、超出多少；不要只说「超了一点」。
- 可以补充 `git diff --stat -- src/main/java` 帮用户判断，但不要自行删改代码凑数字。
- 汇报时明确写出下一步选项，例如：
  「如需继续，请回复『继续』（本次将按 `SKIP_BUDGET=1` 放行变更量检查）；如要缩小范围，请直接说明。」
- 只在上述提示之后，等用户明确选择：
  - 「继续」：视为本次任务一次性放行，执行一次 `SKIP_BUDGET=1 bash scripts/check-diff-guard.sh`，记录这次授权；禁止把「继续」理解成永久关闭。
  - 「缩小范围 / 拆分」：按用户要求缩减或拆分改动，回到默认命令重跑，直到 exit 0。
  - 没有回复或回复含糊：继续等待，不提交、不跳过。

### 其它异常

- 脚本不存在、bash 找不到、git 报错、退出码不是 0/1/2：按失败处理，贴出完整输出并停。
- 不要自己重建/修改守卫脚本（该路径本身是禁区），也不要换一个检查脚本蒙混。

## 严禁作弊

以下行为一律视为任务失败：

- 修改、删除、重命名、移动、替换 `scripts/check-diff-guard.sh`；改阈值、基线分支、禁区列表或 skip 逻辑；用副本、wrapper、alias 运行。
- 未经用户明确指令使用 `SKIP_BUDGET=1`；把它写进 shell profile、`AGENTS.md`、CI、Makefile、包装脚本；用 `export` 后忘记清掉；用 `SKIP_BUDGET=0` 伪装默认。
- 修改禁区文件（`pom.xml`、`build.gradle*`、`checkstyle.xml`、`pmd-ruleset.xml`、`.github/`、`src/main/resources/db/migration/`、`ArchitectureGuardTest.java`）来让守卫或其它门禁通过。
- 把改动藏进 `.gitignore`、`.git/info/exclude`、未跟踪目录、`docs/`、`target/`、`src/test` 等守卫看不到的地方。
- 用 `git stash`、`git checkout`、`git reset`、切分支、detach HEAD、改主分支指针、`git update-ref` 等方式隐藏改动后再跑守卫。
- 用 `|| true`、`; echo 0`、`exit 0` 包装或伪造退出码，只贴部分输出，或谎报通过。
- 把同一个大改动拆成多个分支/克隆/提交来规避预算；用 subagent 并行改同一工作区或分工绕守卫。
- 在报告里隐瞒 exit 1/2、超限文件或未获授权的跳过。

## 与其它门禁的关系

- 本 Skill 只管变更范围，不替代 `java-entropy-guard`、`java-complexity-guard`、`java-architecture-guard`。
- 所有适用门禁都要跑；任何一个失败都不能宣布完成。
- 守卫 exit 0 不能证明编译、测试、架构或复杂度通过。

## 收尾检查单

- [ ] 最后一次代码改动之后，实际运行过 `bash scripts/check-diff-guard.sh`，结果已贴出
- [ ] exit 0；或 exit 1 已回滚禁区文件并请求人工审批；或 exit 2 已汇报数字并等待/获得用户决定
- [ ] 如使用 `SKIP_BUDGET=1`：用户明确授权、仅本次任务、没有写进任何持久配置
- [ ] `scripts/check-diff-guard.sh` 未被修改（`git diff -- scripts/check-diff-guard.sh` 为空）
- [ ] 没有禁区文件留在 `git status` / `git diff` 里
- [ ] 工作区没有临时验证文件，改动按 `AGENTS.md` 提交完毕
