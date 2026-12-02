package com.vapor;

import android.app.Activity;
import android.app.WallpaperManager;
import android.content.ContentValues;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Vapor 能力桥（Java 侧），供 Python 通过 JNI 静态槽调用。
 *
 * 从旧仓库 RendererActivity 提取，职责单一：只做「Android 系统能力 ↔ Base64/字符串」转换。
 * 不含渲染、不含 UI 逻辑、不含业务状态。
 *
 * 分四组：
 *   1. 音频：MediaPlayer + 音频焦点（来电让出、恢复）
 *   2. 拍照：MediaStore 输出（API 29+）+ 缩略图回退 + consume 槽
 *   3. 图片：壁纸 / 网络 URL → Base64("8 字节小端宽高 + RGBA")
 *   4. 网络：httpGet（供 Python core.task 后台线程调用）
 *
 * 图片契约（与 Python 侧 images.py / rust_widgets 对齐）：
 *   返回字节 = [w:u32 LE][h:u32 LE][RGBA8888...]，整体 Base64(NO_WRAP)。
 *
 * 调用方（native/JNI 层）负责把静态方法的返回值通过 BridgeSlot 传回 Python；
 * 本类不直接依赖 JNIEnv，保持可独立单元测试。
 */
public final class VaporCapabilities {

    private VaporCapabilities() {}

    /** 当前前台 Activity，能力桥回调主线程与访问 ContentResolver 需要。 */
    private static volatile Activity activity;

    /** 拍照结果（Base64 RGBA 载荷）；consumePhoto 读取后清空。 */
    private static volatile byte[] pendingPhoto;

    /** 拍照原图的 MediaStore 输出 Uri（相机写入，读回后删除）。 */
    private static volatile Uri pendingPhotoUri;

    private static final int PHOTO_MAX_SIDE = 1024;
    public  static final int REQ_TAKE_PHOTO = 9001;

    /** 由 Activity.onCreate 注入；onDestroy 传 null 解绑。 */
    public static void attach(Activity act) { activity = act; }

    // =====================================================================
    // 1. 音频：MediaPlayer + 音频焦点
    // =====================================================================

    private static MediaPlayer mediaPlayer;
    private static volatile String audioError;

    private static AudioManager audioManager;
    private static AudioFocusRequest focusRequest;
    private static AudioManager.OnAudioFocusChangeListener focusListener;
    private static boolean pausedByFocus;

    private static AudioManager.OnAudioFocusChangeListener focusListener() {
        if (focusListener == null) {
            focusListener = change -> {
                try {
                    if (change == AudioManager.AUDIOFOCUS_LOSS
                            || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                        if (mediaPlayer != null && mediaPlayer.isPlaying()) {
                            mediaPlayer.pause();
                            pausedByFocus = true;
                        }
                    } else if (change == AudioManager.AUDIOFOCUS_GAIN && pausedByFocus) {
                        if (mediaPlayer != null) mediaPlayer.start();
                        pausedByFocus = false;
                    }
                } catch (Exception ignored) {}
            };
        }
        return focusListener;
    }

    private static void requestAudioFocus() {
        try {
            Activity act = activity;
            if (act == null) return;
            if (audioManager == null) {
                audioManager = (AudioManager) act.getSystemService(Activity.AUDIO_SERVICE);
            }
            if (audioManager == null) return;
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                        .setAudioAttributes(new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                        .setOnAudioFocusChangeListener(focusListener())
                        .build();
                audioManager.requestAudioFocus(focusRequest);
            } else {
                audioManager.requestAudioFocus(focusListener(),
                        AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
            }
        } catch (Exception ignored) {}
    }

    private static void abandonAudioFocus() {
        try {
            if (audioManager == null) return;
            if (android.os.Build.VERSION.SDK_INT >= 26 && focusRequest != null) {
                audioManager.abandonAudioFocusRequest(focusRequest);
            } else {
                audioManager.abandonAudioFocus(focusListener());
            }
            focusRequest = null;
            pausedByFocus = false;
        } catch (Exception ignored) {}
    }

    /** Python 读取并清空播放错误：每次只消费一次，供切下一首。 */
    public static String consumeAudioError() {
        String err = audioError;
        audioError = null;
        return err;
    }

    /** 播放音频 URL；完成由 Python 轮询控制（非阻塞 prepareAsync）。 */
    public static void playAudio(String url) {
        MediaPlayer old = mediaPlayer;
        // 先摘掉旧 player 回调并置空槽位：旧 prepareAsync 即使稍后回调，
        // 身份校验（mp != mediaPlayer）也会拒绝启动，避免污染新歌。
        mediaPlayer = null;
        if (old != null) {
            try { old.setOnPreparedListener(null); } catch (Exception ignored) {}
            try { old.setOnErrorListener(null); } catch (Exception ignored) {}
            try { old.release(); } catch (Exception ignored) {}
        }
        audioError = null;
        requestAudioFocus();
        MediaPlayer player = new MediaPlayer();
        mediaPlayer = player;
        try {
            player.setDataSource(url);
            player.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build());
            player.setOnPreparedListener(mp -> {
                if (mp != mediaPlayer) return;   // 过期回调，当前已换歌
                try { mp.start(); } catch (Exception ignored) {}
            });
            player.setOnErrorListener((mp, what, extra) -> {
                if (mp == mediaPlayer) {          // 过期 player 错误不污染当前状态
                    android.util.Log.w("vapor", "MediaPlayer 错误: " + what + "/" + extra);
                    audioError = "MediaPlayer error " + what + "/" + extra;
                }
                return true;
            });
            player.prepareAsync();
        } catch (Exception e) {
            android.util.Log.w("vapor", "playAudio 失败: " + e);
            audioError = "playAudio failed: " + e;
        }
    }

