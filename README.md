# Vapor App

> 用 Python 写 Android 应用的轻框架。**响应式 Python API 是核心卖点，图形交给成熟框架。**

## 这是什么

一句话：**一个跑在 Android 里、用 Python 写应用的小框架。用户看到的是一个应用，开发者写的是 Python。**

不是 OS，不做窗口管理、不做进程调度、不自己画控件。只做一件事：让 Python 状态变化自动反映到界面上。

## 架构（只有四层，别再加）

```
┌─────────────────────────────────────────┐
│ 应用 (Python)                            │  ← 你写的代码：记事本、设置……
│   from vapor import ref, Button, ...     │
├─────────────────────────────────────────┤
│ 响应式核心 (纯 Python)                    │  ← 卖点：ref/computed/watch
│   vapor/core.py                          │     状态变化 → 精准更新控件
├─────────────────────────────────────────┤
│ 桥接层 (Rust, 薄)                         │  ← 只做转发：Python 调 → rust_widgets
│   rust/vapor-bridge                      │     不含任何自绘逻辑
├─────────────────────────────────────────┤
│ 图形底座 (rust_widgets + Taffy)          │  ← 别人维护，别改
│   控件 / 渲染 / 主题 / 动画 / 布局         │
└─────────────────────────────────────────┘
        ↑ 由 Java Activity 承载（权限/音频/生命周期）
```

## 铁律（别破）

1. **不自写任何图形**：控件、渲染、布局、动画全部用 rust_widgets / Taffy。发现自己在写 `draw_*` / `measure` / 像素操作 → 停手，这是 bug 温床。
2. **响应式是卖点**：应用状态用 `ref` / `computed`，界面声明式绑定，状态变了自动刷。禁止手写"刷新列表"逻辑。
3. **Rust 桥接层只转发**：不实现业务逻辑，不持有应用状态。它只是 Python 和 rust_widgets 之间的一层皮。
4. **每加一层先问**：这层是"让 Python 应用更容易写"吗？不是就别加。

## 目录

| 目录 | 职责 |
|---|---|
| `python/vapor/` | 框架核心：响应式 `core.py`、控件封装 `widgets.py`、应用基类 `app.py` |
| `python/apps/notepad.py` | 第一个应用，跑通完整链路的样板 |
| `rust/vapor-bridge/` | 薄桥接层：把 Python 调用转发给 rust_widgets |
| `android/` | 最小 Activity + `VaporCapabilities`（音乐/拍照/图片/网络能力桥） |
| `docs/` | [BUILD.md](docs/BUILD.md) 构建流程、[PITFALLS.md](docs/PITFALLS.md) 踩坑记录 |

## 快速开始

```python
from vapor import ref, App, Button, Label, Column, List

def notepad():
    notes = ref([])
    text = ref("")

    def add():
        notes.value = notes.value + [text.value]
        text.value = ""

    return Column(
        Label("我的记事本"),
        List(notes, item_view=lambda n, i: Label(n)),  # ✅ render 时按 notes.value 动态生成
        Button("新建", id="add", on_click=add),
    )

App(notepad).run()
```

> **响应式的关键**：传给控件的是 `ref`/`computed` 本身，不是它的当前值快照。
> `*[Label(n) for n in notes.value]` 这种在 build 时就展开成固定列表的写法是**错的**——
> 它只在启动时求值一次，之后 `notes` 变化不会重列。要用 `List(items=ref)`。
> builder 也只在 `App.run()` 时调用一次，状态 ref 因此身份稳定，effect 订阅才有效。

## 状态

骨架阶段。目标是先跑通一个能在真机上新建/编辑/删除的记事本，再谈其他。
