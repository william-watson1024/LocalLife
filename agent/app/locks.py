from __future__ import annotations

import logging
import uuid

from redis.asyncio import Redis

logger = logging.getLogger(__name__)

# Only delete the lock if we still own it; otherwise a slow request could
# delete a lock acquired by the next request after our TTL expired.
_RELEASE = """
if redis.call('GET', KEYS[1]) == ARGV[1] then
  return redis.call('DEL', KEYS[1])
end
return 0
"""


class ConversationLocks:
    """同一会话同时只允许一轮生成；用 Redis 把串行化放在多进程之外。"""

    def __init__(self, redis: Redis, ttl_seconds: int = 60) -> None:
        self._redis = redis
        self._ttl_seconds = ttl_seconds

    async def acquire(self, conversation_id: int) -> str | None:
        """Return a token when acquired, None when another turn holds the lock.

        A Redis outage returns an empty token: the request proceeds without a lock
        rather than turning a transient Redis issue into a chat outage.
        """
        key = self._key(conversation_id)
        token = uuid.uuid4().hex
        try:
            acquired = await self._redis.set(
                key,
                token,
                nx=True,
                ex=self._ttl_seconds,
            )
        except Exception:
            logger.warning(
                "Redis unavailable, skip conversation lock conversation_id=%s",
                conversation_id,
                exc_info=True,
            )
            return ""
        return token if acquired else None

    async def release(self, conversation_id: int, token: str) -> None:
        if not token:
            return
        try:
            await self._redis.eval(_RELEASE, 1, self._key(conversation_id), token)
        except Exception:
            logger.warning(
                "Failed to release conversation lock conversation_id=%s",
                conversation_id,
                exc_info=True,
            )

    @staticmethod
    def _key(conversation_id: int) -> str:
        return f"agent:conv-lock:{conversation_id}"
