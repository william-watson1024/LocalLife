from __future__ import annotations

import logging
from contextlib import asynccontextmanager
from typing import AsyncIterator

from fastapi import FastAPI, Request
from fastapi.exceptions import RequestValidationError
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import JSONResponse, Response
from redis.asyncio import Redis
from starlette.exceptions import HTTPException as StarletteHTTPException

from .actions import ActionService
from .auth import Authenticator
from .backend import BackendClient
from .budget import DailyTokenBudget
from .chat_service import ChatService
from .config import Settings
from .conversations import ConversationService
from .db import Database
from .errors import AgentError, ClientDisconnected, error_body
from .limiter import ActionConfirmLimiter, RateLimiter
from .llm.deepseek import DeepSeekClient
from .reference_store import ReferenceStore
from .routes import router
from .tools.order import PrepareOrder, PrepareRefund
from .tools.readonly import build_readonly_tools
from .tools.registry import ToolRegistry
from .trace import TraceIdMiddleware, configure_logging, trace_id_var

settings = Settings.load()
configure_logging(settings.log_level)
logger = logging.getLogger(__name__)


@asynccontextmanager
async def lifespan(app: FastAPI) -> AsyncIterator[None]:
    database = Database(settings)
    # Short socket timeouts: the rate limiter fails open quickly if Redis is down.
    # Conversation ordering uses the DB lock table, not Redis.
    redis = Redis.from_url(
        settings.redis_url,
        decode_responses=True,
        socket_connect_timeout=2,
        socket_timeout=2,
        retry_on_timeout=False,
    )
    llm = DeepSeekClient(settings)
    limiter = RateLimiter(settings, redis)
    confirm_limiter = ActionConfirmLimiter(settings, redis)
    budget = DailyTokenBudget(settings, redis)
    references = ReferenceStore(
        redis, settings.reference_ttl_seconds, settings.reference_max
    )
    conversations = ConversationService(settings, database)
    backend = BackendClient(settings)
    actions = ActionService(settings, database, backend, confirm_limiter)
    tools = ToolRegistry(
        [
            *build_readonly_tools(backend),
            PrepareOrder(actions),
            PrepareRefund(actions),
        ]
    )
    chat_service = ChatService(
        settings, llm, tools, conversations, limiter, budget, references
    )

    app.state.settings = settings
    app.state.authenticator = Authenticator(settings, database)
    app.state.conversations = conversations
    app.state.chat_service = chat_service
    app.state.backend = backend
    app.state.actions = actions

    logger.info(
        "Agent service started model=%s enabled=%s api_key=%s prompt_version=%s",
        settings.llm_model,
        settings.enabled,
        "set" if settings.has_api_key else "missing",
        settings.prompt_version,
    )
    try:
        yield
    finally:
        await backend.close()
        await llm.close()
        await limiter.close()


app = FastAPI(
    title="LocalLife Agent",
    version="0.1.0",
    lifespan=lifespan,
)
app.add_middleware(
    CORSMiddleware,
    allow_origins=list(settings.cors_origins),
    allow_methods=["*"],
    allow_headers=["*"],
)
app.add_middleware(TraceIdMiddleware)
app.include_router(router)


@app.exception_handler(AgentError)
async def handle_agent_error(request: Request, exc: AgentError) -> JSONResponse:
    return JSONResponse(
        status_code=exc.status,
        content=error_body(request, exc.code, exc.message),
    )


@app.exception_handler(ClientDisconnected)
async def handle_disconnected(request: Request, exc: ClientDisconnected) -> Response:
    return Response(status_code=499)


@app.exception_handler(RequestValidationError)
async def handle_validation(request: Request, exc: RequestValidationError) -> JSONResponse:
    return JSONResponse(
        status_code=400,
        content=error_body(request, 400, "请求参数不正确"),
    )


@app.exception_handler(StarletteHTTPException)
async def handle_http_error(
    request: Request, exc: StarletteHTTPException
) -> JSONResponse:
    code = 404 if exc.status_code == 404 else exc.status_code
    message = "not found" if exc.status_code == 404 else str(exc.detail)
    return JSONResponse(
        status_code=exc.status_code,
        content=error_body(request, code, message),
    )


@app.exception_handler(Exception)
async def handle_unexpected(request: Request, exc: Exception) -> JSONResponse:
    # Keep the stack trace server-side; never echo the prompt or upstream payload.
    logger.exception("Unhandled agent error")
    return JSONResponse(
        status_code=500,
        content=error_body(request, 500, "服务暂时不可用"),
    )


__all__ = ["app", "trace_id_var"]
