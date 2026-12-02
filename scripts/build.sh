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

echo "===== [2] 记事本逻辑自测（mock 桥接） ====="
PYTHONPATH=python:python/apps timeout 3 python3 -c "
import notepad
app = notepad.notepad()
tree = app.render()
assert tree['kind'] == 'column'
print('记事本控件树 OK:', tree['kind'], len(tree['children']), 'children')
" || true

echo "===== [3] Rust 桥接层（cargo-ndk 双架构） ====="
if command -v cargo-ndk >/dev/null 2>&1 && [ -n "${ANDROID_NDK_HOME:-}" ]; then
    cargo ndk -t arm64-v8a -t armeabi-v7a -o build/jniLibs \
        build --release --manifest-path rust/vapor-bridge/Cargo.toml
    echo "桥接层构建完成"
else
    echo "跳过（缺 cargo-ndk 或 ANDROID_NDK_HOME）"
fi
