package com.cardesk.launcher.energy;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;

/**
 * 零跑账号会话的落盘存储。
 *
 * <p>两级凭证：<b>旧 token</b>（{@code appuser.leapmotor.cn} 发的，用于换网关凭证与远控签名）
 * 和<b>新网关 accessToken</b>（JWT，带 signParam 派生的 HMAC 密钥，查车况用它）。
 * 两者都要存，因为续期是链式的：旧 token 过期 → 重新换网关 token。
 *
 * <p>只落在应用私有目录（未 root 的车机上其他 App 读不到），不进日志。
 */
public final class LmSession {

    private static final String PREF = "leap-session";

    private static final String K_SESSION_ID = "sessionId";
    private static final String K_REVISION = "revision";
    private static final String K_DEVICE_ID = "deviceId";
    private static final String K_PHONE = "phone";
    private static final String K_OLD_ACCOUNT = "oldAccountId";
    private static final String K_OLD_TOKEN = "oldToken";
    private static final String K_OLD_REFRESH = "oldRefreshToken";
    private static final String K_OLD_AT = "oldTokenAt";
    private static final String K_OLD_EXPIRED = "oldTokenExpired";
    private static final String K_ACCESS = "accessToken";
    private static final String K_REFRESH = "refreshToken";
    private static final String K_SIGN_KEY = "signKey";
    private static final String K_ACCESS_EXP = "accessExpiresAt";
    private static final String K_ACCOUNT = "accountId";
    private static final String K_VIN = "vin";
    private static final String K_CAR_TYPE = "carType";
    private static final String K_REGION = "appRegion";
    private static final String K_CENTER = "appCenter";

    private static SharedPreferences sp;

    // ── 会话字段（内存态，save() 时同步落盘） ──
    private String sessionId = "";
    private long revision;
    private boolean stagedLogin;
    public String deviceId = "";
    public String phone = "";
    public String oldAccountId = "";
    public String oldToken = "";
    public String oldRefreshToken = "";
    public long oldTokenAt = 0L;
    public long oldTokenExpiredSec = 21600L;
    public String accessToken = "";
    public String refreshToken = "";
    public byte[] signKey;
    public long accessExpiresAt = 0L;
    public String accountId = "";
    public String vin = "";
    public String carType = "";
    public String appRegion = "";
    public String appCenter = "";

    /** 固定参数，与零跑官方 App 1.23.00 一致；服务端会校验版本头。 */
    public static final String APP_VERSION = "1.23.00";
    public static final String SUB_VERSION = "3.24.5-1";

    private LmSession() {}

    public static synchronized LmSession load(Context context) {
        LmSession s = new LmSession();
        if (context == null) {
            s.deviceId = LmCrypto.randomDeviceId();
            return s;
        }
        if (sp == null) {
            sp = context.getApplicationContext().getSharedPreferences(PREF, Context.MODE_PRIVATE);
        }
        s.sessionId = sp.getString(K_SESSION_ID, "");
        if (s.sessionId.isEmpty()) {
            s.sessionId = java.util.UUID.randomUUID().toString();
            sp.edit().putString(K_SESSION_ID, s.sessionId).apply();
        }
        s.revision = sp.getLong(K_REVISION, 0L);
        s.deviceId = sp.getString(K_DEVICE_ID, "");
        s.phone = sp.getString(K_PHONE, "");
        s.oldAccountId = sp.getString(K_OLD_ACCOUNT, "");
        s.oldToken = sp.getString(K_OLD_TOKEN, "");
        s.oldRefreshToken = sp.getString(K_OLD_REFRESH, "");
        s.oldTokenAt = sp.getLong(K_OLD_AT, 0L);
        s.oldTokenExpiredSec = sp.getLong(K_OLD_EXPIRED, 21600L);
        s.accessToken = sp.getString(K_ACCESS, "");
        s.refreshToken = sp.getString(K_REFRESH, "");
        String sk = sp.getString(K_SIGN_KEY, "");
        s.signKey = sk.isEmpty() ? null : Base64.decode(sk, Base64.DEFAULT);
        s.accessExpiresAt = sp.getLong(K_ACCESS_EXP, 0L);
        s.accountId = sp.getString(K_ACCOUNT, "");
        s.vin = sp.getString(K_VIN, "");
        s.carType = sp.getString(K_CAR_TYPE, "");
        s.appRegion = sp.getString(K_REGION, "");
        s.appCenter = sp.getString(K_CENTER, "");
        if (s.deviceId.isEmpty()) {
            s.deviceId = LmCrypto.randomDeviceId();
            s.save();
        }
        return s;
    }

