"""vapor.widgets —— 声明式控件封装。

这一层只做两件事：
  1. 描述界面（Column / Label / Button / ...）
  2. 响应式绑定：控件文本/列表绑定到 ref，状态变了自动更新，禁止手写刷新

真正的绘制由 rust_widgets 完成，这里没有一行像素操作。

关键契约（写死，别破）：
  - builder 只在 App 启动时调用一次，状态 ref 因此只创建一次、身份稳定。
  - render() 每次都重新读取 ref.value，所以列表/文本在重绘时才是"活"的。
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

    def __init__(self, id: str | None = None, **props: Any) -> None:
        self.id = id                 # 事件分发按 id 找回控件，必须存在且稳定
        self.props = props

    def render(self) -> dict:
        """输出给桥接层的序列化描述（纯数据）。每次调用都重新读 ref.value。"""
        d = {"kind": self.kind, **{k: _unwrap(v) for k, v in self.props.items()}}
        if self.id is not None:
            d["id"] = self.id
        return d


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
    """响应式列表：items 是 ref，render 时按当前值动态生成子控件。

    这是"真的响应式"的关键——列表项不是在 build 时展开一次，
    而是每次 render 都重新读 items.value 重新生成。
    """

    kind = "list"

    def __init__(
        self,
        items: Ref | list,
        item_view: Callable[[Any, int], Widget] | None = None,
        **props: Any,
    ) -> None:
        super().__init__(items=items, **props)
        self.item_view = item_view  # (item, index) -> Widget

    def render(self) -> dict:
        d = super().render()          # items 已被 _unwrap 成当前 list
        items = d["items"]
        if self.item_view is not None:
            d["children"] = [
                self.item_view(item, i).render()
                for i, item in enumerate(items)
            ]
        return d


def bind(widget: Widget, prop: str, source: Ref | Computed) -> Widget:
    """把控件属性和响应式源绑定。

    示例：
        bind(Label(), "text", title)
    """
    widget.props[prop] = source
    return widget
