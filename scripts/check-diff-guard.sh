#!/usr/bin/env bash
#
# 变更范围守卫（Change Isolation / Diff Guard）
#
# 目的：把改动锁在业务代码里。构建、规则、CI、数据库迁移和守卫脚本自身
#       一旦被动到就立刻拦下；业务代码改动过大时给软提醒，避免一次大改。
#
# 规则：
#   1. 禁区文件硬拦截（exit 1）：相对主分支的改动（含未提交、未跟踪）只要涉及
#      下面任一路径，直接报错：
#        pom.xml / build.gradle* / checkstyle.xml / pmd-ruleset.xml /
#        .github/ / src/main/resources/db/migration/ / scripts/check-diff-guard.sh /
#        src/test/java/**/ArchitectureGuardTest.java
#   2. 业务代码变更量软预算（exit 2）：只统计 src/main/java，
#      改动文件数 > 10 个或增删总行数 > 400 行时打印超限警告；SKIP_BUDGET=1 跳过。
#
# 用法：
#   bash scripts/check-diff-guard.sh
#   SKIP_BUDGET=1 bash scripts/check-diff-guard.sh
#
# 退出码：0 通过（或已跳过预算检查）；1 触碰禁区文件；2 业务代码变更量超限。
#
# 主分支按 origin/main、origin/master、main、master 的顺序探测；有远端时以远端为准。

set -uo pipefail

MAX_FILES=10
MAX_LINES=400
BASE_REFS=("origin/main" "origin/master" "main" "master")

