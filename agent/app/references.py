from __future__ import annotations

import re
import unicodedata
from dataclasses import dataclass
from typing import Any, Iterable

MERCHANTS = "merchants"
PRODUCTS = "products"

_MERCHANT_SEARCH = "search_merchants"
_PRODUCT_SEARCH = "search_products"

# 归一化：全角→半角、大小写、空白、常见标点。只用于匹配，不改变存储的原文。
_STRIP = re.compile(
    r"[\s\u3000\u200b·•・、，,。.．:：;；!！?？'\"“”‘’()（）\[\]【】<>《》"
    r"/\\|\-_~～*#>]+"
)

# 行首列表：编号、项目符号、中文序号
_NUMBERED = re.compile(r"^\s*(?:[（(]?(\d{1,2})[)）.、．]\s*|([①-⑳]))(.+?)\s*$")
_BULLET = re.compile(r"^\s*[-*•·▪◦]\s+(.+?)\s*$")
_CHINESE_NUMBERED = re.compile(r"^\s*([一二三四五六七八九十]{1,2})[、.．]\s*(.+?)\s*$")
_ORDINAL = re.compile(
    r"^\s*(第\s*[一二三四五六七八九十\d]{1,2}\s*[家个]?|首先|其次|再次|接着|然后|最后|首选|首推)"
    r"\s*[:：、.．]\s*(.+?)\s*$"
)

# 单句里的顺序标记，用于“推荐 C，其次 A”这种写法
_SEQUENCE_MARKERS = (
    "首选",
    "首推",
    "首先",
    "推荐",
    "其次",
    "再次",
    "接着",
    "然后",
    "最后",
    "第一",
    "第二",
    "第三",
    "第四",
    "第五",
)

_CLAUSE_SPLIT = re.compile(r"[，,。；;！!？?\n]+")
# 同一行里用逗号/分号续写的显式序号，如「第一：Bravo，第二：Alpha」
_SAME_LINE_ORDINAL = re.compile(r"[，,；;]\s*第[一二三四五]")
_NEGATION = re.compile(
    r"不推荐|不建议|不选|不考虑|不太行|不怎么样|不划算|避雷|踩雷|还不如|不要(?!错过)|别去|别选"
)
_RECOMMEND_WORDS = (
    "推荐",
    "建议",
    "首选",
    "首推",
    "不错",
    "适合",
    "可以考虑",
    "值得",
    "优先",
    "好评",
    "性价比",
    "备选",
    "也可以",
)


@dataclass(frozen=True)
class Candidate:
    """本轮工具返回的候选；kind 只能是 merchants / products。"""

    kind: str
    id: int
    name: str

    def to_ref(self) -> dict[str, Any]:
        if self.kind == MERCHANTS:
            return {"id": self.id, "name": self.name}
        return {"id": self.id, "title": self.name}


@dataclass(frozen=True)
class _ListItem:
    """列表项；number 是显式序号（没有则为 None）。"""

    text: str
    number: int | None
    new_block: bool


class CandidateIndex:
    """只收本轮 search_merchants / search_products 成功返回的 ui 卡片。"""

    def __init__(self) -> None:
        self._items: dict[str, dict[int, Candidate]] = {
            MERCHANTS: {},
            PRODUCTS: {},
        }

    def add_tool_result(self, name: str, ui: Any) -> None:
        if not isinstance(ui, dict):
            return
        if name == _MERCHANT_SEARCH and ui.get("type") == MERCHANTS:
            self._add(MERCHANTS, ui.get("items"), "name")
        elif name == _PRODUCT_SEARCH and ui.get("type") == PRODUCTS:
            self._add(PRODUCTS, ui.get("items"), "title")

    def _add(self, kind: str, items: Any, label: str) -> None:
        if not isinstance(items, list):
            return
        for item in items:
            if not isinstance(item, dict):
                continue
            item_id = _as_int(item.get("id"))
            text = item.get(label)
            if item_id is None or item_id <= 0 or not isinstance(text, str):
                continue
            text = text.strip()
            if not text:
                continue
            # 按 id 去重；工具返回顺序不参与排序
            self._items[kind].setdefault(item_id, Candidate(kind, item_id, text))

    def candidates(self, kind: str) -> list[Candidate]:
        return list(self._items[kind].values())

    @property
    def has_candidates(self) -> bool:
        return any(self._items.values())


