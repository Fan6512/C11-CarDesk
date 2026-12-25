package com.cardesk.launcher.energy;

import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.os.Handler;
import android.os.Looper;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 顶栏油量区域点击后弹出的窗口。
 *
 * <p>未登录：手机号 + 短信验证码登录（零跑官方只有这一种登录方式，没有密码登录接口）。
 * 已登录：显示账号 / 车辆 / 上次同步时间，可立即刷新或退出登录。
 *
 * <p>登录成功后凭证落在 {@link LmSession}，之后 {@link EnergyCloud} 用它查车况，
 * 电量与油量都变成服务端给的准确值。
 */
public final class LoginDialog {

    private LoginDialog() {}

    private static final Handler UI = new Handler(Looper.getMainLooper());

    public static void show(Context ctx) {
        if (ctx == null) return;
        LmSession session;
        try {
            session = LmSession.load(ctx);
        } catch (Exception e) {
            Toast.makeText(ctx, "读取登录状态失败", Toast.LENGTH_SHORT).show();
            return;
        }
        if (session.isLoggedIn()) showAccount(ctx, session);
        else showLogin(ctx);
    }

    // ───────────────────────────────────────────── 已登录：账号面板

    private static void showAccount(final Context ctx, final LmSession session) {
        final EnergyCloud.Snap s = EnergyCloud.last();

        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(22);
        box.setPadding(pad, pad, pad, Ui.dp(6));

        box.addView(row(ctx, "账号", session.maskedPhone().isEmpty() ? "—" : session.maskedPhone()));
        box.addView(row(ctx, "车辆", session.vin.isEmpty() ? "未同步" : session.vin));
        if (!session.carType.isEmpty()) {
            box.addView(row(ctx, "车型", session.carType));
        }
        String when = "—";
        if (s != null && s.ts > 0) {
            when = new SimpleDateFormat("M月d日 HH:mm:ss", Locale.CHINA).format(new Date(s.ts))
                    + (s.stale ? "（旧值）" : "");
        }
        box.addView(row(ctx, "上次同步", when));
        if (s != null && s.hasData) {
            StringBuilder sb = new StringBuilder();
            if (s.soc >= 0) sb.append("电量 ").append(s.soc).append("%");
            if (s.fuel >= 0) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append("油量 ").append(s.fuel).append("%");
            } else if (s.fuelKm >= 0) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append("燃油续航 ").append(s.fuelKm).append(" km");
            }
            if (sb.length() > 0) box.addView(row(ctx, "当前读数", sb.toString()));
        }
        if (s != null && s.note != null && !s.note.isEmpty()) {
            TextView note = Ui.text(ctx, s.note, 17f, Ui.TXT3, false);
            note.setPadding(0, Ui.dp(8), 0, 0);
            box.addView(note);
        }

        new AlertDialog.Builder(ctx)
                .setTitle("零跑账号")
                .setView(box)
                .setPositiveButton("立即刷新", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        EnergyCloud.refreshNow();
                        Toast.makeText(ctx, "正在从服务器拉取…", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNeutralButton("退出登录", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        confirmLogout(ctx, session);
                    }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    private static void confirmLogout(final Context ctx, final LmSession session) {
        new AlertDialog.Builder(ctx)
                .setTitle("退出登录")
                .setMessage("退出后清除云端车辆读数，顶栏仍可使用有效本地读数。")
                .setPositiveButton("退出", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        if (!session.clearAuth()) {
                            Toast.makeText(ctx, "登录状态已变化，请重新核对", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        EnergyCloud.refreshNow();
                        Toast.makeText(ctx, "已退出登录", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private static View row(Context c, String label, String value) {
        LinearLayout r = Ui.row(c);
        r.setPadding(0, Ui.dp(5), 0, Ui.dp(5));
        TextView l = Ui.text(c, label, 18f, Ui.TXT3, false);
        l.setWidth(Ui.dp(88));
        r.addView(l);
        TextView v = Ui.text(c, value, 19f, Ui.TXT, false);
        r.addView(v, Ui.lp(0, -2, 1f));
        return r;
    }

    // ───────────────────────────────────────────── 未登录：登录表单

    private static void showLogin(final Context ctx) {
        final LmSession cached = LmSession.load(ctx);

        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(22);
        box.setPadding(pad, pad, pad, Ui.dp(6));

        TextView hint = Ui.text(ctx, "用零跑 App 的账号登录。填手机号 → 收验证码 → 登录，之后电量油量直接读服务器。",
                17f, Ui.TXT2, false);
        hint.setLineSpacing(Ui.dp(4), 1f);
        box.addView(hint, Ui.lp(-1, -2));

        final EditText phone = new EditText(ctx);
        phone.setHint("手机号");
        phone.setInputType(InputType.TYPE_CLASS_PHONE);
        phone.setSingleLine(true);
        phone.setTextColor(Ui.TXT);
        phone.setHintTextColor(Ui.TXT3);
        phone.setTextSize(20f);
        phone.setFilters(new InputFilter[]{new InputFilter.LengthFilter(11)});
        if (cached.phone != null && cached.phone.length() == 11) phone.setText(cached.phone);
        LinearLayout.LayoutParams plp = Ui.lp(-1, Ui.dp(52));
        plp.topMargin = Ui.dp(14);
        box.addView(phone, plp);

        LinearLayout codeRow = Ui.row(ctx);
        codeRow.setGravity(Gravity.CENTER_VERTICAL);

        final EditText code = new EditText(ctx);
        code.setHint("短信验证码");
        code.setInputType(InputType.TYPE_CLASS_NUMBER);
        code.setSingleLine(true);
        code.setTextColor(Ui.TXT);
        code.setHintTextColor(Ui.TXT3);
        code.setTextSize(20f);
        code.setFilters(new InputFilter[]{new InputFilter.LengthFilter(8)});
        codeRow.addView(code, Ui.lp(0, Ui.dp(52), 1f));

        final TextView sendBtn = Ui.text(ctx, "获取验证码", 18f, 0xFF2563EB, true);
        sendBtn.setGravity(Gravity.CENTER);
        sendBtn.setBackground(Ui.strokeBg(0xFFFFFFFF, 10, 0xFF2563EB, 1.2f));
        LinearLayout.LayoutParams slp = Ui.lp(Ui.dp(126), Ui.dp(52));
        slp.leftMargin = Ui.dp(10);
        codeRow.addView(sendBtn, slp);

        LinearLayout.LayoutParams clp = Ui.lp(-1, -2);
        clp.topMargin = Ui.dp(10);
        box.addView(codeRow, clp);

        final TextView status = Ui.text(ctx, "", 17f, Ui.TXT3, false);
        status.setPadding(0, Ui.dp(12), 0, 0);
        status.setLineSpacing(Ui.dp(4), 1f);
        box.addView(status, Ui.lp(-1, -2));

        final AlertDialog dlg = new AlertDialog.Builder(ctx)
                .setTitle("登录零跑账号")
                .setView(box)
                .setPositiveButton("登录", null)
                .setNegativeButton("取消", null)
                .create();

        final int[] countdown = new int[]{0};
        final Runnable[] ticker = new Runnable[1];
        ticker[0] = new Runnable() {
            @Override public void run() {
                if (countdown[0] <= 0) {
                    sendBtn.setText("获取验证码");
                    sendBtn.setEnabled(true);
                    return;
                }
                sendBtn.setText(countdown[0] + "s");
                sendBtn.setEnabled(false);
                countdown[0]--;
                UI.postDelayed(ticker[0], 1000);
            }
        };

        sendBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                final String p = phone.getText().toString().trim();
                if (!p.matches("1\\d{10}")) {
                    status.setTextColor(0xFFD14343);
                    status.setText("手机号要 11 位");
                    return;
                }
                status.setTextColor(Ui.TXT3);
                status.setText("正在发送验证码…");
                sendBtn.setEnabled(false);
                new Thread(new Runnable() {
                    @Override public void run() {
                        String err = null;
                        try {
                            new LmApi(ctx).sendSms(p);
                        } catch (Exception e) {
                            err = e.getMessage();
                        }
                        final String msg = err;
                        UI.post(new Runnable() {
                            @Override public void run() {
                                if (msg == null) {
                                    status.setTextColor(Ui.TXT3);
                                    status.setText("验证码已发送，注意查收短信");
                                    countdown[0] = 60;
                                    UI.post(ticker[0]);
                                } else {
                                    sendBtn.setEnabled(true);
                                    status.setTextColor(0xFFD14343);
                                    status.setText(msg);
                                }
                            }
                        });
                    }
                }, "lm-sms").start();
            }
        });

        dlg.setOnShowListener(new DialogInterface.OnShowListener() {
            @Override public void onShow(DialogInterface d) {
                Window w = dlg.getWindow();
                if (w != null) {
                    w.setLayout((int) (ctx.getResources().getDisplayMetrics().widthPixels * 0.52f),
                            ViewGroup.LayoutParams.WRAP_CONTENT);
                }
                new Thread(new Runnable() {
                    @Override public void run() {
                        Shumei.init(ctx);
                    }
                }, "shumei-warmup").start();

                dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        final String p = phone.getText().toString().trim();
                        final String c = code.getText().toString().trim();
                        if (!p.matches("1\\d{10}")) {
                            status.setTextColor(0xFFD14343);
                            status.setText("手机号要 11 位");
                            return;
                        }
                        if (c.length() < 4) {
                            status.setTextColor(0xFFD14343);
                            status.setText("请填短信验证码");
                            return;
                        }
                        status.setTextColor(Ui.TXT3);
                        status.setText("登录中…（首次要初始化设备验证，可能十几秒）");
                        doLogin(ctx, dlg, status, p, c);
                    }
                });
            }
        });

        dlg.show();
    }

    /** 执行登录：手机号 + 短信验证码，一次性请求，没有任何安全验证（滑块）环节。 */
    private static void doLogin(final Context ctx, final AlertDialog dlg, final TextView status,
                                final String phone, final String code) {
        new Thread(new Runnable() {
            @Override public void run() {
                final LmApi api = new LmApi(ctx);
                String err = null;
                try {
                    api.loginWithSms(phone, code);
                } catch (Exception e) {
                    err = e.getMessage() == null ? "登录失败" : e.getMessage();
                }
                final String msg = err;
                UI.post(new Runnable() {
                    @Override public void run() {
                        if (msg == null) {
                            if (!EnergyCloud.refreshForSession(api.session())) {
                                status.setTextColor(0xFFD14343);
                                status.setText("登录会话已变化，请重新核对");
                                return;
                            }
                            try { dlg.dismiss(); } catch (Exception ignored) {}
                            Toast.makeText(ctx, "登录成功", Toast.LENGTH_SHORT).show();
                        } else {
                            status.setTextColor(0xFFD14343);
                            status.setText(msg);
                            Logger.warn("Login", "登录失败: " + msg);
                        }
                    }
                });
            }
        }, "lm-login").start();
    }
}
