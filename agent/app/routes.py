from __future__ import annotations

import asyncio
import json
import logging
from datetime import datetime
from typing import Any

from fastapi import APIRouter, Depends, Request
from fastapi.responses import JSONResponse, Response, StreamingResponse

from .chat_service import ChatService, PreparedChat
from .errors import AgentError, ClientDisconnected
from .trace import trace_id_var

logger = logging.getLogger(__name__)

router = APIRouter(prefix="/api/agent")


async def require_user(request: Request) -> int:
    return await request.app.state.authenticator.user_id(request)


@router.get("/health")
async def health(request: Request) -> JSONResponse:
    return JSONResponse(
        content={
            "code": 0,
            "message": "ok",
            "data": {"service": "agent", "model": request.app.state.settings.llm_model},
            "traceId": trace_id_var.get(),
        }
    )


@router.post("/chat")
async def chat(request: Request, user_id: int = Depends(require_user)) -> Response:
    payload = await _read_json(request)
    conversation_id = _optional_int(payload.get("conversationId"), "conversationId")

    try:
        prepared = await request.app.state.chat_service.prepare(
            request, user_id, conversation_id, payload.get("message")
        )
    except ClientDisconnected:
        logger.info("Client disconnected before model completed user_id=%s", user_id)
        return Response(status_code=499)

    if await request.is_disconnected():
        return Response(status_code=499)

    return StreamingResponse(
        _event_stream(request, prepared),
        media_type="text/event-stream",
        headers={
            "Cache-Control": "no-cache",
            "Connection": "keep-alive",
            "X-Accel-Buffering": "no",
        },
    )


@router.get("/conversations")
async def conversations(request: Request, user_id: int = Depends(require_user)) -> JSONResponse:
    rows = await asyncio.to_thread(
        request.app.state.conversations.recent, user_id, 20
    )
    data = [
        {
            "id": int(row["id"]),
            "title": row["title"],
            "createdAt": _iso(row["created_at"]),
            "updatedAt": _iso(row["updated_at"]),
        }
        for row in rows
    ]
    return JSONResponse(content=_ok(request, data))


@router.get("/conversations/{conversation_id}")
async def conversation_detail(
    request: Request,
    conversation_id: int,
    user_id: int = Depends(require_user),
) -> JSONResponse:
    service = request.app.state.conversations
    conversation = await asyncio.to_thread(
        service.require_owned, user_id, conversation_id
    )
    rows = await asyncio.to_thread(service.messages, conversation_id)
    data = {
        "id": int(conversation["id"]),
        "title": conversation["title"],
        "messages": [
            {
                "id": int(row["id"]),
                "role": row["role"],
                "content": row["content"],
                "createdAt": _iso(row["created_at"]),
            }
            for row in rows
        ],
    }
    return JSONResponse(content=_ok(request, data))


async def _read_json(request: Request) -> dict[str, Any]:
    try:
        payload = await request.json()
    except (json.JSONDecodeError, UnicodeDecodeError):
        raise AgentError.bad_request("请求参数不正确") from None
    if not isinstance(payload, dict):
        raise AgentError.bad_request("请求参数不正确")
    return payload


def _optional_int(value: Any, name: str) -> int | None:
    if value is None:
        return None
    if isinstance(value, bool) or not isinstance(value, int):
        raise AgentError.bad_request(f"{name} 必须是整数")
    return value


def _ok(request: Request, data: Any) -> dict[str, Any]:
    return {
        "code": 0,
        "message": "ok",
        "data": data,
        "traceId": getattr(request.state, "trace_id", None),
    }


async def _event_stream(request: Request, prepared: PreparedChat):
    meta = _sse(
        "meta",
        {
            "conversationId": prepared.conversation_id,
            # 契约：messageId 是本轮 user 消息，assistant 消息不回传给前端
            "messageId": prepared.user_message_id,
        },
    )
    message = _sse("message", {"content": prepared.content})
    done = _sse(
        "done",
        {
            "usage": {
                "promptTokens": prepared.usage.prompt_tokens,
                "completionTokens": prepared.usage.completion_tokens,
                "totalTokens": prepared.usage.total_tokens,
            }
        },
    )
    error = _sse("error", {"code": 1000, "message": "回复生成中断"})

    try:
        if await request.is_disconnected():
            return
        yield meta
        if await request.is_disconnected():
            return
        yield message
        if await request.is_disconnected():
            return
        yield done
    except asyncio.CancelledError:
        raise
    except Exception:
        logger.exception("SSE write failed")
        try:
            yield error
        except Exception:
            pass


def _sse(event: str, data: dict[str, Any]) -> str:
    return f"event: {event}\ndata: {json.dumps(data, ensure_ascii=False)}\n\n"


def _iso(value: Any) -> str | None:
    if isinstance(value, datetime):
        return value.strftime("%Y-%m-%dT%H:%M:%S")
    return value
