from __future__ import annotations

import logging

from redis.asyncio import Redis

from .config import Settings
from .errors import AgentError

logger = logging.getLogger(__name__)

# INCR + 首次设置 TTL，保证计数器和过期时间原子写入
_INCR_WITH_TTL = """
local current = redis.call('INCR', KEYS[1])
if tonumber(current) == 1 then
  redis.call('EXPIRE', KEYS[1], ARGV[1])
end
return current
"""


class RateLimiter:
    """固定窗口：从首条有效请求起 3600 秒内最多 20 条，提示 TTL 与恢复时间一致。"""

    def __init__(self, settings: Settings, redis: Redis) -> None:
        self._settings = settings
        self._redis = redis

    async def acquire(self, user_id: int) -> None:
        limit = self._settings.rate_limit_per_hour
        if limit <= 0:
            return

        # 固定窗口从首条请求开始，key 不带小时桶，TTL 就是真实的恢复倒计时
        key = f"agent:rate:{user_id}"
        try:
            current = int(await self._redis.eval(_INCR_WITH_TTL, 1, key, 3600))
        except Exception:
            # 限流是附加层：Redis 挂了放行，不能让聊天整体不可用
            logger.warning("Redis unavailable, skip agent rate limit user_id=%s", user_id, exc_info=True)
            return

        if current > limit:
            ttl = await self._ttl(key)
            raise AgentError.too_many_requests(f"对话过于频繁，请 {ttl} 秒后再试")

    async def _ttl(self, key: str) -> int:
        try:
            ttl = int(await self._redis.ttl(key))
            if ttl > 0:
                return ttl
        except Exception:
            pass
        return 3600

    async def close(self) -> None:
        await self._redis.aclose()


class ActionConfirmLimiter:
    """确认接口固定窗口限流：每人每分钟默认 10 次。

    与聊天限流共用同一条 Redis 连接；Redis 不可用时放行，不能让确认整体不可用。
    """

    def __init__(self, settings: Settings, redis: Redis) -> None:
        self._settings = settings
        self._redis = redis

    async def acquire(self, user_id: int) -> None:
        limit = self._settings.action_confirm_per_minute
        if limit <= 0:
            return

        key = f"agent:action:confirm:{user_id}"
        try:
            current = int(await self._redis.eval(_INCR_WITH_TTL, 1, key, 60))
        except Exception:
            logger.warning(
                "Redis unavailable, skip action confirm rate limit user_id=%s",
                user_id,
                exc_info=True,
            )
            return

        if current > limit:
            ttl = await self._ttl(key)
            raise AgentError.too_many_requests(f"确认过于频繁，请 {ttl} 秒后再试")

    async def _ttl(self, key: str) -> int:
        try:
            ttl = int(await self._redis.ttl(key))
            if ttl > 0:
                return ttl
        except Exception:
            pass
        return 60
