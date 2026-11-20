from __future__ import annotations

import json
import logging
from dataclasses import dataclass
from typing import Any

from redis.asyncio import Redis

from .references import MERCHANTS, PRODUCTS

logger = logging.getLogger(__name__)

# 新 version 严格大于当前 version 才写入；TTL 只在接受写入时刷新。
# 旧轮晚到（version 小）会被忽略，新轮先写后旧轮也覆盖不了。
_WRITE_IF_NEWER = """
local current = tonumber(redis.call('HGET', KEYS[1], 'version'))
local incoming = tonumber(ARGV[1])
if current and incoming and current >= incoming then
  return 0
end
redis.call('HSET', KEYS[1],
  'version', ARGV[1],
  'payload', ARGV[2],
  'state', ARGV[3])
redis.call('EXPIRE', KEYS[1], ARGV[4])
return 1
"""


@dataclass(frozen=True)
class ReferenceSnapshot:
    version: int
    payload: dict[str, list[dict[str, Any]]]
    state: str


class ReferenceStore:
    """会话级推荐引用：key ``agent:refs:{conversationId}``，TTL 2 小时。

    只存 id + 名称/标题，不落库；写入失败只记 warn，不影响已生成的回答。
    """

    def __init__(
        self,
        redis: Redis,
        ttl_seconds: int = 7200,
        max_items: int = 5,
    ) -> None:
        self._redis = redis
        self._ttl_seconds = max(1, int(ttl_seconds))
        self._max_items = max(1, int(max_items))

    async def read(self, conversation_id: int) -> ReferenceSnapshot | None:
        key = _key(conversation_id)
        try:
            raw = await self._redis.hgetall(key)
        except Exception:
            logger.warning(
                "Redis unavailable, skip agent references read conversation_id=%s",
                conversation_id,
                exc_info=True,
            )
            return None
        if not raw:
            return None

        version = _as_int(raw.get("version"))
        if version is None or version <= 0:
            return None
        state = str(raw.get("state") or "")
        payload = _parse_payload(raw.get("payload"), self._max_items)
        return ReferenceSnapshot(version=version, payload=payload, state=state)

    async def write(
        self,
        conversation_id: int,
        version: int,
        payload: dict[str, list[dict[str, Any]]],
        state: str,
    ) -> bool:
        key = _key(conversation_id)
        body = _payload_json(payload, self._max_items)
        try:
            accepted = await self._redis.eval(
                _WRITE_IF_NEWER,
                1,
                key,
                int(version),
                body,
                state,
                self._ttl_seconds,
            )
        except Exception:
            logger.warning(
                "Failed to write agent references conversation_id=%s version=%s",
                conversation_id,
                version,
                exc_info=True,
            )
            return False
        if int(accepted) != 1:
            logger.info(
                "Ignored stale agent references conversation_id=%s version=%s",
                conversation_id,
                version,
            )
            return False
        return True


def _key(conversation_id: int) -> str:
    return f"agent:refs:{int(conversation_id)}"


def _payload_json(
    payload: dict[str, list[dict[str, Any]]], max_items: int
) -> str:
    clean = {
        MERCHANTS: _clean_refs(payload.get(MERCHANTS), "name", max_items),
        PRODUCTS: _clean_refs(payload.get(PRODUCTS), "title", max_items),
    }
    return json.dumps(clean, ensure_ascii=False, separators=(",", ":"))


def _parse_payload(
    raw: Any, max_items: int
) -> dict[str, list[dict[str, Any]]]:
    if not raw or not isinstance(raw, str):
        return {MERCHANTS: [], PRODUCTS: []}
    try:
        data = json.loads(raw)
    except (TypeError, ValueError):
        logger.warning("Invalid stored agent references payload")
        return {MERCHANTS: [], PRODUCTS: []}
    if not isinstance(data, dict):
        return {MERCHANTS: [], PRODUCTS: []}
    return {
        MERCHANTS: _clean_refs(data.get(MERCHANTS), "name", max_items),
        PRODUCTS: _clean_refs(data.get(PRODUCTS), "title", max_items),
    }


def _clean_refs(
    items: Any, label: str, max_items: int
) -> list[dict[str, Any]]:
    if not isinstance(items, list):
        return []
    result: list[dict[str, Any]] = []
    for item in items:
        if not isinstance(item, dict):
            continue
        item_id = _as_int(item.get("id"))
        text = item.get(label)
        if item_id is None or item_id <= 0 or not isinstance(text, str):
            continue
        text = text.strip()[:200]
        if not text:
            continue
        result.append({"id": item_id, label: text})
        if len(result) >= max_items:
            break
    return result


def _as_int(value: Any) -> int | None:
    if value is None or isinstance(value, bool):
        return None
    try:
        return int(value)
    except (TypeError, ValueError):
        return None