    public static void pauseAudio() {
        if (mediaPlayer != null) {
            try { mediaPlayer.pause(); } catch (Exception ignored) {}
        }
    }

    public static void resumeAudio() {
        if (mediaPlayer != null) {
            try { mediaPlayer.start(); } catch (Exception ignored) {}
        }
    }

    public static void stopAudio() {
        MediaPlayer player = mediaPlayer;
        mediaPlayer = null;
        if (player != null) {
            try { player.setOnPreparedListener(null); } catch (Exception ignored) {}
            try { player.setOnErrorListener(null); } catch (Exception ignored) {}
            try { player.stop(); } catch (Exception ignored) {}
            try { player.release(); } catch (Exception ignored) {}
        }
        abandonAudioFocus();
    }

    public static int audioPosition() {
        try { return mediaPlayer == null ? 0 : mediaPlayer.getCurrentPosition(); }
        catch (Exception e) { return 0; }
    }

    public static int audioDuration() {
        try { return mediaPlayer == null ? 0 : mediaPlayer.getDuration(); }
        catch (Exception e) { return 0; }
    }

    public static boolean audioPlaying() {
        try { return mediaPlayer != null && mediaPlayer.isPlaying(); }
        catch (Exception e) { return false; }
    }

    // =====================================================================
    // 2. 拍照
    // =====================================================================

    /** 取回并清空拍照结果（Base64 RGBA 载荷）；无则返回 null。 */
    public static String consumePhoto() {
        byte[] v = pendingPhoto;
        pendingPhoto = null;
        return v == null ? null : android.util.Base64.encodeToString(v, android.util.Base64.NO_WRAP);
    }

    /**
     * 调起系统相机：API 29+ 用 MediaStore 输出拿原图，否则回退缩略图。
     * 注意：调用前 Python 侧必须确保 CAMERA 权限已授予（经 requestPermissionFromNative）。
     */
    public static void takePhoto() {
        final Activity act = activity;
        if (act == null) return;
        act.runOnUiThread(() -> {
            Intent take = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
            pendingPhotoUri = null;
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                try {
                    ContentValues cv = new ContentValues();
                    cv.put(MediaStore.Images.Media.DISPLAY_NAME,
                            "vapor_" + System.currentTimeMillis() + ".jpg");
                    cv.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
                    cv.put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Vapor");
                    cv.put(MediaStore.Images.Media.IS_PENDING, 1);
                    Uri uri = act.getContentResolver().insert(
                            MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
                    if (uri != null) {
                        take.putExtra(MediaStore.EXTRA_OUTPUT, uri);
                        take.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                                | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        pendingPhotoUri = uri;
                    }
                } catch (Throwable t) {
                    android.util.Log.w("vapor", "拍照原图不可用，回退缩略图: " + t);
                    pendingPhotoUri = null;
                }
            }
            try {
                act.startActivityForResult(take, REQ_TAKE_PHOTO);
            } catch (Throwable t) {
                android.util.Log.w("vapor", "takePhoto 失败", t);
            }
        });
    }

    /** 由 Activity.onActivityResult 转发进来；处理拍照回传。 */
    public static void onActivityResult(int req, int result, Intent data, Activity act) {
        if (req != REQ_TAKE_PHOTO) return;
        Uri out = pendingPhotoUri;
        pendingPhotoUri = null;
        try {
            Bitmap bmp = null;
            if (result == Activity.RESULT_OK) {
                if (out != null) bmp = decodePhotoUri(act, out);
                if (bmp == null && data != null) {   // 回退：相机直接回传的缩略图
                    Bundle b = data.getExtras();
                    bmp = (b == null) ? null : (Bitmap) b.get("data");
                }
            }
            if (bmp != null) {
                pendingPhoto = payload(bmp.getWidth(), bmp.getHeight(), bitmapToRgba(bmp));
            }
        } catch (Throwable t) {
            android.util.Log.w("vapor", "读取拍照结果失败", t);
        } finally {
            if (out != null) {
                try { act.getContentResolver().delete(out, null, null); }
                catch (Throwable ignored) {}
            }
        }
    }

