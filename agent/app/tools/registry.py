from __future__ import annotations

from .base import AgentTool


class ToolRegistry:
    def __init__(self, tools: list[AgentTool] | None = None) -> None:
        self._tools = list(tools or [])
        names: set[str] = set()
        for tool in self._tools:
            if tool.name in names:
                raise ValueError(f"duplicate agent tool: {tool.name}")
            names.add(tool.name)

    def all(self) -> list[AgentTool]:
        return list(self._tools)

    def find(self, name: str) -> AgentTool | None:
        return next((tool for tool in self._tools if tool.name == name), None)
