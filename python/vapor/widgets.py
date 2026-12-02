"""vapor.widgets —— 声明式控件封装。

这一层只做两件事：
  1. 描述界面（Column / Label / Button / ...）
  2. 响应式绑定：控件文本/列表绑定到 ref，状态变了自动更新，禁止手写刷新

真正的绘制由 rust_widgets 完成，这里没有一行像素操作。
"""

from __future__ import annotations

from typing import Any, Callable

from .core import Ref, Computed

__all__ = [
    "Widget", "Column", "Row", "Label", "Button", "TextInput",
    "List", "bind",
]


def _unwrap(x: Any) -> Any:
    """ref / computed 取 .value，普通值原样返回。"""
    if isinstance(x, (Ref, Computed)):
        return x.value
    return x


class Widget:
    """控件基类。只持有描述，不含绘制逻辑。"""

    kind = "widget"

    def __init__(self, **props: Any) -> None:
        self.props = props

    def render(self) -> dict:
        """输出给桥接层的序列化描述（纯数据）。"""
        return {"kind": self.kind, **{k: _unwrap(v) for k, v in self.props.items()}}


class Column(Widget):
    kind = "column"

    def __init__(self, *children: Widget, **props: Any) -> None:
        super().__init__(children=list(children), **props)

    def render(self) -> dict:
        d = super().render()
        d["children"] = [c.render() if isinstance(c, Widget) else c for c in self.props["children"]]
        return d


class Row(Column):
    kind = "row"


class Label(Widget):
    kind = "label"

    def __init__(self, text: Any = "", **props: Any) -> None:
        super().__init__(text=text, **props)


class Button(Widget):
    kind = "button"

    def __init__(self, text: Any = "", on_click: Callable[[], None] | None = None, **props: Any) -> None:
        super().__init__(text=text, on_click=on_click, **props)

    def render(self) -> dict:
        d = super().render()
        d.pop("on_click", None)  # 回调不序列化，事件由桥接层按 id 调用
        return d


class TextInput(Widget):
    kind = "text_input"

    def __init__(self, value: Ref | str = "", **props: Any) -> None:
        super().__init__(value=value, **props)


class List(Widget):
    kind = "list"

    def __init__(self, items: Ref | list, **props: Any) -> None:
        super().__init__(items=items, **props)


def bind(widget: Widget, prop: str, source: Ref | Computed) -> Widget:
    """把控件属性和响应式源绑定。

    示例：
        Label("").pipe(...) 不如显式 bind 清楚：
        bind(Label(), "text", title)
    """
    widget.props[prop] = source
    return widget
