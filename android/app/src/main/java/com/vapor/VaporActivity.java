package com.vapor;

import android.app.Activity;
import android.os.Bundle;
import android.view.Surface;
import android.view.SurfaceView;
import android.view.ViewGroup;

/**
 * Vapor App 的宿主 Activity —— 只做三件事：
 *   1. 提供一个 SurfaceView 给 rust_widgets 绘制
 *   2. 承载 CPython 运行时的生命周期（native）
 *   3. 转发运行时权限结果给 native
 *
 * 这里不实现任何 UI 逻辑，界面全由 Python 描述、rust_widgets 绘制。
 * 音乐/拍照等能力桥按需从旧仓库搬入（走通用 JNI）。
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

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        SurfaceView view = new SurfaceView(this);
        setContentView(view, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        view.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override public void surfaceCreated(SurfaceHolder holder) {
                nativeInit(holder.getSurface(), view.getWidth(), view.getHeight(),
                        getResources().getDisplayMetrics().density);
            }
            @Override public void surfaceChanged(SurfaceHolder holder, int f, int w, int h) {
                nativeResize(w, h);
            }
            @Override public void surfaceDestroyed(SurfaceHolder holder) {
                nativeShutdown();
            }
        });
    }

    /** native 侧请求运行时权限时走这里（必须主线程）。 */
    public void requestPermissionFromNative(final String permission, final int code) {
        runOnUiThread(() -> requestPermissions(new String[]{permission}, code));
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        nativePermissionResult(code, results.length > 0 && results[0] == 0);
    }
}
