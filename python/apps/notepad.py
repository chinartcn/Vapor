"""记事本 —— Vapor App 的第一个应用，跑通完整链路的样板。

演示响应式的核心价值：新建笔记后列表自动刷新，没有任何手写刷新逻辑。

响应式契约（这几条别破，破了就是"新建不刷新"）：
  - builder（notepad 函数）只在 App 启动时调用一次 → 状态 ref 只创建一次。
  - 凡是要跟着状态变的显示，都必须传 ref/computed 本身，不是它的当前值快照。
  - 列表用 List(items=ref) —— 每次 render 重新读 items.value 动态生成行。
"""

from __future__ import annotations

from vapor import ref, computed, App, Column, Row, Label, Button, TextInput, List


def notepad():
    # 状态：只在这里创建一次
    notes = ref(["第一条笔记"])
    draft = ref("")

    # 计数是 computed：传给 Label 的是 computed 本身，render 时才求值 → 会跟着变
    count_text = computed(lambda: f"共 {len(notes.value)} 条")

    def add_note():
        text = draft.value.strip()
        if not text:
            return
        notes.value = notes.value + [text]   # 只改状态，列表与计数自动刷新
        draft.value = ""

    def clear_all():
        notes.value = []

    return Column(
        Label("我的记事本"),
        Label(count_text),                       # ✅ 响应式：computed，render 时求值
        TextInput(draft),                        # ✅ 响应式：ref，render 时取值
        Button("新建", id="btn_add", on_click=add_note),
        Button("清空", id="btn_clear", on_click=clear_all),
        List(                                    # ✅ 响应式：render 时按 notes.value 动态生成
            notes,
            item_view=lambda n, i: Row(Label(f"{i + 1}."), Label(n)),
        ),
    )


def main():
    App(notepad, title="记事本").run()


if __name__ == "__main__":
    main()
