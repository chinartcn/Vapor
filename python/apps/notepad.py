"""记事本 —— Vapor App 的第一个应用，跑通完整链路的样板。

演示响应式的核心价值：新建笔记后列表自动刷新，没有任何手写刷新逻辑。
"""

from __future__ import annotations

from vapor import ref, computed, App, Column, Row, Label, Button, TextInput


def notepad():
    # 全部状态用 ref，界面声明式绑定，状态变了自动重绘
    notes = ref(["第一条笔记"])
    draft = ref("")
    count = computed(lambda: len(notes.value))

    def add_note():
        text = draft.value.strip()
        if not text:
            return
        notes.value = notes.value + [text]   # 只改状态，列表自动刷新
        draft.value = ""

    def clear_all():
        notes.value = []

    return Column(
        Label("我的记事本"),
        Label(f"共 {count.value} 条"),
        TextInput(draft),
        Button("新建", on_click=add_note),
        Button("清空", on_click=clear_all),
        *[Row(Label(f"{i + 1}."), Label(n)) for i, n in enumerate(notes.value)],
    )


def main():
    App(notepad, title="记事本").run()


if __name__ == "__main__":
    main()
