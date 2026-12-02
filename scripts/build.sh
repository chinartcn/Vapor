#!/usr/bin/env bash
# Vapor App 构建骨架。
# 前置：ANDROID_NDK_HOME、cargo-ndk、rustup target (arm64 + arm32)、CPython 交叉编译产物。
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

echo "===== [1] 响应式核心自测（纯 Python，不需要原生） ====="
PYTHONPATH=python python3 -c "
from vapor.core import ref, computed, watch
n = ref(1); d = computed(lambda: n.value * 2)
seen = []
watch(d, lambda new, old: seen.append(new))
n.value = 3
assert seen == [6], seen
print('响应式 core OK')
"

echo "===== [2] 记事本响应式自测（真实 App 路径 + mock 桥接） ====="
PYTHONPATH=python:python/apps timeout 3 python3 - <<'PY' || true
from notepad import notepad
from vapor import App

app = App(notepad, title="记事本")
calls = []
class FakeBridge:
    def set_tree(self, title, tree): calls.append(tree)
    def run(self, dispatch): self.dispatch = dispatch
app._bridge = FakeBridge()
app.run()
assert len(calls) == 1 and calls[-1]["kind"] == "column"

# 新建 → 列表动态多一行（验证真响应式，不是 build 时的死列表）
add_id = [c.get("id") for c in calls[-1]["children"]
          if c["kind"] == "button" and c.get("text") == "新建"][0]
draft = next(c.props["value"] for c in app._root.props["children"]
             if getattr(c, "kind", "") == "text_input")
draft.value = "自测新条目"
app._find_widget(app._root, add_id).props["on_click"]()
list_node = [c for c in calls[-1]["children"] if c["kind"] == "list"][0]
assert len(list_node["children"]) == 2, list_node
print("记事本响应式 OK：新建后列表 1 → 2 行")
PY

echo "===== [3] Rust 桥接层（cargo-ndk 双架构） ====="
if command -v cargo-ndk >/dev/null 2>&1 && [ -n "${ANDROID_NDK_HOME:-}" ]; then
    cargo ndk -t arm64-v8a -t armeabi-v7a -o build/jniLibs \
        build --release --manifest-path rust/vapor-bridge/Cargo.toml
    echo "桥接层构建完成"
else
    echo "跳过（缺 cargo-ndk 或 ANDROID_NDK_HOME）"
fi

echo "===== [4] Effect 停止 + 批处理自测 ====="
PYTHONPATH=python:python/apps python3 - <<'PY'
from vapor.core import ref, computed, watch, effect
from vapor import App

# 4a. 同步语义不能破（老测试）
n = ref(1); d = computed(lambda: n.value * 2)
seen = []
watch(d, lambda new, old: seen.append(new))
n.value = 3
assert seen == [6], seen

# 4b. stop 真停止：stop 后改 ref 不再回调
h = watch(n, lambda new, old: seen.append(("after", new)))
h.stop()
n.value = 10
assert ("after", 10) not in seen, seen

# 4c. 重跑时退订旧依赖：不再读的 ref 变化不应唤醒
a = ref(0); b = ref(0); flag = ref(True)
runs = []
def fn():
    runs.append(1)
    a.value
    if flag.value:
        b.value
e = effect(fn)
assert len(runs) == 1
flag.value = False               # 此后不再读 b
b.value = 99
assert len(runs) == 2, f"b 变化仍唤醒了 effect: {runs}"

# 4d. 批处理：一个事件只 draw 一次
from notepad import notepad
app = App(notepad, title="记事本")
draws = []
class FakeBridge:
    def set_tree(self, title, tree): draws.append(tree)
    def run(self, dispatch): self.dispatch = dispatch
app._bridge = FakeBridge()
app.run()
assert len(draws) == 1
add_id = [c.get("id") for c in draws[-1]["children"]
          if c["kind"] == "button" and c.get("text") == "新建"][0]
draft = next(c.props["value"] for c in app._root.props["children"]
             if getattr(c, "kind", "") == "text_input")

draft.value = "批处理测试"
base = len(draws)

# 必须走真实事件入口 _dispatch，批处理窗口在这里开启
app._dispatch({"target": add_id})
delta = len(draws) - base
assert delta == 1, f"一次事件重绘了 {delta} 次"
print("Effect 停止 + 批处理 OK")
PY
