"""纯 Python 桥接兜底：未编译 rust_widgets 时，用内存结构验证应用逻辑。

只用于开发期验证响应式和控件树正确性，不做真实绘制。
真机绘制由 rust/vapor-bridge 提供的原生 _bridge 接管。
"""

from __future__ import annotations


class Bridge:
    def __init__(self) -> None:
        self.tree = None
        self.title = ""

    def set_tree(self, title: str, tree: dict) -> None:
        self.title = title
        self.tree = tree
        print(f"[mock bridge] 重绘 {title!r}: {_brief(tree)}")

    def run(self, dispatch) -> None:
        print("[mock bridge] 事件循环启动（按 Ctrl+C 退出）")
        try:
            import time
            while True:
                time.sleep(1)
        except KeyboardInterrupt:
            pass


def _brief(tree: dict, depth: int = 0) -> str:
    if depth > 3:
        return "..."
    kind = tree.get("kind", "?")
    extra = ""
    for k in ("text", "value"):
        if k in tree:
            extra = f" {k}={tree[k]!r}"
    children = tree.get("children")
    if children:
        extra += f" ({len(children)} children)"
    return f"{kind}{extra}"
