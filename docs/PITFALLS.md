# 踩坑记录（新骨架版）

> 来源：旧仓库 `71f5f74` 的 `docs/PITFALLS.md`，按新架构裁剪。
> 标注 `[适用]` 的是新骨架会遇到的、已吸收的教训；`[不适用]` 的是旧架构特有、已砍掉的层。

---

## 一、启动黑屏

### 1.1 SurfaceView 挖洞黑屏 `[适用 · 新骨架已修]`

| 项 | 内容 |
|---|---|
| 现象 | 进 App 闪一下 splash → 黑屏约 4 秒 → 桌面 |
| 根因 | `setContentView(SurfaceView)` 在窗口挖透明洞；`nativeInit` 子线程跑，CPython 初始化到首帧约 4 秒，洞里没有帧 |
| 修复 | `FrameLayout` = `SurfaceView` + splash 覆盖层，首帧后淡出；**不能用 `mark_ready` 判断**（它在 `py_init` 后置位，早于 mount），改为 Python 首帧后主动 `notifyFirstFrame()`；另加 10s 兜底撤层 |
| 旧提交 | `571bfd0` |

新骨架初版 `VaporActivity` 正是裸 `setContentView(SurfaceView)`——已按此修复。

### 1.2 首帧崩溃 / 半成品冻结 `[不适用]`

旧仓库的 `Canvas.__new__ 4→7 参`、`'App' object has no attribute 'spring'` 都是
「新 Python + 旧 `_core.so` / 旧冻结解释器」的版本错配。新骨架无 PyO3 扩展、无冻结层，此类 ABI 错配不存在。
但**教训保留**：任何产物复用都要带源码新鲜度判定（见 BUILD.md 第 4 节）。

---

## 二、响应式核心（新骨架卖点，重点）

### 2.1 假响应式：`[x for x in ref.value]` 是快照 `[适用 · 本轮已修]`

- `*[Label(n) for n in notes.value]` 在 build 时展开成固定列表，`notes` 变了不会重列。
- `f"{count.value}"` 同理，是把当前值嵌死成字符串。
- **正确写法**：传 `ref`/`computed` 对象本身给控件，render 时才读 `.value`；
  列表用 `List(items=ref, item_view=...)` 在 render 时动态生成。

### 2.2 builder 重复调用导致状态丢失 `[适用 · 本轮已修]`

- 旧骨架里 `_draw()` 和 `_dispatch()` 各调一次 builder → 两份不同状态的 ref → 点击改的那份没人订阅。
- **正确写法**：builder 只在 `App.run()` 调一次，状态身份稳定，effect 订阅才有效。

### 2.3 watch / effect 泄漏 `[适用 · 待办]`

- 旧仓库音乐播放器：`search` 的 `watch` stop 函数被丢弃，`reset_state` 不停止 → 每次 reset 累积 effect。
- `effect()` / `watch()` 返回 `EffectHandle`，切换页面/重置状态时**必须保存并调用 `.stop()`**，否则重绘次数会累积。

### 2.4 同一帧多次重绘 `[适用 · 待办]`

- 新骨架一次点击触发多次 render（`notes`、`draft` 各 trigger，`count` 连锁）。
- 待办：批处理合并——一个事件只重绘一次（如 `core.throttle` 或队列 drain）。

---

## 三、构建链

### 3.1 cargo-ndk / target 缺失 `[适用]`

沙箱重置后 `cargo-ndk` 不在 PATH、Rust Android target 消失。用官方源装 target：
`RUSTUP_DIST_SERVER=https://static.rust-lang.org rustup target add aarch64-linux-android armv7-linux-androideabi`

### 3.2 pull 后先完整构建 `[适用]`

旧教训：pull 别人的提交（`gles_shapes.rs` 模块路径错）后直接开发，踩编译坑。
**pull 后先完整构建一遍再继续。**

### 3.3 Cargo.lock 漂移 `[适用]`

构建改写 lockfile 会让 `git pull --rebase` 被拒。确认只是构建变更后 `git checkout --` 再 pull。

### 3.4 CPython / patchelf / libffi / 隐藏 zstd `[不适用]`

全是旧仓库 CPython 双架构与静态链特有，新骨架无此层。

---

## 四、Java 桥（搬能力时参考）

### 4.1 R 包名 `[适用 · 待办]`

旧仓库 `AndroidManifest` 包名 `com.vapor.shell`，Activity 在 `com.vapor` → `R` 找不到。
首次在 Java 引用资源才暴露。用全限定名 `com.vapor.shell.R.drawable.splash`，或统一包名。

### 4.2 FileProvider → MediaStore `[适用 · 待办]`

手动 `javac` 无 androidx，拍照用 FileProvider 解析失败。改用 **MediaStore 输出 Uri**（API 29+）。

### 4.3 隐藏 API 反射 `[适用 · 待办]`

`WallpaperManager.getColor()` 是 `@SystemApi`，公开 SDK 不导出 → 反射调用 + 渐变兜底。

### 4.4 运行时权限 `[适用 · 待办]`

拍照/读壁纸必须在运行时申请 CAMERA / READ_EXTERNAL_STORAGE，否则
`SecurityException: revoked permission`。新骨架 `VaporActivity` 已预留 `requestPermissionFromNative`。

---

## 五、应用逻辑

### 5.1 空查询请求 `[适用 · 待办]`

`search("")` 会拼 `term=` 返回热榜。修：`strip()` 后为空直接返回。

### 5.2 测试 fixture 用真实值 `[适用]`

旧仓库把 `trackTimeMillis`（整首时长）写成 `30000`，恰好等于 30 秒试听时长，
完全掩盖了「把整首时长当试听时长」的语义错误。**fixture 不能用和边界相同的值。**

### 5.3 无害红字日志 `[适用]`

`READ_EXTERNAL_STORAGE denied`（有 try-catch 兜底）、MIUI `NameNotFoundException`、
`ion ioctl failed`、`No Network Security Config` —— 都是噪音。
**排查先看首条 Java 异常和 `main.py FAILED`，别被红字带偏。**

---

## 六、分发

### 6.1 storage.to 禁止分享 `.apk` `[适用]`

上传 `.apk` 返回 422。先 zip 再传。

---

## 七、一句话

> 新骨架会遇到的坑，集中在三类：**响应式别用值快照、产物复用要判新鲜度、Java 层边界（权限/隐藏 API/包名）**。
> 旧仓库那些 CPython/PyO3/ABI 错配的坑已经随架构砍掉，不必再防。
