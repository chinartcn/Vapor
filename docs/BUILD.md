# Vapor（新骨架）构建流程

> 来源：旧仓库 `71f5f74` 的 `docs/BUILD.md`，按新架构裁剪。
> 新骨架砍掉了 CPython 双架构交叉编译、PyO3 扩展、冻结解释器、自研 GLES —— 那 5 个阶段不再适用，已从本流程移除。
> 保留的是构建链通用部分：环境、新鲜度门禁、签名、安装、验证。

## 1. 架构变了，构建也变了

| 层 | 旧仓库 | 新骨架 |
|---|---|---|
| 渲染 | 自研 GLES + CPU 帧缓冲 | rust_widgets（自带渲染） |
| Python 扩展 | PyO3 `_core/_ui/_sdk` + abi3 | 无，响应式核心是纯 Python |
| CPython | 双架构交叉编译 + 冻结 | 沿用宿主/系统 CPython（待定打包策略） |
| ABI | `vapor_abi.h` 函数表 + 共享帧缓冲 | 薄桥接层，只做"Python 调控件"转发 |

所以旧 BUILD.md 的「阶段 2 CPython 双架构 / 阶段 3 PyO3 扩展 / 阶段 6 lib-dynload」在新骨架里不存在。

## 2. 环境准备

```bash
export ANDROID_HOME=/path/to/android-sdk     # build-tools;35.0.0、platforms;android-35
export ANDROID_NDK_HOME=/path/to/android-ndk # 27.2.12479018 验证可用
export PATH="$HOME/.cargo/bin:$PATH"

rustup target add aarch64-linux-android armv7-linux-androideabi
cargo install cargo-ndk
```

其他依赖：`zip/unzip`、`javac` 17+、`keytool`、`aapt2`、`d8`、`apksigner`、`zipalign`、Python 3.10+。

> 镜像 404 时用官方源：`RUSTUP_DIST_SERVER=https://static.rust-lang.org rustup target add ...`

## 3. 构建步骤

```bash
./scripts/build.sh
```

当前脚本三段：响应式核心自测 → 记事本控件树自测 → Rust 桥接层 `cargo ndk` 双架构。

> ⚠️ **当前只有骨架**：脚本还没有 APK 组装与签名（旧仓库的 `assemble_apk.sh` 可搬，
> 但要先确认它的包名 `com.vapor.shell` / 资源引用与新骨架 `com.vapor` 对齐）。

## 4. 新鲜度门禁（从旧文档继承，通用铁律）

> 旧仓库所有严重 bug 都指向同一主题：**复用构建产物时的新鲜度判定**。

- 原生 `.so` 若比 `rust/` / `crates/` / `Cargo*` 旧 → 强制重建，忽略 skip 开关。
- 冻结/打包产物若比 Python 源码旧 → 强制重打包。
- 四层任一落后于源码（Python 包、原生扩展、冻结解释器、设备侧解压缓存），都会以
  「黑屏 / AttributeError / 首帧崩溃」形式爆发。解法是源码 mtime 门禁。

新骨架当前层级少，但这条规则在引入任何缓存时都要第一时间加上。

## 5. 安装与启动

```bash
adb install -r build/output/Vapor.apk
adb logcat -s vapor VaporCrash
```

**升级后仍用旧代码的坑**：Java 侧用 APK 修改时间做版本戳，只在安装/升级后解压一次 assets。
调试期反复覆盖安装同版本时，`files/` 里的旧产物继续生效。

> **规则**：改了 Python 或原生扩展，装包前先卸载或清除应用数据。

启动链（新骨架）：`FrameLayout` = `SurfaceView` + splash 覆盖层 → `nativeInit` 子线程跑 →
Python 首帧提交后主动通知撤覆盖层。详见 `PITFALLS.md` 第一条。

## 6. 验证清单

```bash
PYTHONPATH=python python3 -m pytest -q python/tests    # 有的话
cargo test --manifest-path rust/vapor-bridge/Cargo.toml
python3 -m compileall -q python/vapor python/apps
```

真机重点：

- 冷启动全程有画面（splash → 首帧），无黑屏空窗。
- 记事本：新建 → 列表立即多一行，计数更新；清空 → 归零。
- 无 `Canvas.__new__` / `AttributeError` 类 ABI 错配。

## 7. 状态与已知待办

已完成：

- [x] APK 组装与签名脚本 `scripts/assemble_apk.sh`（从旧仓库适配：单 APK、包名 com.vapor）
- [x] Java 能力桥 `VaporCapabilities.java`（音乐/拍照/图片/网络 + 音频焦点 + 壁纸主色）
- [x] splash 覆盖层 + 首帧通知 + native 关闭幂等（`VaporActivity.java`）

仍待办：

- [ ] 新鲜度门禁落到 `build.sh`（产物 mtime 比源码旧则强制重建）
- [ ] 原生 JNI 转发：`nativeInit/nativeResize/...` 在 Rust 侧仍是骨架 TODO，
      需要补 JNI_OnLoad 才能把 Java 能力桥的静态槽真正接到 Python
- [ ] 真机验证 splash 首帧撤层、拍照权限链、音乐播放

> 构建 APK：`./scripts/build.sh`（产 so）→ `./scripts/assemble_apk.sh`（组装签名）→ `adb install -r build/output/Vapor.apk`