def build_reference_payload(
    reply: str,
    index: CandidateIndex,
    max_items: int = 5,
) -> tuple[dict[str, list[dict[str, Any]]], str] | None:
    """只从最终回复解析推荐顺序。

    返回 ``(payload, state)``：state 是 ``ok``（有可验证顺序）或 ``cleared``
    （出现了新的候选名单但解析不出顺序，写空引用 tombstone）。
    返回 None 表示本轮没有新名单，不写引用。
    """
    merchants = index.candidates(MERCHANTS)
    products = index.candidates(PRODUCTS)
    if not merchants and not products:
        return None

    # 列表符号、全角数字先在整段文本上归一化，再解析顺序
    reply = unicodedata.normalize("NFKC", reply or "")

    # 同名/包含关系无法判断时，整轮引用都不建；避免“明确候选 + 歧义候选”被当成唯一命中
    mentioned, ambiguous = _match(reply, merchants, products)
    if ambiguous:
        return _empty_payload(), "cleared"

    items = _list_items(reply)
    if items and not _numbering_valid(items):
        # 显式序号跳号、乱序或与无编号条目混排：数组位置对不上，清空
        return _empty_payload(), "cleared"

    if len(items) >= 2:
        ordered = _ordered_from_list(items, merchants, products)
        if ordered:
            # 同类列表重启编号，或同一块里各类型的序号不是 1..K：两个“第二家”
            if _kind_positions_invalid(items, ordered):
                return _empty_payload(), "cleared"
            return _payload(ordered, max_items), "ok"
        # 列表项里出现多个候选、否定项或没有候选，序号已经不可验证
        return _empty_payload(), "cleared"

    if len(items) == 1:
        hits, item_ambiguous = _match(items[0].text, merchants, products)
        if item_ambiguous:
            return _empty_payload(), "cleared"
        if len(hits) == 1 and not _negated(items[0].text):
            return _payload(hits, max_items), "ok"
        if len(hits) > 1:
            return _empty_payload(), "cleared"

    ordered, marker_invalid = _marker_sequence(reply, merchants, products)
    if marker_invalid:
        return _empty_payload(), "cleared"
    if ordered:
        return _payload(ordered, max_items), "ok"

    single = _single_recommendation(reply, merchants, products)
    if single is not None:
        return _payload([single], max_items), "ok"

    if len(mentioned) >= 2:
        # 只是并列提及（如「A、B、C 都不错」），不建立顺序引用
        return _empty_payload(), "cleared"
    return None


def payload_is_empty(payload: dict[str, list[dict[str, Any]]]) -> bool:
    return not payload.get(MERCHANTS) and not payload.get(PRODUCTS)


