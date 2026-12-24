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

    public synchronized void save() {
        if (sp == null) return;
        SharedPreferences.Editor e = sp.edit();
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
    }

    /** 退出登录：清凭证，保留 deviceId 与 VIN（下次登录少一步）。 */
    public synchronized void clearAuth() {
        oldAccountId = "";
        oldToken = "";
        oldRefreshToken = "";
        oldTokenAt = 0L;
        accessToken = "";
        refreshToken = "";
        signKey = null;
        accessExpiresAt = 0L;
        accountId = "";
        appRegion = "";
        appCenter = "";
        save();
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