    /** 从 MediaStore Uri 采样解码并缩到 PHOTO_MAX_SIDE，避免原图整张进内存。 */
    private static Bitmap decodePhotoUri(Activity act, Uri uri) {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            try (InputStream in = act.getContentResolver().openInputStream(uri)) {
                if (in == null) return null;
                BitmapFactory.decodeStream(in, null, bounds);
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
            int sample = 1;
            int longSide = Math.max(bounds.outWidth, bounds.outHeight);
            while (longSide / (sample * 2) >= PHOTO_MAX_SIDE) sample *= 2;
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            Bitmap bmp;
            try (InputStream in = act.getContentResolver().openInputStream(uri)) {
                if (in == null) return null;
                bmp = BitmapFactory.decodeStream(in, null, opts);
            }
            if (bmp == null) return null;
            float s = Math.min(1f,
                    (float) PHOTO_MAX_SIDE / Math.max(bmp.getWidth(), bmp.getHeight()));
            if (s >= 1f) return bmp;
            Bitmap scaled = Bitmap.createScaledBitmap(bmp,
                    Math.max(1, (int) (bmp.getWidth() * s)),
                    Math.max(1, (int) (bmp.getHeight() * s)), true);
            if (scaled != bmp) bmp.recycle();
            return scaled;
        } catch (Throwable t) {
            android.util.Log.w("vapor", "解码拍照原图失败: " + t);
            return null;
        }
    }

    // =====================================================================
    // 3. 图片：壁纸 / 网络 URL → Base64 RGBA
    // =====================================================================

    /** 读系统壁纸 → 缩放到 maxSide → Base64("8 字节头 + RGBA")；失败返回 ""。 */
    public static String decodeWallpaper(int maxSide) {
        try {
            Activity act = activity;
            if (act == null) return "";
            WallpaperManager wm = WallpaperManager.getInstance(act.getApplicationContext());
            Drawable d = wm.getDrawable();
            if (d == null) return "";
            Bitmap bmp = decodeDrawable(d, maxSide);
            return encodeBitmap(bmp);
        } catch (Throwable t) {
            android.util.Log.w("vapor", "decodeWallpaper 失败", t);
            return "";
        }
    }

    /** 下载图片 URL → 缩放 → Base64("8 字节头 + RGBA")；失败返回 ""。 */
    public static String decodeUrlToRgba(String urlStr, int maxSide) {
        HttpURLConnection conn = null;
        try {
            if (maxSide <= 0) maxSide = 512;
            URL url = new URL(urlStr);
            // 第一遍只读尺寸，算 inSampleSize，避免大图按原尺寸整张解码（防 OOM）。
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(8000);
            try (InputStream in = conn.getInputStream()) {
                BitmapFactory.decodeStream(in, null, bounds);
            } finally {
                conn.disconnect();
                conn = null;
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return "";
            int sample = 1;
            int longSide = Math.max(bounds.outWidth, bounds.outHeight);
            while (longSide / (sample * 2) >= maxSide) sample *= 2;

            Bitmap bmp;
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(8000);
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            try (InputStream in = conn.getInputStream()) {
                bmp = BitmapFactory.decodeStream(in, null, opts);
            }
            if (bmp == null) return "";
            float s = Math.min(1f, (float) maxSide / Math.max(bmp.getWidth(), bmp.getHeight()));
            Bitmap scaled = Bitmap.createScaledBitmap(bmp,
                    Math.max(1, (int) (bmp.getWidth() * s)),
                    Math.max(1, (int) (bmp.getHeight() * s)), true);
            if (scaled != bmp) bmp.recycle();
            String out = encodeBitmap(scaled);
            scaled.recycle();
            return out;
        } catch (Throwable t) {
            android.util.Log.w("vapor", "decodeUrlToRgba 失败: " + t);
            return "";
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    // =====================================================================
    // 4. 网络 + 壁纸主色
    // =====================================================================

    /** HTTP GET 返回 UTF-8 字符串；供 Python core.task 的后台线程调用。 */
    public static String httpGet(String urlStr) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(8000);
            try (InputStream in = conn.getInputStream()) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) != -1) bos.write(buf, 0, n);
                return new String(bos.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
            }
        } catch (Throwable t) {
            android.util.Log.w("vapor", "httpGet 失败: " + t);
            return "";
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** 取壁纸主色写入 VAPOR_SYSTEM_SEED（供 Python 主题派生）。 */
    public static void applyWallpaperSeed() {
        int seed;
        try {
            seed = extractWallpaperSeed();
        } catch (Throwable t) {
            seed = 0xFF6750A4;
        }
        try {
            android.system.Os.setenv("VAPOR_SYSTEM_SEED",
                    String.format("0x%08X", seed), true);
        } catch (Throwable t) {
            android.util.Log.w("vapor", "写入 VAPOR_SYSTEM_SEED 失败", t);
        }
    }

    private static int extractWallpaperSeed() {
        Activity act = activity;
        if (act == null) return 0xFF6750A4;
        WallpaperManager wm = WallpaperManager.getInstance(act);
        if (wm == null) return 0xFF6750A4;
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            try {
                // getColor 是 @SystemApi（公开 SDK 不导出），反射调用并保留兜底。
                int c = (int) (Integer) WallpaperManager.class
                        .getMethod("getColor", int.class)
                        .invoke(wm, WallpaperManager.FLAG_SYSTEM);
                if (c != 0) return c | 0xFF000000;
            } catch (Throwable ignored) {
                // 部分 ROM 不支持，继续走位图量化
            }
        }
        try {
            Drawable d = wm.getDrawable();
            if (d instanceof BitmapDrawable) {
                Bitmap bmp = ((BitmapDrawable) d).getBitmap();
                if (bmp != null) return averageColor(bmp);
            }
        } catch (Throwable t) {
            android.util.Log.w("vapor", "读取壁纸位图失败", t);
        }
        return 0xFF6750A4;
    }

