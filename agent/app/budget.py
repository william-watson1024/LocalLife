from __future__ import annotations

import logging
from datetime import datetime, time

from redis.asyncio import Redis

from .config import Settings

logger = logging.getLogger(__name__)

# INCRBY + 缺失 TTL 时补到当天 23:59:59；首次写入和过期时间在同一次 Lua 里完成
_ADD_WITH_TTL = """
local current = redis.call('INCRBY', KEYS[1], ARGV[1])
if redis.call('TTL', KEYS[1]) < 0 then
  redis.call('EXPIREAT', KEYS[1], ARGV[2])
end
return current
"""


class DailyTokenBudget:
    """按用户、按自然日累计模型 token。

    key 为 ``agent:tokens:{userId}:{YYYYMMDD}``，TTL 到当天 23:59:59。
    预算只存 Redis，不落库；Redis 异常时和限流一样 fail-open，只记 warn。
    """

    def __init__(self, settings: Settings, redis: Redis) -> None:
        self._settings = settings
        self._redis = redis

    async def remaining(self, user_id: int) -> int | None:
        """剩余额度；None 表示未启用或 Redis 不可用（放行）。"""
        budget = self._settings.daily_token_budget
        if budget <= 0:
            return None

        key = _budget_key(user_id)
        try:
            raw = await self._redis.get(key)
        except Exception as exc:  # noqa: BLE001 - 预算不能阻断聊天
            logger.warning(
                "Redis unavailable, skip agent token budget check user_id=%s type=%s",
                user_id,
                type(exc).__name__,
            )
            return None
        try:
            used = int(raw) if raw else 0
        except (TypeError, ValueError):
            used = 0
        return budget - used

    async def add(self, user_id: int, tokens: int) -> int | None:
        """累加一次模型调用的 usage；返回累计后的剩余额度。

        返回 None 表示未启用、token 为 0 或 Redis 写入失败（放行）。
        """
        budget = self._settings.daily_token_budget
        if budget <= 0 or tokens <= 0:
            return None

        key = _budget_key(user_id)
        try:
            cumulative = int(
                await self._redis.eval(
                    _ADD_WITH_TTL,
                    1,
                    key,
                    int(tokens),
                    _end_of_day_epoch(),
                )
            )
        except Exception as exc:  # noqa: BLE001 - 预算不能阻断聊天
            logger.warning(
                "Redis unavailable, skip agent token budget add user_id=%s type=%s",
                user_id,
                type(exc).__name__,
            )
            return None
        return budget - cumulative


def _budget_key(user_id: int) -> str:
    return f"agent:tokens:{user_id}:{datetime.now():%Y%m%d}"


def _end_of_day_epoch() -> int:
    """当天 23:59:59 的 Unix 秒；用本机时区，和业务日期一致。"""
    now = datetime.now()
    end = datetime.combine(now.date(), time(23, 59, 59))
    epoch = int(end.timestamp())
    return max(epoch, int(now.timestamp()) + 1)