def _list_items(reply: str) -> list[_ListItem]:
    items: list[_ListItem] = []
    saw_item = False
    saw_break = False

    for line in reply.splitlines():
        text = line.strip()
        if not text:
            if saw_item:
                saw_break = True
            continue

        match = _NUMBERED.match(text)
        if match is not None:
            number = _as_int(match.group(1))
            if number is None and match.group(2):
                number = _circled_number(match.group(2))
            items.append(
                _ListItem(match.group(3).strip(), number, saw_item and saw_break)
            )
            saw_item = True
            saw_break = False
            continue

        match = _BULLET.match(text)
        if match is not None:
            items.append(
                _ListItem(match.group(1).strip(), None, saw_item and saw_break)
            )
            saw_item = True
            saw_break = False
            continue

        match = _CHINESE_NUMBERED.match(text)
        if match is not None:
            items.append(
                _ListItem(
                    match.group(2).strip(),
                    _chinese_number(match.group(1)),
                    saw_item and saw_break,
                )
            )
            saw_item = True
            saw_break = False
            continue

        match = _ORDINAL.match(text)
        if match is not None:
            item_text = match.group(2).strip()
            # 同一行还有别的显式序号（如“第一：Bravo，第二：Alpha”）：
            # 不当作单个列表项，交给 marker 序列按整行校验
            if _SAME_LINE_ORDINAL.search(item_text):
                if saw_item:
                    saw_break = True
                continue
            items.append(
                _ListItem(
                    item_text,
                    _ordinal_number(match.group(1)),
                    saw_item and saw_break,
                )
            )
            saw_item = True
            saw_break = False
            continue

        if saw_item:
            saw_break = True

    return [item for item in items if item.text]


def _numbering_valid(items: list[_ListItem]) -> bool:
    """显式序号必须从 1 开始连续；允许在空行/标题后另起一段 1..N。

    跳号、乱序、重复序号，或编号条目与无编号条目混排，都让数组位置不可信。
    """
    numbers = [item.number for item in items]
    if all(number is None for number in numbers):
        return True
    if any(number is None for number in numbers):
        return False

    expected = 1
    for item in items:
        number = item.number
        if number == expected:
            expected += 1
        elif number == 1 and item.new_block:
            # 新一段列表从 1 重新开始
            expected = 2
        else:
            return False
    return True


def _kind_positions_invalid(
    items: list[_ListItem], ordered: list[Candidate]
) -> bool:
    """同类列表重启编号，或同一段里某类型的序号不是 1..K 时，位置不可信。"""
    if all(item.number is None for item in items):
        return False

    block = 0
    kind_blocks: dict[str, set[int]] = {}
    block_numbers: dict[int, dict[str, list[int]]] = {}
    for index, item in enumerate(items):
        if index > 0 and item.number == 1 and item.new_block:
            block += 1
        candidate = ordered[index]
        kind_blocks.setdefault(candidate.kind, set()).add(block)
        block_numbers.setdefault(block, {}).setdefault(candidate.kind, []).append(
            item.number or 0
        )

    # 同一类出现在两个编号段：两个“第二家”，数组只能保留一个位置
    if any(len(blocks) > 1 for blocks in kind_blocks.values()):
        return True

    # 同一段里每类必须从 1 连续；例如 1.商家 2.套餐 3.商家，
    # 商家数组会压成两家，和原来的第 1/3 家对不上
    for kinds in block_numbers.values():
        for numbers in kinds.values():
            if numbers != list(range(1, len(numbers) + 1)):
                return True
    return False


def _ordered_from_list(
    items: list[_ListItem],
    merchants: list[Candidate],
    products: list[Candidate],
) -> list[Candidate] | None:
    ordered: list[Candidate] = []
    for item in items:
        # 否定项意味着序号里有「不推荐的第 N 家」，后续序号不可直接映射
        if _negated(item.text):
            return None
        hits, ambiguous = _match(item.text, merchants, products)
        if ambiguous or len(hits) != 1:
            return None
        ordered.append(hits[0])
    return ordered or None


