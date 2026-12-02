"""vapor.app —— 应用生命周期 + 响应式渲染循环。

职责：
  - 把 Python 控件树序列化后交给 Rust 桥接层绘制
  - 建立响应式 effect：状态变了 → 重新渲染控件树 → 交给桥接层更新
  - 分发控件事件（button 点击等）回 Python 回调

这里没有绘制代码，只有"描述 → 桥接 → 事件"的循环。
"""

from __future__ import annotations

from typing import Callable

from .core import effect
from .widgets import Widget

__all__ = ["App"]


class App:
    def __init__(self, builder: Callable[[], Widget], title: str = "Vapor") -> None:
        self.builder = builder
        self.title = title
        self._bridge = None
        self._stop = None
        self._root: Widget | None = None
        self._batching = False       # 事件处理窗口：合并本事件内的多次 trigger
        self._draw_pending = False   # 窗口内是否有待刷新

    def _get_bridge(self):
        """惰性加载桥接层。未编译原生时返回内存 mock，便于纯 Python 验证逻辑。"""
        if self._bridge is None:
            try:
                from . import _bridge as bridge  # 原生扩展
                self._bridge = bridge
            except ImportError:
                from ._bridge_mock import Bridge as MockBridge
                self._bridge = MockBridge()
        return self._bridge

    def _draw(self) -> None:
        # 只 render 同一棵控件树：state ref 身份稳定，effect 订阅才有效
        tree = self._root.render()
        self._get_bridge().set_tree(self.title, tree)

    def _request_draw(self) -> None:
        """响应式 effect 的入口：批处理窗口内只打标记，窗口结束统一画一次。"""
        if self._batching:
            self._draw_pending = True
            return
        self._draw()

    def run(self) -> None:
        # builder 只调用一次 —— 状态只在此时创建，之后不再重建
        self._root = self.builder()
        # 响应式循环：首次绘制 + 任意依赖变化时重绘（同一棵 root）
        self._stop = effect(self._request_draw)
        self._get_bridge().run(self._dispatch)

    def _dispatch(self, event: dict) -> None:
        """桥接层上报事件：按控件 id 在同一棵树上找回回调并执行。

        事件期间开启批处理：回调里改多个 ref 只打标记，事件结束统一重绘一次。
        """
        target = event.get("target")
        self._batching = True
        self._draw_pending = False
        try:
            widget = self._find_widget(self._root, target)
            if widget is not None and "on_click" in widget.props:
                cb = widget.props["on_click"]
                if callable(cb):
                    cb()
        finally:
            self._batching = False
            if self._draw_pending:
                self._draw_pending = False
                self._draw()

    def _find_widget(self, tree: Widget, target: str) -> Widget | None:
        # 简化实现：实际按控件分配的 id 查找；骨架阶段先返回根节点兜底
        if getattr(tree, "id", None) == target:
            return tree
        for child in tree.props.get("children", []):
            if isinstance(child, Widget):
                found = self._find_widget(child, target)
                if found is not None:
                    return found
        return None

    def stop(self) -> None:
        if self._stop is not None:
            self._stop.stop()
