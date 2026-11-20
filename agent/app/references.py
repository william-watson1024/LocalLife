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

# 行首列表项：1. / （1） / 一、 / 项目符号 / 第2家；允许 Markdown 粗体/标题前缀
_LINE_ITEM = re.compile(
    r"^[ \t]*(?:[*_~`>#]+[ \t]*)*(?:"
    r"(?P<numbered>[（(]?(?P<arabic>\d{1,2})[)）.、．])"
    r"|(?P<cnnum>[一二三四五六七八九十]{1,2})[、.．]"
    r"|(?P<bullet>[-*•·▪◦][ \t]+)"
    r"|(?P<ordinal>第\s*(?P<ordinal_num>\d{1,2}|[一二三四五六七八九十]{1,2})"
    r"(?!\d)\s*[家个]?)"
    r")[ \t]*(?:\*\*|__)?[ \t]*"
)

# 行内显式序号：第二家 / 第2个 / 第 3
_INLINE_ORDINAL = re.compile(
    r"第\s*(?P<num>\d{1,2}|[一二三四五六七八九十]{1,2})(?!\d)\s*[家个]?"
)

# 只有顺序词、没有显式数字的 marker
_MARKER_TOKEN = re.compile(r"首选|首推|首先|推荐|其次|再次|接着|然后|最后")