    public boolean save() {
        synchronized (LmSession.class) {
            if (!isCurrent()) return false;
            // Intermediate login credentials stay private to the login attempt.
            return stagedLogin || write();
        }
    }

    private boolean write() {
        SharedPreferences.Editor e = sp.edit();
        e.putString(K_SESSION_ID, sessionId);
        revision = sp.getLong(K_REVISION, 0L) + 1;
        e.putLong(K_REVISION, revision);
        e.putString(K_DEVICE_ID, deviceId);
        e.putString(K_PHONE, phone);
        e.putString(K_OLD_ACCOUNT, oldAccountId);
        e.putString(K_OLD_TOKEN, oldToken);
        e.putString(K_OLD_REFRESH, oldRefreshToken);
        e.putLong(K_OLD_AT, oldTokenAt);
        e.putLong(K_OLD_EXPIRED, oldTokenExpiredSec);
        e.putString(K_ACCESS, accessToken);
        e.putString(K_REFRESH, refreshToken);
        e.putString(K_SIGN_KEY, signKey == null ? "" : Base64.encodeToString(signKey, Base64.NO_WRAP));
        e.putLong(K_ACCESS_EXP, accessExpiresAt);
        e.putString(K_ACCOUNT, accountId);
        e.putString(K_VIN, vin);
        e.putString(K_CAR_TYPE, carType);
        e.putString(K_REGION, appRegion);
        e.putString(K_CENTER, appCenter);
        e.apply();
        return true;
    }

    String identity() { return sessionId; }

    boolean isCurrentIdentity() {
        synchronized (LmSession.class) {
            return sp != null && !sessionId.isEmpty() && sessionId.equals(sp.getString(K_SESSION_ID, ""));
        }
    }

    boolean isCurrent() {
        synchronized (LmSession.class) {
            return isCurrentIdentity() && (stagedLogin || revision == sp.getLong(K_REVISION, 0L));
        }
    }

    /** Stage a successful SMS response in memory. Polling still sees the prior committed session. */
    boolean beginAuth() {
        synchronized (LmSession.class) {
            if (!isCurrentIdentity() || stagedLogin) return false;
            stagedLogin = true;
            clearGatewayAndVehicle();
            return true;
        }
    }

    /** Publish only after gateway exchange; a concurrent login/logout invalidates this attempt. */
    boolean publishAuth() {
        synchronized (LmSession.class) {
            if (!stagedLogin || !isCurrentIdentity() || !isLoggedIn()
                    || accessToken.isEmpty() || signKey == null || signKey.length == 0) return false;
            rotateIdentity();
            stagedLogin = false;
            return write();
        }
    }

    // Opaque in-process lease. Readers holding a downstream cache lock must never
    // acquire the session monitor. Only publish/login and logout rotate this token.
    private static volatile Object epoch = new Object();
    static Object epoch() { return epoch; }

    private void rotateIdentity() {
        epoch = new Object();
        sessionId = java.util.UUID.randomUUID().toString();
    }

    private void clearGatewayAndVehicle() {
        accessToken = "";
        refreshToken = "";
        signKey = null;
        accessExpiresAt = 0L;
        accountId = "";
        vin = "";
        carType = "";
        appRegion = "";
        appCenter = "";
    }

    /** 退出登录：清凭证及车辆绑定，保留 deviceId。 */
    public boolean clearAuth() {
        synchronized (LmSession.class) {
            // A dialog may predate a token refresh, but may never log out a new account.
            if (!isCurrentIdentity() || stagedLogin) return false;
            rotateIdentity();
            oldAccountId = "";
            oldToken = "";
            oldRefreshToken = "";
            oldTokenAt = 0L;
            clearGatewayAndVehicle();
            return write();
        }
    }

    /** 有旧 token 就算登录过（网关 token 可以再换）。 */
    public boolean isLoggedIn() {
        return oldToken != null && !oldToken.isEmpty();
    }

    /** 手机号脱敏：138****8000。 */
    public String maskedPhone() {
        String p = phone == null ? "" : phone.trim();
        if (p.length() != 11) return p;
        return p.substring(0, 3) + "****" + p.substring(7);
    }
}
