from __future__ import annotations

from abc import ABC, abstractmethod
from typing import Any


class AgentTool(ABC):
    """Agent 工具契约；当前版本注册表为空，6B 再实现具体工具。"""

    name: str
    description: str

    @abstractmethod
    def parameters(self) -> dict[str, Any]:
        """JSON Schema for function.parameters."""

    @abstractmethod
    async def execute(self, arguments: dict[str, Any]) -> str:
        """Execute the tool and return text for the model."""