def _marker_sequence(
    reply: str,
    merchants: list[Candidate],
    products: list[Candidate],
) -> tuple[list[Candidate] | None, bool]:
    """返回（有序候选, 是否应清空）。

    显式序号按 1..K 全局连续；未命中的序号也占位，不能因为候选没匹配上
    就把重复序号当成有效。每个类型的最终位置还必须和显式序号一致，
    避免「第一家 Alpha，第二个套餐 Lunch，第三家 Bravo」把 Bravo 压到第二位。
    """
    markers: list[tuple[int, str]] = []
    position = 0
    while position < len(reply):
        found = None
        for marker in _SEQUENCE_MARKERS:
            if reply.startswith(marker, position):
                if found is None or len(marker) > len(found):
                    found = marker
        if found is None:
            position += 1
            continue
        # 「不推荐」里的“推荐”不是顺序标记
        if position > 0 and reply[position - 1] in "不别勿非":
            position += 1
            continue
        markers.append((position, found))
        position += len(found)

    if not markers:
        return None, False

    entries: list[tuple[int | None, list[Candidate]]] = []
    for index, (start, marker) in enumerate(markers):
        end = markers[index + 1][0] if index + 1 < len(markers) else len(reply)
        clause = reply[start + len(marker) : end]
        hits, ambiguous = _match(clause, merchants, products)
        if ambiguous:
            return None, True
        if hits and _negated(clause):
            return None, True
        if len(hits) > 1:
            return None, True
        entries.append((_explicit_ordinal(marker), hits))

    explicit_numbers = [number for number, _ in entries if number is not None]
    if explicit_numbers:
        # 只有“第二家是哪家？”这类没有候选的序号：不当作候选名单
        if not any(hits for _, hits in entries):
            return None, False
        # 未命中的显式序号也要占位，否则 1、2、Unknown、2 会被误判成 1、2
        if explicit_numbers != list(range(1, len(explicit_numbers) + 1)):
            return None, True
        # 显式序号与顺序词混排时，顺序词子句不能再带候选
        if any(number is None and hits for number, hits in entries):
            return None, True

        clauses = [
            (number, hits[0])
            for number, hits in entries
            if number is not None and hits
        ]
        if not clauses:
            return None, False

        # 每个类型的压缩位置必须等于显式序号；否则「第三家」会被放到第二位
        per_kind: dict[str, list[int]] = {}
        for number, candidate in clauses:
            per_kind.setdefault(candidate.kind, []).append(number)
        for numbers in per_kind.values():
            if numbers != list(range(1, len(numbers) + 1)):
                return None, True

        return [candidate for _, candidate in clauses], False

    # 没有显式序号：全是顺序词，按出现顺序；单个候选交给单推荐
    clauses = [hits[0] for _, hits in entries if hits]
    if not clauses:
        return None, False
    if len(clauses) == 1:
        return None, False
    return clauses, False


def _single_recommendation(
    reply: str,
    merchants: list[Candidate],
    products: list[Candidate],
) -> Candidate | None:
    found: list[Candidate] = []
    for clause in _CLAUSE_SPLIT.split(reply):
        if not clause or _negated(clause):
            continue
        hits, ambiguous = _match(clause, merchants, products)
        if ambiguous:
            return None
        if len(hits) == 1 and any(word in clause for word in _RECOMMEND_WORDS):
            found.append(hits[0])
    distinct = _distinct(found)
    return distinct[0] if len(distinct) == 1 else None


def _match(
    text: str,
    merchants: list[Candidate],
    products: list[Candidate],
) -> tuple[list[Candidate], bool]:
    """返回（命中候选, 是否存在歧义命中）。

    歧义命中指：命中了同名不同 id，或命中短名但短名是另一个候选名的真子串。
    这类命中会被丢弃，但调用方必须知道它存在——否则「Alpha + 歧义的 Bravo」
    会被误当成「只命中 Alpha」。
    """
    candidates = list(merchants) + list(products)
    normalized = _normalize(text)
    if not normalized:
        return [], False

    names = {
        (candidate.kind, candidate.id): _normalize(candidate.name)
        for candidate in candidates
    }
    names = {key: value for key, value in names.items() if value}
    if not names:
        return [], False

    spans: list[tuple[int, int, Candidate]] = []
    for candidate in candidates:
        needle = names.get((candidate.kind, candidate.id))
        if not needle:
            continue
        start = 0
        while True:
            position = normalized.find(needle, start)
            if position < 0:
                break
            spans.append((position, position + len(needle), candidate))
            start = position + 1

    # 长名优先：同一位置先占长名，短名不会重复命中「海底捞火锅」里的「海底捞」
    spans.sort(key=lambda span: (span[0], -(span[1] - span[0])))
    accepted: list[tuple[int, int, Candidate]] = []
    for span in spans:
        if all(span[1] <= other[0] or span[0] >= other[1] for other in accepted):
            accepted.append(span)
    accepted.sort(key=lambda span: span[0])

    filtered: list[tuple[int, int, Candidate]] = []
    ambiguous_found = False
    for span in accepted:
        candidate = span[2]
        name = names[(candidate.kind, candidate.id)]
        # 同名不同 id，或短名是另一个候选名的真子串：无法判断指哪一个
        ambiguous = False
        for other in candidates:
            if other is candidate:
                continue
            other_name = names.get((other.kind, other.id), "")
            if other_name == name or (
                len(other_name) > len(name) and name in other_name
            ):
                ambiguous = True
                break
        if ambiguous:
            ambiguous_found = True
            continue
        filtered.append(span)

    return _distinct([span[2] for span in filtered]), ambiguous_found