ref_exists() {
    case "$1" in
        origin/*) git show-ref --verify --quiet "refs/remotes/$1" ;;
        *) git show-ref --verify --quiet "refs/heads/$1" ;;
    esac
}

# ---------------- 定位仓库与主分支 ----------------

if ! repo_root="$(git rev-parse --show-toplevel 2>/dev/null)"; then
    echo "[x] 不在 Git 仓库中，无法检查变更范围" >&2
    exit 1
fi
cd "$repo_root" || exit 1

base_branch=""
for ref in "${BASE_REFS[@]}"; do
    if ref_exists "$ref"; then
        base_branch="$ref"
        break
    fi
done

if [ -z "$base_branch" ]; then
    echo "[!] 找不到主分支（origin/main、origin/master、main、master 均不存在），跳过变更范围检查"
    exit 0
fi

current_branch="$(git symbolic-ref --quiet --short HEAD 2>/dev/null || git rev-parse --short HEAD 2>/dev/null || echo 'unknown')"

merge_base="$(git merge-base "$base_branch" HEAD 2>/dev/null || true)"
if [ -z "$merge_base" ]; then
    echo "[!] 无法计算 $base_branch 与 HEAD 的合并基点，跳过变更范围检查"
    exit 0
fi

echo "== 变更范围守卫 =="
echo "   基线分支：$base_branch（merge-base ${merge_base:0:8}）"
echo "   当前分支：$current_branch"
if [ "$current_branch" = "$base_branch" ]; then
    echo "   [注意] 当前就在主分支上，本次只检查未提交的改动；按规范应先切 ai/<任务简述> 分支。"
fi

# 相对合并基点的工作区改动（已提交 + 已暂存 + 未暂存），再补上未跟踪文件。
# --no-renames：重命名拆成「删除旧路径 + 新增新路径」，两条路径都会参与禁区匹配。
changed_text="$(
    {
        git -c core.quotepath=false --no-pager diff --name-only --no-renames "$merge_base" --
        git -c core.quotepath=false ls-files --others --exclude-standard
    } 2>/dev/null | sed '/^$/d' | sort -u
)"

# ---------------- 规则 1：禁区文件硬拦截 ----------------

blocked_items=()
while IFS= read -r path; do
    [ -z "$path" ] && continue
    case "$path" in
        pom.xml|*/pom.xml)
            blocked_items+=("$path|Maven 构建依赖") ;;
        build.gradle*|*/build.gradle*)
            blocked_items+=("$path|Gradle 构建脚本") ;;
        checkstyle.xml|*/checkstyle.xml)
            blocked_items+=("$path|Checkstyle 规则") ;;
        pmd-ruleset.xml|*/pmd-ruleset.xml)
            blocked_items+=("$path|PMD 规则") ;;
        .github/*)
            blocked_items+=("$path|CI / 仓库自动化") ;;
        src/main/resources/db/migration/*)
            blocked_items+=("$path|数据库迁移脚本") ;;
        scripts/check-diff-guard.sh)
            blocked_items+=("$path|守卫脚本自身") ;;
        *ArchitectureGuardTest.java)
            blocked_items+=("$path|架构门禁规则") ;;
    esac
done <<< "$changed_text"

if [ "${#blocked_items[@]}" -gt 0 ]; then
    echo ""
    echo "[x] 检测到禁区文件改动，已拦截（基线：$base_branch）："
    for item in "${blocked_items[@]}"; do
        echo "    - ${item%%|*}    （${item#*|}）"
    done
    echo ""
    echo "这些文件是构建、规则、CI、数据库迁移、架构门禁和守卫自身的闸门，不允许跟随业务任务改动。"
    echo "确需变更时先停下来交给人确认，由人手工处理后再继续。"
    exit 1
fi

# ---------------- 规则 2：业务代码变更量软提醒 ----------------

if [ "${SKIP_BUDGET:-0}" = "1" ]; then
    echo "   [skip] SKIP_BUDGET=1，跳过业务代码变更量检查"
    echo "[ok] 禁区文件检查通过"
    exit 0
fi

tracked_files=0
tracked_add=0
tracked_del=0
tracked_stats="$(
    git --no-pager diff --numstat --no-renames "$merge_base" -- src/main/java 2>/dev/null |
        awk -F '\t' '
            NF >= 3 {
                files++
                if ($1 != "-") { add += $1 }
                if ($2 != "-") { del += $2 }
            }
            END { printf "%d %d %d\n", files + 0, add + 0, del + 0 }
        '
)"
if [ -n "$tracked_stats" ]; then
    read -r tracked_files tracked_add tracked_del <<< "$tracked_stats"
fi

untracked_files=0
untracked_lines=0
while IFS= read -r -d '' file; do
    [ -z "$file" ] && continue
    untracked_files=$((untracked_files + 1))
    lines="$(awk 'END { print NR }' "$file" 2>/dev/null || echo 0)"
    [ -z "$lines" ] && lines=0
    untracked_lines=$((untracked_lines + lines))
done < <(git ls-files --others --exclude-standard -z -- src/main/java 2>/dev/null)

total_files=$((tracked_files + untracked_files))
total_add=$((tracked_add + untracked_lines))
total_del=$tracked_del
total_lines=$((total_add + total_del))

echo "   src/main/java：$total_files 个文件 / $total_lines 行（新增 $total_add / 删除 $total_del；预算 $MAX_FILES 个 / $MAX_LINES 行）"

if [ "$total_files" -gt "$MAX_FILES" ] || [ "$total_lines" -gt "$MAX_LINES" ]; then
    echo ""
    echo "[!] 业务代码变更量超限（只统计 src/main/java）："
    if [ "$total_files" -gt "$MAX_FILES" ]; then
        echo "    - 文件数：$total_files 个（上限 $MAX_FILES 个，超出 $((total_files - MAX_FILES)) 个）"
    else
        echo "    - 文件数：$total_files 个（上限 $MAX_FILES 个，未超）"
    fi
    if [ "$total_lines" -gt "$MAX_LINES" ]; then
        echo "    - 行数：$total_lines 行（新增 $total_add / 删除 $total_del；上限 $MAX_LINES 行，超出 $((total_lines - MAX_LINES)) 行）"
    else
        echo "    - 行数：$total_lines 行（新增 $total_add / 删除 $total_del；上限 $MAX_LINES 行，未超）"
    fi
    echo ""
    echo "建议按功能拆分、分批提交；确认本次改动确实无法拆分时，用 SKIP_BUDGET=1 放行，并在提交说明里写明原因。"
    exit 2
fi

echo "[ok] 变更范围检查通过：禁区文件 0 个；src/main/java $total_files 个文件 / $total_lines 行（预算 $MAX_FILES 个 / $MAX_LINES 行）"
exit 0
