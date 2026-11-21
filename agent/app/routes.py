from __future__ import annotations

import asyncio
import json
import logging
import uuid
from datetime import datetime
from typing import Any

from fastapi import APIRouter, Depends, Request
from fastapi.responses import JSONResponse, Response, StreamingResponse
from starlette.background import BackgroundTask

from .auth import AuthContext
from .chat_service import ChatService, PreparedTurn
from .errors import AgentError, ClientDisconnected
from .message_cards import clean_message_cards
from .trace import trace_id_var

logger = logging.getLogger(__name__)

router = APIRouter(prefix="/api/agent")


async def require_auth(request: Request) -> AuthContext:
    return await request.app.state.authenticator.authenticate(request)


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
async def chat(
    request: Request, auth: AuthContext = Depends(require_auth)
) -> Response:
    payload = await _read_json(request)
    conversation_id = _optional_int(payload.get("conversationId"), "conversationId")

    service: ChatService = request.app.state.chat_service
    try:
        prepared = await service.prepare(
            request, auth, conversation_id, payload.get("message")
        )
    except ClientDisconnected:
        logger.info("Client disconnected before model completed user_id=%s", auth.user_id)
        return Response(status_code=499)

    # begin 成功、首帧前断开：控制器用 owner token 释放，不等 TTL
    if await request.is_disconnected():
        await service.discard(prepared)
        return Response(status_code=499)

    try:
        return StreamingResponse(
            _event_stream(service, request, prepared),
            media_type="text/event-stream",
            headers={
                "Cache-Control": "no-cache",
                "Connection": "keep-alive",
                "X-Accel-Buffering": "no",
            },
            # 生成器可能一帧都没开始就被取消；BackgroundTask 仍会按 owner token 兜底释放
            background=BackgroundTask(service.discard, prepared),
        )
    except Exception:
        await service.discard(prepared)
        raise


@router.get("/conversations")
async def conversations(
    request: Request, auth: AuthContext = Depends(require_auth)
) -> JSONResponse:
    rows = await asyncio.to_thread(
        request.app.state.conversations.recent, auth.user_id, 20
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
    auth: AuthContext = Depends(require_auth),
) -> JSONResponse:
    service = request.app.state.conversations
    conversation = await asyncio.to_thread(
        service.require_owned, auth.user_id, conversation_id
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
                "cards": clean_message_cards(row.get("cards_json")),
            }
            for row in rows
        ],
    }
    return JSONResponse(content=_ok(request, data))


# ---- 待确认动作：模型只能 prepare，确认/取消只能由用户点击触发 ----
@router.post("/actions/{action_id}/confirm")
async def confirm_action(
    request: Request,
    action_id: str,
    auth: AuthContext = Depends(require_auth),
) -> JSONResponse:
    data = await request.app.state.actions.confirm(
        auth.user_id, _action_id(action_id), auth.token
    )
    return JSONResponse(content=_ok(request, data))


@router.post("/actions/{action_id}/cancel")
async def cancel_action(
    request: Request,
    action_id: str,
    auth: AuthContext = Depends(require_auth),
) -> JSONResponse:
    data = await request.app.state.actions.cancel(
        auth.user_id, _action_id(action_id)
    )
    return JSONResponse(content=_ok(request, data))


@router.get("/actions/{action_id}")
async def action_detail(
    request: Request,
    action_id: str,
    auth: AuthContext = Depends(require_auth),
) -> JSONResponse:
    data = await request.app.state.actions.get(
        auth.user_id, _action_id(action_id)
    )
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


def _action_id(value: str) -> str:
    """动作 id 只接受 UUID；格式不对按参数错误处理，避免把任意字符串带进 SQL。"""
    try:
        return str(uuid.UUID(value))
    except (ValueError, AttributeError, TypeError):
        raise AgentError.bad_request("actionId 格式不正确") from None


def _ok(request: Request, data: Any) -> dict[str, Any]:
    return {
        "code": 0,
        "message": "ok",
        "data": data,
        "traceId": getattr(request.state, "trace_id", None),
    }


async def _event_stream(
    service: ChatService, request: Request, prepared: PreparedTurn
):
    try:
        async for event, data in service.stream_turn(request, prepared):
            yield _sse(event, data)
    except asyncio.CancelledError:
        raise
    except Exception:
        logger.exception("SSE write failed")
        try:
            yield _sse("error", {"code": 1000, "message": "回复生成中断"})
        except Exception:
            pass


def _sse(event: str, data: dict[str, Any]) -> str:
    return f"event: {event}\ndata: {json.dumps(data, ensure_ascii=False)}\n\n"


def _iso(value: Any) -> str | None:
    if isinstance(value, datetime):
        return value.strftime("%Y-%m-%dT%H:%M:%S")
    return value