def _distinct(candidates: Iterable[Candidate]) -> list[Candidate]:
    seen: set[int] = set()
    result: list[Candidate] = []
    for candidate in candidates:
        key = (candidate.kind, candidate.id)
        if key in seen:
            continue
        seen.add(key)
        result.append(candidate)
    return result


def _payload(
    ordered: list[Candidate],
    max_items: int,
) -> dict[str, list[dict[str, Any]]]:
    payload: dict[str, list[dict[str, Any]]] = {MERCHANTS: [], PRODUCTS: []}
    for candidate in ordered:
        target = payload[candidate.kind]
        if len(target) >= max_items:
            continue
        target.append(candidate.to_ref())
    return payload


def _empty_payload() -> dict[str, list[dict[str, Any]]]:
    return {MERCHANTS: [], PRODUCTS: []}


def _normalize(text: str) -> str:
    return _STRIP.sub("", unicodedata.normalize("NFKC", text or "").casefold())


def _negated(text: str) -> bool:
    return bool(_NEGATION.search(text))


_EXPLICIT_ORDINAL_NUMBERS = {
    "第一": 1,
    "第二": 2,
    "第三": 3,
    "第四": 4,
    "第五": 5,
}


def _explicit_ordinal(marker: str) -> int | None:
    return _EXPLICIT_ORDINAL_NUMBERS.get(marker)


_CN_DIGITS = {
    "一": 1,
    "二": 2,
    "三": 3,
    "四": 4,
    "五": 5,
    "六": 6,
    "七": 7,
    "八": 8,
    "九": 9,
    "十": 10,
}


def _chinese_number(value: str) -> int | None:
    text = (value or "").strip()
    if not text:
        return None
    if text.isdigit():
        return int(text)
    if text == "十":
        return 10
    if "十" in text:
        left, _, right = text.partition("十")
        tens = _CN_DIGITS.get(left, 0) if left else 1
        ones = _CN_DIGITS.get(right, 0) if right else 0
        if not tens:
            return None
        return tens * 10 + ones
    return _CN_DIGITS.get(text)


def _ordinal_number(marker: str) -> int | None:
    """「第一」「第 2 家」有显式序号；「首先」「最后」只表示顺序词，不算序号。"""
    text = (marker or "").replace(" ", "")
    if not text.startswith("第"):
        return None
    value = text[1:]
    if value.endswith(("家", "个")):
        value = value[:-1]
    return _chinese_number(value)


def _circled_number(value: str) -> int | None:
    if len(value) != 1:
        return None
    code = ord(value)
    if 0x2460 <= code <= 0x2473:
        return code - 0x2460 + 1
    return None


def _as_int(value: Any) -> int | None:
    if value is None or isinstance(value, bool):
        return None
    try:
        return int(value)
    except (TypeError, ValueError):
        return None
