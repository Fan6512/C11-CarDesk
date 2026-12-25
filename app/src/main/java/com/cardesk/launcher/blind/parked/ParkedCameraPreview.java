package com.cardesk.launcher.blind.parked;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.*;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Size;
import android.view.Surface;
import android.view.TextureView;
import java.util.*;

/**
 * Foreground-only Camera2 preview for a manually confirmed parked experiment.
 * Never selects a camera automatically; does not assert that a camera is a left/right OEM source.
 * This is specifically NOT the private OEM/LeDing producer. No vehicle writes, retries or background capture.
 */
public final class ParkedCameraPreview implements TextureView.SurfaceTextureListener {
    public interface Listener {
        void event(String text);
        void changed();
        void frameVisible(boolean visible);
    }
    private static final CameraTrialLease LEASE = new CameraTrialLease();
    private static final long LIMIT_MS = 15_000L;
    private final Activity activity;
    private final CameraManager manager;
    private final TextureView texture;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<String, Boolean> availability = new HashMap<>();
    private final List<String> ids = new ArrayList<>();
    private boolean resumed, destroyed, attempted;
    private Attempt attempt;
    private CameraManager.AvailabilityCallback availabilityCallback;

    private static final class Attempt {
        final Object ticket;
        final String id;
        final long started = SystemClock.elapsedRealtime();
        Surface surface;
        CameraDevice camera;
        CameraCaptureSession session;
        Runnable deadline;
        boolean closing, repeating, surfaceReleased, closeRequested;
        int frames;
        Attempt(Object ticket, String id) { this.ticket = ticket; this.id = id; }
    }

    public ParkedCameraPreview(Activity activity, TextureView texture, Listener listener) {
        this.activity = activity;
        this.texture = texture;
        this.listener = listener;
        manager = (CameraManager) activity.getSystemService(Context.CAMERA_SERVICE);
        texture.setSurfaceTextureListener(this);
    }
    public boolean hasPermission() {
        return activity.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
    }
    private boolean focused() { return resumed && !destroyed && activity.hasWindowFocus() && hasPermission(); }
    public List<String> cameraIds() { return new ArrayList<>(ids); }
    public boolean explicitlyAvailable(String id) { return availabilityCallback != null && Boolean.TRUE.equals(availability.get(id)); }
    public boolean canStart(String id) {
        return manager != null && focused() && texture.isAvailable() && ids.contains(id)
                && explicitlyAvailable(id) && !attempted && attempt == null && LEASE.isFree();
    }
    public boolean busy() { return attempt != null || !LEASE.isFree(); }
    public boolean hasAttempted() { return attempted; }
    public String trialStatus() {
        if (attempt != null) return attempt.closing ? "本 App 关闭待确认" : "相机会话进行中或打开待确认";
        if (!LEASE.isFree()) return "本进程旧会话关闭待确认";
        return attempted ? "本 App 无活动相机会话（不代表原车 360 已恢复）" : "本实例未派发摄像头请求";
    }
    public void resume() { resumed = true; listener.changed(); }
    public void pause() {
        resumed = false;
        stop("离开前台");
        unregister();
        listener.changed();
    }
    public void focusLost() { stop("失去窗口焦点"); }
    public void destroy() {
        destroyed = true;
        pause();
        texture.setSurfaceTextureListener(null);
    }

