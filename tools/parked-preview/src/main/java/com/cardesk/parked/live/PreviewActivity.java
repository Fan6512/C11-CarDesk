package com.cardesk.parked.live;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.TextureView;
import android.view.View;
import android.widget.*;
import com.cardesk.launcher.blind.parked.ParkedCameraPreview;
import java.util.*;

public final class PreviewActivity extends Activity {
    private static final int CAMERA_REQUEST = 31, EXPORT_REQUEST = 41;
    private final ArrayDeque<String> log = new ArrayDeque<>();
    private final long origin = SystemClock.elapsedRealtime();
    private ParkedCameraPreview preview;
    private TextView state, cover, logView;
    private Button listButton, openButton, stopButton;
    private CheckBox parked;
    private Spinner cameraList;
    private List<String> displayed = Collections.emptyList();
    private String pendingExport;
    private int dp(int n) { return Math.round(n * getResources().getDisplayMetrics().density); }

    private TextView label(LinearLayout col, String text, int sp) {
        TextView v = new TextView(this);
        v.setText(text); v.setTextSize(sp);
        v.setPadding(0, dp(4), 0, dp(4)); col.addView(v);
        return v;
    }
    private Button button(LinearLayout col, String text, View.OnClickListener action) {
        Button v = new Button(this); v.setText(text); v.setOnClickListener(action);
        col.addView(v); return v;
    }
    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(16), dp(12), dp(16), dp(12));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(col);
        setContentView(scroll);
        label(col, "C11 · 驻车实时预览", 23);
        label(col, "Camera2 公开接口试验 · 非原乐盯物理直出 · 禁止行驶使用", 16);
        label(col, "先停稳挂 P 挡，退出原车 360 / 倒车 / 录像，关闭其他补盲应用。一次只开一路，15 秒请求关闭，等待系统确认。若原车画面异常立即退出，恢复正常前不要开车。", 15);
        state = label(col, "", 16);
        FrameLayout area = new FrameLayout(this);
        area.setBackgroundColor(Color.BLACK);
        TextureView texture = new TextureView(this);
        area.addView(texture, new FrameLayout.LayoutParams(-1, -1));
        cover = new TextView(this);
        cover.setGravity(Gravity.CENTER);
        cover.setTextColor(Color.WHITE);
        cover.setBackgroundColor(Color.BLACK);
        cover.setText("未显示真实画面");
        area.addView(cover, new FrameLayout.LayoutParams(-1, -1));
        col.addView(area, new LinearLayout.LayoutParams(-1, dp(240)));
        listButton = button(col, "授权 / 列出摄像头", v -> {
            if (!preview.hasPermission()) {
                addLog("用户请求 Android CAMERA 权限");
                requestPermissions(new String[]{Manifest.permission.CAMERA}, CAMERA_REQUEST);
            } else preview.listCameras();
        });
        cameraList = new Spinner(this);
        col.addView(cameraList);
        cameraList.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View v, int position, long id) {
                if (parked != null) parked.setChecked(false); refresh();
            }
            @Override public void onNothingSelected(AdapterView<?> p) { refresh(); }
        });
        parked = new CheckBox(this);
        parked.setText("我确认已驻车，其他摄像头功能已退出");
        col.addView(parked);
        parked.setOnCheckedChangeListener((b, value) -> refresh());
        openButton = button(col, "开始 15 秒真实预览", v -> {
            String id = selectedId();
            boolean agreed = parked.isChecked();
            preview.start(id, agreed);
            parked.setChecked(false);
            refresh();
        });
        stopButton = button(col, "立即停止", v -> preview.stop("手动停止"));
        button(col, "复制完整试验日志", v -> {
            preview.stop("复制日志");
            String report = report();
            ((ClipboardManager)getSystemService(Context.CLIPBOARD_SERVICE))
                    .setPrimaryClip(ClipData.newPlainText("C11 真实预览日志", report));
            Toast.makeText(this, "日志已复制", Toast.LENGTH_SHORT).show();
        });
        button(col, "导出日志 TXT", v -> {
            preview.stop("导出日志");
            pendingExport = report();
            try {
                startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE).setType("text/plain")
                        .putExtra(Intent.EXTRA_TITLE, "C11-parked-live.txt"), EXPORT_REQUEST);
            } catch (RuntimeException e) {
                pendingExport = null; addLog("文件选择器不可用：" + e.getClass().getSimpleName());
            }
        });
        button(col, "结束试验并退出", v -> { preview.stop("退出"); finish(); });
        logView = label(col, "", 13);
        label(col, "基于 CarDesk（Bigcaibird/cardesk），PolyForm Noncommercial 1.0.0；仅非商业驻车验收。", 12);

        preview = new ParkedCameraPreview(this, texture, new ParkedCameraPreview.Listener() {
            @Override public void event(String text) { addLog(text); }
            @Override public void changed() { refresh(); }
            @Override public void frameVisible(boolean visible) {
                cover.setVisibility(visible ? View.INVISIBLE : View.VISIBLE);
                state.setText(visible ? "已收到真实显示更新；摄像头侧别未验证" : "暂无可用实时画面（停止或等待）");
            }
        });
        addLog("启动测试 APK 0.1，Android API=" + Build.VERSION.SDK_INT + "；不自动打开摄像头");
        refresh();
    }

    private String selectedId() {
        int n = cameraList.getSelectedItemPosition();
        return n > 0 && n <= displayed.size() ? displayed.get(n - 1) : "";
    }
    private void refresh() {
        if (preview == null || parked == null || openButton == null) return;
        List<String> current = preview.cameraIds();
        if (!current.equals(displayed) || cameraList.getAdapter() == null) {
            String prev = selectedId();
            displayed = current;
            List<String> choices = new ArrayList<>();
            choices.add("请选择一路（不推断左右）");
            for (String id : displayed) choices.add("Camera ID " + id);
            ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, choices);
            adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
            cameraList.setAdapter(adapter);
            int index = displayed.indexOf(prev);
            cameraList.setSelection(index >= 0 ? index + 1 : 0);
            parked.setChecked(false);
        }
        String id = selectedId();
        boolean available = preview.explicitlyAvailable(id);
        if (cover.getVisibility() == View.VISIBLE) {
            String chosen = id.isEmpty() ? "未选择摄像头" : "ID " + id + (available ? " · 系统报告可用" : " · 忙或可用性未知");
            state.setText(chosen + (preview.busy() ? " · 正在试验/等待关闭" : preview.hasAttempted() ? " · 本次试验结束，退出后再试" : ""));
        }
        listButton.setEnabled(!preview.busy() && !preview.hasAttempted());
        cameraList.setEnabled(!preview.busy() && !preview.hasAttempted());
        parked.setEnabled(!preview.busy() && !preview.hasAttempted() && available);
        openButton.setEnabled(parked.isChecked() && preview.canStart(id));
        stopButton.setEnabled(preview.busy());
        if (logView != null) logView.setText(report());
    }
    private void addLog(String text) {
        if (log.size() >= 180) log.removeFirst();
        log.addLast((SystemClock.elapsedRealtime() - origin) + "ms " + text);
        if (logView != null) logView.setText(report());
    }
    private String report() {
        return "C11 驻车 Camera2 真实预览 0.1\n状态：" + (preview == null ? "未初始化" : preview.trialStatus()) + "\n" + String.join("\n", log);
    }
    @Override protected void onResume() {
        super.onResume();
        if (preview != null) preview.resume();
    }
    @Override protected void onPause() {
        if (preview != null) preview.pause();
        super.onPause();
    }
    @Override public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (preview != null) {
            if (!focus) preview.focusLost();
            refresh();
        }
    }
    @Override protected void onDestroy() {
        if (preview != null) preview.destroy();
        super.onDestroy();
    }
    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code == CAMERA_REQUEST) {
            addLog("CAMERA 权限：" + (preview.hasPermission() ? "系统已授予，重新点列出按钮" : "未授予；不打开任何摄像头"));
            refresh();
        }
    }
    @Override protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code != EXPORT_REQUEST) return;
        String report = pendingExport;
        pendingExport = null;
        if (result != RESULT_OK || data == null || data.getData() == null || report == null) return;
        try {
            if (!"content".equals(data.getData().getScheme())) throw new IllegalArgumentException();
            try (java.io.OutputStream out = getContentResolver().openOutputStream(data.getData())) {
                if (out == null) throw new java.io.IOException();
                out.write(report.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            Toast.makeText(this, "已导出日志", Toast.LENGTH_SHORT).show();
        } catch (Exception e) { addLog("导出失败：" + e.getClass().getSimpleName()); }
    }
}