_CLAUSE_SPLIT = re.compile(r"[，,。；;！!？?\n]+")
_NEGATION = re.compile(
    r"不推荐|不建议|不选|不考虑|不太行|不怎么样|不划算|避雷|踩雷|还不如"
    r"|不要(?!错过)|别去|别选"
    r"|仅作对比|只作对比|仅供对比|仅做对比|只做对比|仅供比较"
    r"|(?:仅|只)(?:用)?作?价格对比|仅供价格对比|仅用于价格对比|价格对比用|用于价格对比"
    r"|仅对比|只对比|不作推荐|不构成推荐"
)
# 标题/前言层面的否定或“仅对比”，不能因为列表项本身编号正常就当成推荐。
# “仅供参考”是常见报价免责声明，不在这里拦截。
_NON_RECOMMENDATION_CONTEXT = re.compile(
    r"(?:以下|上述|上面|这些|全部|都)[^。\n]{0,16}(?:不推荐|不建议)"
    r"|仅作对比|只作对比|仅供对比|仅做对比|只做对比|仅供比较"
    r"|(?:仅|只)(?:用)?作?价格对比|仅供价格对比|仅用于价格对比|价格对比用|用于价格对比"
    r"|仅对比|只对比|不作推荐|不构成推荐"
    r"|^[ \t]*不推荐[：:，,。]?\s*$",
    re.MULTILINE,
)
# 列表前的否定前缀；不要用全量 _NEGATION，避免“不要忘记预订”这类提醒误伤
_NEGATIVE_PREFIX = re.compile(
    r"不推荐|不建议|不选|不考虑|别去|别选|不去|不要选|不要考虑"
)
# ①② 这类圈号在 NFKC 后会变成不带分隔符的数字，需要先转成 1. 再归一化
_CIRCLED_LINE = re.compile(r"(?m)^([ \t]*)([①-⑳])")
# 空行是段落边界：列表项之后的“另外还有…”不应参与该条候选匹配
_BLANK_LINE = re.compile(r"\n[ \t]*\n")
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
class _Token:
    """回复里的一个序号位置；number 为 None 表示只有顺序词/项目符号。"""

    start: int
    end: int
    number: int | None
    line: int
    marker: str | None = None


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

    先从整条回复提取所有显式序号（分行、同行、中文、阿拉伯数字统一处理），
    再做序号连续性和按类型位置校验；解析不出就写空引用 tombstone。
    """
    merchants = index.candidates(MERCHANTS)
    products = index.candidates(PRODUCTS)
    if not merchants and not products:
        return None

    # 圈号先转成 1.，否则 NFKC 会变成“1 Alpha”而丢掉列表标记
    reply = _prepare_reply(reply or "")
    reply = unicodedata.normalize("NFKC", reply)

    # 同名/包含关系无法判断时，整轮引用都不建；避免“明确候选 + 歧义候选”被当成唯一命中
    mentioned, ambiguous = _match(reply, merchants, products)
    if ambiguous:
        return _empty_payload(), "cleared"

    # 标题/前言/免责声明层面的明确否定或“仅对比”：没有 token 时也要拦
    if _NON_RECOMMENDATION_CONTEXT.search(reply):
        return _empty_payload(), "cleared"

    ordered, invalid = _parse_ordered(reply, merchants, products)
    if invalid:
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


def _prepare_reply(reply: str) -> str:
    """把行首圈号转成普通编号，避免 NFKC 后失去分隔符。"""

    def replace(match: re.Match[str]) -> str:
        number = ord(match.group(2)) - 0x2460 + 1
        return f"{match.group(1)}{number}. "

    return _CIRCLED_LINE.sub(replace, reply)


def _parse_ordered(
    reply: str,
    merchants: list[Candidate],
    products: list[Candidate],
) -> tuple[list[Candidate] | None, bool]:
    """返回（有序候选, 是否应清空）。

    有显式序号时：
    - 未命中的序号也占位，序号必须按段落 1..K 连续；
    - 同一段里每个类型的压缩位置必须等于显式序号；
    - 同类在两段里重启编号（两个“第二家”）清空。
    没有显式序号时：顺序词/项目符号按出现顺序。
    """
    tokens = _tokens(reply)
    if not tokens:
        return None, False

    # 标题/前言明确否定，且首个位置是列表项（编号/项目符号/第N家）：
    # 「不建议去第一家 Alpha…」「不建议选择：\n1. …」整轮不建引用。
    # 首个位置是「推荐」这类正向 marker 时不清空，避免误杀
    # 「不推荐 Unknown，推荐 Alpha」。
    first = tokens[0]
    prefix = reply[: first.start]
    if prefix and _NEGATIVE_PREFIX.search(prefix):
        prefix_hits, _ = _match(prefix, merchants, products)
        first_is_list_item = first.number is not None or first.marker is None
        if not prefix_hits and first_is_list_item:
            return None, True

    entries: list[tuple[_Token, Candidate | None]] = []
    for index, token in enumerate(tokens):
        limit = tokens[index + 1].start if index + 1 < len(tokens) else len(reply)
        clause_end = _blank_line_start(reply, token.end, limit)
        clause = reply[token.end : clause_end]
        hits, ambiguous = _match(clause, merchants, products)
        if ambiguous:
            return None, True
        if hits and _negated(clause):
            return None, True
        if len(hits) > 1:
            return None, True
        entries.append((token, hits[0] if hits else None))

    explicit = [entry for entry in entries if entry[0].number is not None]
    if explicit:
        # 只有“第二家是哪家？”这类没有候选的序号：不当作候选名单
        if not any(candidate is not None for _, candidate in entries):
            return None, False
        # 有显式序号时，未编号的 marker/项目符号不能再带候选
        if any(
            token.number is None and candidate is not None
            for token, candidate in entries
        ):
            return None, True

        sections: list[list[tuple[int, Candidate | None]]] = []
        current: list[tuple[int, Candidate | None]] = []
        previous_line: int | None = None
        for token, candidate in explicit:
            number = token.number
            if (
                current
                and number == 1
                and previous_line is not None
                and token.line > previous_line + 1
            ):
                sections.append(current)
                current = []
            current.append((number, candidate))
            previous_line = token.line
        if current:
            sections.append(current)

        ordered: list[Candidate] = []
        kind_sections: dict[str, set[int]] = {}
        for section_index, section in enumerate(sections):
            numbers = [number for number, _ in section]
            if numbers != list(range(1, len(numbers) + 1)):
                return None, True
            per_kind: dict[str, list[int]] = {}
            for number, candidate in section:
                if candidate is None:
                    continue
                per_kind.setdefault(candidate.kind, []).append(number)
                ordered.append(candidate)
                kind_sections.setdefault(candidate.kind, set()).add(section_index)
            for kind_numbers in per_kind.values():
                if kind_numbers != list(range(1, len(kind_numbers) + 1)):
                    return None, True

        # 同类出现在两个编号段：两个“第二家”，数组只能保留一个位置
        if any(len(seen) > 1 for seen in kind_sections.values()):
            return None, True
        if not ordered:
            return None, False
        return ordered, False

    # 没有显式序号：顺序词/项目符号按出现顺序
    candidates = [
        (token, candidate)
        for token, candidate in entries
        if candidate is not None
    ]
    if not candidates:
        return None, False
    if len(candidates) == 1:
        token, candidate = candidates[0]
        # 单个“其次/最后”这类顺序词不是完整推荐，交回单推荐规则
        if (
            token.number is None
            and token.marker is not None
            and token.marker not in _RECOMMEND_WORDS
        ):
            return None, False
        return [candidate], False
    return [candidate for _, candidate in candidates], False


def _blank_line_start(reply: str, start: int, end: int) -> int:
    match = _BLANK_LINE.search(reply, start, end)
    return match.start() if match is not None else end


def _tokens(reply: str) -> list[_Token]:
    tokens: list[_Token] = []
    offset = 0
    for line_number, raw in enumerate(reply.splitlines(keepends=True)):
        content = raw.rstrip("\r\n")
        tokens.extend(_line_tokens(content, offset, line_number))
        offset += len(raw)
    return tokens


def _line_tokens(content: str, offset: int, line: int) -> list[_Token]:
    match = _LINE_ITEM.match(content)
    tokens: list[_Token] = []
    rest_start = 0

    if match is not None:
        number = _line_item_number(match)
        if number is not None or match.group("bullet") is not None:
            tokens.append(
                _Token(offset + match.start(), offset + match.end(), number, line)
            )
            rest_start = match.end()

    # 行首条目之后允许同一行续写显式序号，如「第二：Cedar，第三：Unknown」
    for inline in _INLINE_ORDINAL.finditer(content, rest_start):
        inline_number = _chinese_number(inline.group("num"))
        if inline_number is None:
            continue
        tokens.append(
            _Token(
                offset + inline.start(),
                offset + inline.end(),
                inline_number,
                line,
            )
        )

    # 行首不是列表项时，才把顺序词当作独立位置；列表项正文里的“推荐”只是正文
    if match is None:
        for marker in _MARKER_TOKEN.finditer(content):
            if (
                marker.group(0) == "推荐"
                and marker.start() > 0
                and content[marker.start() - 1] in "不别勿非"
            ):
                continue
            tokens.append(
                _Token(
                    offset + marker.start(),
                    offset + marker.end(),
                    None,
                    line,
                    marker.group(0),
                )
            )

    tokens.sort(key=lambda token: token.start)
    return tokens


def _line_item_number(match: re.Match[str]) -> int | None:
    if match.group("arabic") is not None:
        return int(match.group("arabic"))
    if match.group("cnnum") is not None:
        return _chinese_number(match.group("cnnum"))
    if match.group("ordinal_num") is not None:
        return _chinese_number(match.group("ordinal_num"))
    return None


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
    seen: set[tuple[str, int]] = set()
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


def _as_int(value: Any) -> int | None:
    if value is None or isinstance(value, bool):
        return None
    try:
        return int(value)
    except (TypeError, ValueError):
        return None