    /** 缩到 32x32 求 RGB 均值作为壁纸主色（无需 AndroidX Palette）。 */
    private static int averageColor(Bitmap bmp) {
        int w = Math.max(1, Math.min(32, bmp.getWidth()));
        int h = Math.max(1, Math.min(32, bmp.getHeight()));
        Bitmap small = Bitmap.createScaledBitmap(bmp, w, h, true);
        long r = 0, g = 0, b = 0;
        int n = 0;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int p = small.getPixel(x, y);
                r += (p >> 16) & 0xFF;
                g += (p >> 8) & 0xFF;
                b += p & 0xFF;
                n++;
            }
        }
        if (small != bmp) small.recycle();
        if (n == 0) return 0xFF6750A4;
        return 0xFF000000
                | ((int) (r / n) << 16)
                | ((int) (g / n) << 8)
                | (int) (b / n);
    }

    // =====================================================================
    // 编码工具
    // =====================================================================

    /** Bitmap → Base64("8 字节小端 (宽,高) + RGBA")。 */
    private static String encodeBitmap(Bitmap bmp) {
        if (bmp == null) return "";
        try {
            return android.util.Base64.encodeToString(
                    payload(bmp.getWidth(), bmp.getHeight(), bitmapToRgba(bmp)),
                    android.util.Base64.NO_WRAP);
        } finally {
            bmp.recycle();
        }
    }

    /** 8 字节小端宽高头 + RGBA 载荷。 */
    private static byte[] payload(int w, int h, byte[] rgba) {
        byte[] out = new byte[8 + rgba.length];
        ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN).putInt(w).putInt(h);
        System.arraycopy(rgba, 0, out, 8, rgba.length);
        return out;
    }

    /** 从 Drawable 取原尺寸并按 maxSide 等比缩放（避免巨图 OOM）。 */
    private static Bitmap decodeDrawable(Drawable d, int maxSide) {
        int w = d.getIntrinsicWidth() > 0 ? d.getIntrinsicWidth() : maxSide;
        int h = d.getIntrinsicHeight() > 0 ? d.getIntrinsicHeight() : maxSide;
        float s = Math.min(1f, (float) maxSide / Math.max(w, h));
        Bitmap bmp = Bitmap.createBitmap(Math.max(1, (int) (w * s)),
                Math.max(1, (int) (h * s)), Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        d.setBounds(0, 0, bmp.getWidth(), bmp.getHeight());
        d.draw(c);
        return bmp;
    }

    /** ARGB_8888 Bitmap → RGBA8888 字节序（R,G,B,A）。 */
    private static byte[] bitmapToRgba(Bitmap bmp) {
        int w = bmp.getWidth(), h = bmp.getHeight();
        int[] px = new int[w * h];
        bmp.getPixels(px, 0, w, 0, 0, w, h);
        byte[] out = new byte[w * h * 4];
        for (int i = 0; i < px.length; i++) {
            int c = px[i];
            out[i * 4]     = (byte) ((c >> 16) & 0xFF);
            out[i * 4 + 1] = (byte) ((c >> 8) & 0xFF);
            out[i * 4 + 2] = (byte) (c & 0xFF);
            out[i * 4 + 3] = (byte) ((c >>> 24) & 0xFF);
        }
        return out;
    }

    /** Activity 销毁时释放音频资源，避免泄漏。 */
    public static void shutdown() {
        stopAudio();
        attach(null);
    }
}
