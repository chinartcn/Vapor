package com.vapor;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;

/**
 * Vapor App 的宿主 Activity —— 只做三件事：
 *   1. 提供一个 SurfaceView 给 rust_widgets 绘制
 *   2. 承载 CPython 运行时的生命周期（native）
 *   3. 转发运行时权限结果给 native
 *
 * 这里不实现任何 UI 逻辑，界面全由 Python 描述、rust_widgets 绘制。
 * 音乐/拍照等能力桥按需从旧仓库搬入（走通用 JNI）。
 *
 * 启动黑屏防护（来自旧仓库 PITFALLS 1.1，提交 571bfd0）：
 *   setContentView(SurfaceView) 会在窗口挖透明洞；nativeInit 子线程跑到首帧
 *   有几秒空窗。用 FrameLayout = SurfaceView + splash 覆盖层遮住洞口，
 *   首帧由 Python 主动 notifyFirstFrame() 撤层，另加 10s 兜底。
 */
public class VaporActivity extends Activity {

    static {
        System.loadLibrary("vapor_bridge");   // rust_widgets + 桥接层
        System.loadLibrary("python3.15");     // CPython 运行时
    }

    private native void nativeInit(Surface surface, int w, int h, float density);
    private native void nativeResize(int w, int h);
    private native void nativeShutdown();
    private native void nativePermissionResult(int code, boolean granted);

    private View splash;
    private final Handler handler = new Handler();
    private boolean firstFrameDone = false;
    private boolean nativeInited = false;    // 防 nativeShutdown 重复调用（surfaceDestroyed + onDestroy）
    private static final long SPLASH_FALLBACK_MS = 10_000;

    /** native 关闭的幂等封装：surface 销毁和 Activity 销毁都会走到这里。 */
    private void shutdownNativeOnce() {
        if (!nativeInited) return;
        nativeInited = false;
        nativeShutdown();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // 能力桥需要 Activity 上下文（拍照回调 / ContentResolver / 壁纸）
        VaporCapabilities.attach(this);
        // 壁纸主色写入 VAPOR_SYSTEM_SEED，供 Python 主题派生
        VaporCapabilities.applyWallpaperSeed();

        // FrameLayout：SurfaceView 在下，splash 覆盖层在上，遮住初始化空窗
        SurfaceView view = new SurfaceView(this);
        splash = new ImageView(this);
        splash.setBackgroundColor(0xFF12121A);   // 骨架阶段用纯色，真机可换 drawable/splash

        FrameLayout root = new FrameLayout(this);
        root.addView(view, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(splash, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);

        // 兜底：即使首帧通知丢失，也不能让 splash 永久盖住界面
        handler.postDelayed(this::dismissSplash, SPLASH_FALLBACK_MS);

        view.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override public void surfaceCreated(SurfaceHolder holder) {
                if (!nativeInited) {
                    nativeInit(holder.getSurface(), view.getWidth(), view.getHeight(),
                            getResources().getDisplayMetrics().density);
                    nativeInited = true;
                }
            }
            @Override public void surfaceChanged(SurfaceHolder holder, int f, int w, int h) {
                if (nativeInited) nativeResize(w, h);
            }
            @Override public void surfaceDestroyed(SurfaceHolder holder) {
                shutdownNativeOnce();
            }
        });
    }

    /**
     * Python 首帧提交后由桥接层调用（走 JNI 或原生回调），撤掉 splash 覆盖层。
     * 注意：不能用 nativeInit 完成判断首帧——它在 py_init 后即置位，早于 mount。
     */
    public void notifyFirstFrame() {
        runOnUiThread(this::dismissSplash);
    }

    private void dismissSplash() {
        if (firstFrameDone || splash == null) return;
        firstFrameDone = true;
        splash.animate().alpha(0f).setDuration(200)
                .withEndAction(() -> {
                    ((ViewGroup) splash.getParent()).removeView(splash);
                    splash = null;
                }).start();
    }

    /** 拍照结果转发给能力桥（相机写入 MediaStore 后由桥接层解码成 RGBA 槽）。 */
    @Override
    protected void onActivityResult(int req, int result, Intent data) {
        super.onActivityResult(req, result, data);
        VaporCapabilities.onActivityResult(req, result, data, this);
    }

    /** native 侧请求运行时权限时走这里（必须主线程）。 */
    public void requestPermissionFromNative(final String permission, final int code) {
        runOnUiThread(() -> requestPermissions(new String[]{permission}, code));
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        // 结果只回传 native：Python 侧 ensure(CAMERA) 等待此结果后再调 takePhoto。
        nativePermissionResult(code, results.length > 0 && results[0] == 0);
    }

    @Override
    protected void onDestroy() {
        VaporCapabilities.shutdown();   // 释放 MediaPlayer、解绑 Activity
        shutdownNativeOnce();           // 幂等：surfaceDestroyed 可能已经调过
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