    private void unregister() {
        CameraManager.AvailabilityCallback previous = availabilityCallback;
        availabilityCallback = null;
        if (previous != null && manager != null) {
            try { manager.unregisterAvailabilityCallback(previous); }
            catch (RuntimeException e) { listener.event("取消可用性监听：" + e.getClass().getSimpleName()); }
        }
        availability.clear();
        ids.clear();
    }
    private static boolean safeId(String id) { return id != null && id.matches("[A-Za-z0-9_.:-]{1,64}"); }
    /** Explicit list action only. Registration callbacks, not ID enumeration, determine availability. */
    public void listCameras() {
        if (manager == null || !focused() || busy() || attempted) {
            listener.event("未列出：相机服务、前台权限或空闲条件不满足"); return;
        }
        unregister();
        try {
            String[] all = manager.getCameraIdList();
            for (String id : all) {
                if (ids.size() >= 16) break;
                if (safeId(id)) ids.add(id);
            }
            availabilityCallback = new CameraManager.AvailabilityCallback() {
                @Override public void onCameraAvailable(String id) {
                    if (availabilityCallback == this && ids.contains(id)) { availability.put(id, true); listener.event("ID=" + id + " 系统报告可用"); listener.changed(); }
                }
                @Override public void onCameraUnavailable(String id) {
                    if (availabilityCallback == this && ids.contains(id)) { availability.put(id, false); listener.event("ID=" + id + " 系统报告不可用"); listener.changed(); }
                }
            };
            manager.registerAvailabilityCallback(availabilityCallback, main);
            listener.event("Camera2 列出 " + all.length + " 路；可选择 " + ids.size() + " 路（不推断左右）： " + ids);
        } catch (CameraAccessException | RuntimeException e) {
            unregister();
            listener.event("列出失败：" + error(e));
        }
        listener.changed();
    }
    private static String error(Exception e) {
        return e.getClass().getSimpleName() + (e instanceof CameraAccessException
                ? " reason=" + ((CameraAccessException)e).getReason() : "");
    }
    private static Size boundedPreviewSize(CameraCharacteristics characteristics) {
        StreamConfigurationMap map = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        if (map == null) return null;
        Size[] sizes = map.getOutputSizes(SurfaceTexture.class);
        if (sizes == null) return null;
        Size best = null;
        for (Size s : sizes) {
            int w = s.getWidth(), h = s.getHeight();
            if (w <= 0 || h <= 0 || w > 1280 || h > 720) continue;
            if (best == null || w * h > best.getWidth() * best.getHeight()) best = s;
        }
        return best;
    }
    /** User must explicitly confirm they are parked; this does not independently verify gear/speed. */
    public void start(String id, boolean parkedConfirmed) {
        if (!parkedConfirmed || !canStart(id)) {
            listener.event("未派发：须停车确认、明确可用、前台可见、权限及空闲"); return;
        }
        Size size;
        try {
            size = boundedPreviewSize(manager.getCameraCharacteristics(id));
            if (size == null) { listener.event("未派发：没有已声明的有界预览尺寸"); return; }
        } catch (CameraAccessException | RuntimeException e) {
            listener.event("未派发：预览能力读取失败 " + error(e)); return;
        }
        SurfaceTexture st = texture.getSurfaceTexture();
        if (st == null || !canStart(id)) { listener.event("未派发：预览面或可用性已变化"); return; }
        Object ticket = LEASE.acquire();
        if (ticket == null) { listener.event("未派发：旧会话释放待确认"); return; }
        Attempt a = new Attempt(ticket, id);
        attempt = a;
        attempted = true;
        listener.frameVisible(false);
        try {
            st.setDefaultBufferSize(size.getWidth(), size.getHeight());
            a.surface = new Surface(st);
        } catch (RuntimeException e) {
            listener.event("未派发：预览面失败 " + error(e));
            finishClosed(a);
            return;
        }
        a.deadline = () -> { if (attempt == a) stop("15 秒驻车试验时限"); };
        main.postDelayed(a.deadline, LIMIT_MS);
        listener.event("手动请求 ID=" + id + "，预览 " + size.getWidth() + "×" + size.getHeight());
        listener.changed();
        if (!focused() || !explicitlyAvailable(id) || !texture.isAvailable() || !withinTrial(a)) {
            listener.event("未派发：最后一次前台/可用性检查失败");
            finishClosed(a);
            return;
        }
        try {
            manager.openCamera(id, new CameraDevice.StateCallback() {
                @Override public void onOpened(CameraDevice c) {
                    a.camera = c;
                    if (!current(a)) { closeDevice(a); return; }
                    if (!focused() || !withinTrial(a)) { stop("打开回调时已失去前台或超时"); return; }
                    listener.event("系统回调 onOpened");
                    configure(a, c);
                }
                @Override public void onDisconnected(CameraDevice c) {
                    a.camera = c;
                    listener.event("系统回调 onDisconnected；立即退出，不重试");
                    if (attempt == a) stop("摄像头断开"); else closeDevice(a);
                }
                @Override public void onError(CameraDevice c, int code) {
                    a.camera = c;
                    listener.event("系统回调 onError code=" + code + "；不重试");
                    if (attempt == a) stop("摄像头错误"); else closeDevice(a);
                }
                @Override public void onClosed(CameraDevice c) {
                    listener.event("系统回调 onClosed（本 App 设备已关闭）");
                    finishClosed(a);
                }
            }, main);
        } catch (CameraAccessException | RuntimeException e) {
            // After invoking openCamera, do not manufacture a confirmed release from a thrown error.
            listener.event("openCamera 失败：" + error(e) + "；本次不再尝试");
            stop("打开结果未确认");
        }
    }
    private boolean current(Attempt a) { return attempt == a && !a.closing; }
    private static boolean withinTrial(Attempt a) {
        return SystemClock.elapsedRealtime() - a.started < LIMIT_MS;
    }
    private void configure(Attempt a, CameraDevice camera) {
        if (!current(a) || !focused() || !withinTrial(a)) { stop("配置前失去前台或超时"); return; }
        try {
            camera.createCaptureSession(Collections.singletonList(a.surface),
                new CameraCaptureSession.StateCallback() {
                    @Override public void onConfigured(CameraCaptureSession session) {
                        if (!current(a)) { closeSession(session); closeDevice(a); return; }
                        if (!focused() || !withinTrial(a)) { closeSession(session); stop("配置回调时已失去前台或超时"); return; }
                        a.session = session;
                        try {
                            CaptureRequest.Builder request = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
                            request.addTarget(a.surface);
                            CaptureRequest built = request.build();
                            if (!current(a) || !focused() || !withinTrial(a)) { stop("提交预览前失去前台或超时"); return; }
                            session.setRepeatingRequest(built, null, main);
                            if (!current(a) || !focused() || !withinTrial(a)) { stop("预览提交后已失去前台或超时"); return; }
                            a.repeating = true;
                            listener.event("预览请求已提交；等待实际显示帧");
                        } catch (CameraAccessException | RuntimeException e) {
                            listener.event("启动预览失败：" + error(e)); stop("预览失败");
                        }
                    }
                    @Override public void onConfigureFailed(CameraCaptureSession session) {
                        closeSession(session);
                        if (current(a)) stop("预览会话配置失败"); else closeDevice(a);
                    }
                }, main);
        } catch (CameraAccessException | RuntimeException e) {
            listener.event("创建预览会话失败：" + error(e)); stop("配置失败");
        }
    }
    public void stop(String reason) {
        listener.frameVisible(false);
        Attempt a = attempt;
        if (a == null || a.closing) return;
        a.closing = true;
        a.repeating = false;
        if (a.deadline != null) main.removeCallbacks(a.deadline);
        listener.event("停止：" + reason + "；显示更新数=" + a.frames + "；耗时="
                + (SystemClock.elapsedRealtime() - a.started) + "ms");
        if (a.session != null) {
            try { a.session.stopRepeating(); } catch (CameraAccessException | RuntimeException e) {
                listener.event("停止请求：" + error(e));
            }
            try { a.session.close(); } catch (RuntimeException e) { listener.event("关闭会话：" + error(e)); }
            a.session = null;
        }
        closeDevice(a);
        listener.changed();
    }
    private void closeSession(CameraCaptureSession session) {
        try { session.close(); } catch (RuntimeException e) { listener.event("关闭会话：" + error(e)); }
    }
    private void closeDevice(Attempt a) {
        if (a.camera == null) return; // pending open: callback closes it; lease stays held.
        if (a.closeRequested) return;
        a.closeRequested = true;
        try { a.camera.close(); } catch (RuntimeException e) {
            listener.event("关闭未确认：" + error(e) + "；禁止再次打开");
        }
    }
    private void finishClosed(Attempt a) {
        if (a.surface != null && !a.surfaceReleased) {
            a.surfaceReleased = true;
            a.surface.release();
        }
        if (a.deadline != null) main.removeCallbacks(a.deadline);
        if (attempt == a) {
            listener.frameVisible(false);
            attempt = null;
        }
        LEASE.release(a.ticket);
        listener.changed();
    }

    @Override public void onSurfaceTextureAvailable(SurfaceTexture surface, int width, int height) {
        listener.changed();
    }
    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture surface, int width, int height) { }
    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture surface) {
        stop("预览面销毁");
        return true;
    }
    @Override public void onSurfaceTextureUpdated(SurfaceTexture surface) {
        Attempt a = attempt;
        if (a == null || !current(a) || !a.repeating) return;
        if (!focused() || !withinTrial(a)) {
            stop("前台或试验时限失效"); return;
        }
        if (a.frames < Integer.MAX_VALUE) a.frames++;
        if (a.frames == 1) {
            listener.event("收到首个 TextureView 显示更新；来源侧别仍未知");
            listener.frameVisible(true);
        }
    }
}
