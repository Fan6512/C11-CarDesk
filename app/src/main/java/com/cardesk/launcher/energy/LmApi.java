package com.cardesk.launcher.energy;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 零跑官方云接口客户端（阻塞式，必须在后台线程调用）。
 *
 * <p>协议来自开源的 {@code leapauto}（零跑智控），与其 {@code LeapmotorApi.kt} 保持一致：
 *
 * <pre>
 * 1) 短信验证码下发  GET  appuser.leapmotor.cn/app-user/applogin/compliance/sendmessagecode
 * 2) 短信登录        POST appuser.leapmotor.cn/app-user/applogin/check_login_with_phone
 * 3) 换网关凭证      POST app-gw-global-master/base/base-user/account/v1/login
 * 4) 车辆列表        GET  app-gw-global-master/app/app-global-service/v1/vehicle/list
 * 5) 车辆路由        GET  .../v1/vehicle/getCarRoute?vin=...
 * 6) 车况信号        POST {appRegion}/app/app-signal-service/signal/info/query   body={"vin":...}
 * </pre>
 *
 * <p>两套签名：<b>旧链路</b>是 MD5 截断（第 8~23 位），<b>新网关</b>是 HmacSHA256，
 * 密钥由网关下发的 {@code accessToken} 尾段与 {@code signParam.r2/r3} 异或得到。
 * 参与签名的字段键名 ASCII 升序排序，<b>只拼值、不拼键名</b>。
 */
public final class LmApi {

    public static final String APP_USER_HOST = "https://appuser.leapmotor.cn";
    public static final String GLOBAL_HOST = "https://app-gw-global-master.leapmotor.com";

    private static final long ACCESS_REFRESH_LEEWAY_MS = 5 * 60 * 1000L;
    /** 业务失败（网络、服务端拒绝、未登录等）。 */
    public static final class ApiException extends Exception {
        public final String stage;

        public ApiException(String message, String stage) {
            super(message);
            this.stage = stage;
        }
    }

    private final Context context;
    private final LmSession session;

    public LmApi(Context context) {
        this.context = context.getApplicationContext();
        this.session = LmSession.load(this.context);
    }

    public LmSession session() {
        return session;
    }

    // ────────────────────────────────────────────────────────── 1. 短信

    public void sendSms(String phone) throws ApiException {
        String cipher = LmCrypto.rsaEncryptPhone(phone.trim());
        String url = APP_USER_HOST + "/app-user/applogin/compliance/sendmessagecode"
                + "?phoneNo=" + enc(cipher);
        LmHttp.Resp r = LmHttp.get(url, oldAppHeaders(false));
        JSONObject json = parse(r, "sendmessagecode");
        String code = businessCode(json);
        if (!"0".equals(code) && !"200".equals(code)) {
            throw new ApiException("发送验证码失败：" + friendly(json, code), "sendmessagecode");
        }
    }

    // ────────────────────────────────────────────────────────── 2. 登录

    /**
     * 短信验证码登录 + 换网关凭证。纯手机号 + 验证码两条参数，不含任何安全验证（滑块）参数。
     */
    public void loginWithSms(String phone, String smsCode) throws ApiException {
        // Serialize explicit login with cloud reads, but never hold the session monitor across HTTP.
        synchronized (EnergyCloud.FETCH_LOCK) {
            loginWithSmsLocked(phone, smsCode);
        }
    }

    private void loginWithSmsLocked(String phone, String smsCode) throws ApiException {
        if (!session.isCurrentIdentity()) throw new ApiException("登录会话已变化", "auth");
        String smId = Shumei.deviceId(context);
        if (smId.isEmpty()) {
            throw new ApiException("设备验证组件未就绪：" + Shumei.lastError()
                    + "（可能是车机系统限制了组件加载）", "device_verification");
        }
        Map<String, String> q = new LinkedHashMap<>();
        q.put("phoneNoCiphertext", LmCrypto.rsaEncryptPhone(phone.trim()));
        q.put("smsCode", smsCode.trim());
        q.put("deviceID", session.deviceId);
        q.put("smDeviceId", smId);
        q.put("os", "android");
        q.put("pageUrl", "");
        StringBuilder url = new StringBuilder(
                APP_USER_HOST + "/app-user/applogin/check_login_with_phone?");
        boolean first = true;
        for (Map.Entry<String, String> e : q.entrySet()) {
            if (!first) url.append('&');
            first = false;
            url.append(enc(e.getKey())).append('=').append(enc(e.getValue()));
        }
        if (!session.isCurrentIdentity()) throw new ApiException("登录会话已变化", "auth");
        LmHttp.Resp r = LmHttp.postEmpty(url.toString(), oldAppHeaders(false));
        JSONObject json = parse(r, "check_login_with_phone");

        JSONObject auth = findAuthNode(json);
        String biz = businessCode(json);
        boolean okBiz = biz == null || "0".equals(biz) || "200".equals(biz);
        if (auth != null && okBiz) {
            String accountId = optScalar(auth, "accountId");
            String token = optString(auth, "token");
            if (accountId != null && !accountId.isEmpty() && token != null && !token.isEmpty()) {
                if (!session.beginAuth()) throw new ApiException("登录会话已变化", "auth");
                session.phone = phone.trim();
                session.oldAccountId = accountId;
                session.oldToken = token;
                session.oldRefreshToken = optStringOr(auth, "refreshToken", "");
                session.oldTokenAt = System.currentTimeMillis();
                try {
                    session.oldTokenExpiredSec = Long.parseLong(optScalarOr(auth, "tokenExpired", "21600"));
                } catch (Exception ignored) {
                    session.oldTokenExpiredSec = 21600L;
                }
                exchangeNewGateway();
                // 车辆列表只是让顶栏快点有数，失败了不算登录失败 —— 后面查车况会再拉
                try {
                    ensureVehicle();
                } catch (Exception e) {
                    Logger.warn("LmApi", "登录成功但拉车辆列表失败");
                }
                if (!session.publishAuth()) throw new ApiException("登录会话已变化", "auth");
                return;
            }
        }

        // 风控：服务端判定设备环境异常时会回 risk_type。已去掉滑块兜底，直接给出可读提示。
        JSONObject data = json.optJSONObject("data");
        String riskType = data != null ? optString(data, "risk_type") : null;
        if (riskType == null) riskType = optString(json, "risk_type");
        if (riskType != null) {
            throw new ApiException("该设备环境被判定为高风险，登录被拦下。"
                    + "换个网络或稍后再试；也可以先在手机上的零跑 App 登录一次再回来",
                    "check_login_with_phone");
        }
        throw new ApiException("登录失败：" + friendly(json, biz), "check_login_with_phone");
    }

    // ────────────────────────────────────────────── 3. 网关凭证

    private void exchangeNewGateway() throws ApiException {
        requireCurrentSession();
        if (session.oldToken == null || session.oldToken.isEmpty()) {
            throw new ApiException("未登录（缺少旧 token）", "gateway_login");
        }
        Map<String, String> params = new LinkedHashMap<>();
        params.put("identifier", session.oldAccountId);
        params.put("identifierType", "1");
        params.put("security", session.oldToken);

        JSONObject body = new JSONObject();
        try {
            body.put("identifier", session.oldAccountId);
            body.put("identifierType", "1");
            body.put("security", session.oldToken);
        } catch (Exception ignored) {}

        LmHttp.Resp r = LmHttp.postJson(
                GLOBAL_HOST + "/base/base-user/account/v1/login",
                newGatewayHeaders(params, false, null), body.toString());
        JSONObject json = parse(r, "gateway_login");
        applyNewAuth(json);
    }

    private void refreshGatewayToken() throws ApiException {
        requireCurrentSession();
        if (session.refreshToken == null || session.refreshToken.isEmpty()) {
            throw new ApiException("缺少 refreshToken", "gateway_refresh");
        }
        Map<String, String> params = new LinkedHashMap<>();
        params.put("refreshToken", session.refreshToken);
        JSONObject body = new JSONObject();
        try { body.put("refreshToken", session.refreshToken); } catch (Exception ignored) {}
        LmHttp.Resp r = LmHttp.postJson(
                GLOBAL_HOST + "/base/base-user/token/v1/refresh",
                newGatewayHeaders(params, true, null), body.toString());
        applyNewAuth(parse(r, "gateway_refresh"));
    }

    private void refreshOldToken() throws ApiException {
        requireCurrentSession();
        if (session.phone == null || session.phone.isEmpty()) {
            throw new ApiException("旧 token 续期需要手机号，请重新登录", "old_refresh");
        }
        Map<String, String> params = new LinkedHashMap<>();
        params.put("accountId", session.oldAccountId);
        params.put("accountNumber", LmCrypto.rsaEncryptPhone(session.phone));
        Map<String, String> signed = oldSignedParams(params, true);

        Map<String, String> headers = oldAppHeaders(true);
        headers.put("XFX-CDN-CROSS-REFRESH-NODE", session.oldRefreshToken);

        StringBuilder url = new StringBuilder(
                APP_USER_HOST + "/app-user/appuseroperate/getnewtoken?");
        boolean first = true;
        for (Map.Entry<String, String> e : signed.entrySet()) {
            if (!first) url.append('&');
            first = false;
            url.append(enc(e.getKey())).append('=').append(enc(e.getValue()));
        }
        LmHttp.Resp r = LmHttp.get(url.toString(), headers);
        JSONObject json = parse(r, "old_refresh");
        JSONObject data = json.optJSONObject("data");
        if (data == null) data = json;
        String token = optString(data, "token");
        String code = businessCode(json);
        boolean success = "0".equals(code) || "200".equals(code) || json.optBoolean("success");
        if (token == null || token.isEmpty() || !success) {
            throw new ApiException("旧 token 续期失败：" + friendly(json, code), "old_refresh");
        }
        session.oldToken = token;
        session.oldRefreshToken = optStringOr(data, "refreshToken", session.oldRefreshToken);
        session.oldTokenAt = System.currentTimeMillis();
        saveCurrentSession();
        try {
            exchangeNewGateway();
        } catch (Exception ignored) {
            // 换网关失败不影响旧 token 续期结果，下次查车况时会再试
        }
    }

    private void applyNewAuth(JSONObject json) throws ApiException {
        JSONObject data = json.optJSONObject("data");
        if (data == null) data = findNode(json, new String[]{"accessToken"});
        if (data == null) {
            throw new ApiException("网关登录响应缺少 accessToken：" + snippet(json), "gateway_login");
        }
        String accessToken = optString(data, "accessToken");
        JSONObject signParam = data.optJSONObject("signParam");
        String r2 = signParam == null ? "" : optStringOr(signParam, "r2", "");
        String r3 = signParam == null ? "" : optStringOr(signParam, "r3", "");
        if (accessToken == null || accessToken.isEmpty() || r2.isEmpty() || r3.isEmpty()) {
            throw new ApiException("网关登录响应缺少 signParam.r2/r3", "gateway_login");
        }
        session.accessToken = accessToken;
        session.signKey = LmCrypto.deriveSignKey(accessToken, r2, r3);
        session.refreshToken = optStringOr(data, "refreshToken", "");
        session.accountId = session.oldAccountId;
        long exp = LmCrypto.jwtExpiryMs(accessToken);
        if (exp <= 0) {
            long sec = data.optLong("tokenExpireTime", 0L);
            exp = sec > 0 ? System.currentTimeMillis() + sec * 1000L : 0L;
        }
        session.accessExpiresAt = exp;

        // 服务端会把 deviceId 绑进 JWT，签名必须改用这个，
        // 否则后续每个请求都会因为 deviceId 不一致被拒。
        String bound = LmCrypto.jwtDeviceId(accessToken);
        if (bound != null && !bound.isEmpty()) session.deviceId = bound;
        saveCurrentSession();
    }

    // ────────────────────────────────────────────────── 4. 车辆

    /** 登录后调一次：拉车辆列表 + 路由，把 vin / carType / appRegion 存好。 */
    public void ensureVehicle() throws ApiException {
        if (session.vin != null && !session.vin.isEmpty()
                && session.appRegion != null && !session.appRegion.isEmpty()) {
            return;
        }
        if (session.vin == null || session.vin.isEmpty()) {
            JSONObject list = gatewayFetch(GLOBAL_HOST
                    + "/app/app-global-service/v1/vehicle/list", "GET", null, null, null);
            List<JSONObject> cars = new ArrayList<>();
            collect(list, cars, new String[]{"vin"});
            if (cars.isEmpty()) {
                throw new ApiException("账号下没有绑定车辆", "vehicle_list");
            }
            JSONObject car = cars.get(0);
            session.vin = optString(car, "vin");
            String carType = optStringOr(car, "carType",
                    optStringOr(car, "cartype", optStringOr(car, "model", "")));
            JSONObject modelParam = car.optJSONObject("modelParam");
            if ((carType == null || carType.isEmpty()) && modelParam != null) {
                carType = optStringOr(modelParam, "carType", "");
            }
            session.carType = carType == null ? "" : carType;
            saveCurrentSession();
        }
        if (session.appRegion == null || session.appRegion.isEmpty()) {
            Map<String, String> p = new LinkedHashMap<>();
            p.put("vin", session.vin);
            JSONObject route = gatewayFetch(GLOBAL_HOST
                    + "/app/app-global-service/v1/vehicle/getCarRoute", "GET", p, null, null);
            JSONObject node = route.optJSONObject("data");
            if (node == null) node = findNode(route, new String[]{"appRegion"});
            if (node == null) throw new ApiException("车辆路由缺少 appRegion", "car_route");
            session.appRegion = optStringOr(node, "appRegion", GLOBAL_HOST);
            session.appCenter = optStringOr(node, "appCenter", "");
            saveCurrentSession();
        }
    }

    // ────────────────────────────────────────────── 5. 车况信号

    /**
     * 查一次车况，返回原始 signalMap（键是数字信号 ID，值是字符串）。
     *
     * <p>关键 ID：{@code 1204}=电量%、{@code 100003}=高精电量、{@code 3235}=油量%、
     * {@code 3256/3259}=燃油续航（标准/动态）、{@code 3257/3260}=纯电续航、{@code 3261}=综合续航。
     */
    public JSONObject querySignalMap() throws ApiException {
        requireCurrentSession();
        ensureVehicle();
        JSONObject body = new JSONObject();
        try { body.put("vin", session.vin); } catch (Exception ignored) {}
        Map<String, String> params = new LinkedHashMap<>();
        params.put("vin", session.vin);
        JSONObject resp = gatewayFetch(session.appRegion + "/app/app-signal-service/signal/info/query",
                "POST", params, body, null);
        JSONObject map = findNode(resp, new String[]{"signalMap"});
        if (map != null) {
            JSONObject inner = map.optJSONObject("signalMap");
            if (inner != null) map = inner;
        } else {
            map = resp.optJSONObject("signalMap");
        }
        if (map == null || map.length() == 0) {
            throw new ApiException("车况接口未返回 signalMap：" + snippet(resp), "signal_query");
        }
        requireCurrentSession();
        return map;
    }

    private void saveCurrentSession() throws ApiException {
        if (!session.save()) throw new ApiException("登录会话已变化", "auth");
    }

    private void requireCurrentSession() throws ApiException {
        if (!session.isCurrent()) throw new ApiException("登录会话已变化", "auth");
    }

    // ────────────────────────────────────────────── 请求与签名

    private JSONObject gatewayFetch(String url, String method,
                                    Map<String, String> params,
                                    JSONObject jsonBody,
                                    Map<String, String> formBody) throws ApiException {
        requireCurrentSession();
        ensureFreshAccessToken();
        requireCurrentSession();
        Map<String, String> query = "GET".equals(method) ? params : null;
        JSONObject resp = doGateway(url, method, params, query, jsonBody, formBody);
        if (isAuthFailure(resp)) {
            requireCurrentSession();
            refreshAccessTokenWithFallback();
            requireCurrentSession();
            resp = doGateway(url, method, params, query, jsonBody, formBody);
        }
        return resp;
    }

    private JSONObject doGateway(String url, String method, Map<String, String> params,
                                 Map<String, String> query, JSONObject jsonBody,
                                 Map<String, String> formBody) throws ApiException {
        String target = url;
        if (query != null && !query.isEmpty()) {
            StringBuilder sb = new StringBuilder(url);
            sb.append(url.contains("?") ? '&' : '?');
            boolean first = true;
            for (Map.Entry<String, String> e : query.entrySet()) {
                if (e.getValue() == null) continue;
                if (!first) sb.append('&');
                first = false;
                sb.append(enc(e.getKey())).append('=').append(enc(e.getValue()));
            }
            target = sb.toString();
        }
        Map<String, String> headers = newGatewayHeaders(params, true, null);
        LmHttp.Resp r;
        if (jsonBody != null) {
            r = LmHttp.postJson(target, headers, jsonBody.toString());
        } else if (formBody != null) {
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, String> e : formBody.entrySet()) {
                if (sb.length() > 0) sb.append('&');
                sb.append(enc(e.getKey())).append('=').append(enc(e.getValue()));
            }
            r = LmHttp.requestForm(target, headers, sb.toString());
        } else if ("GET".equals(method)) {
            r = LmHttp.get(target, headers);
        } else {
            r = LmHttp.postEmpty(target, headers);
        }
        return parse(r, target.substring(target.lastIndexOf('/') + 1));
    }

    private void ensureFreshAccessToken() throws ApiException {
        if (session.accessToken == null || session.accessToken.isEmpty() || session.signKey == null) {
            if (session.oldToken != null && !session.oldToken.isEmpty()) {
                exchangeNewGateway();
                return;
            }
            throw new ApiException("未登录", "auth");
        }
        if (session.accessExpiresAt > 0
                && session.accessExpiresAt - System.currentTimeMillis() <= ACCESS_REFRESH_LEEWAY_MS) {
            refreshAccessTokenWithFallback();
        }
    }

    private void refreshAccessTokenWithFallback() {
        String before = session.accessToken;
        try {
            refreshGatewayToken();
            return;
        } catch (Exception ignored) {}
        try {
            refreshOldToken();
        } catch (Exception ignored) {}
        if (before != null && before.equals(session.accessToken)) {
            try { exchangeNewGateway(); } catch (Exception ignored) {}
        }
    }

    // ── 签名 ──

    private Map<String, String> oldAppHeaders(boolean withToken) {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("User-Agent", "okhttp/4.9.3");
        h.put("APPPlatform", "Android");
        h.put("APPVersion", LmSession.APP_VERSION);
        h.put("APPImei", session.deviceId);
        h.put("C-VERSIONS", "APP");
        h.put("XFX-CDN-VRS", "v4");
        if (withToken && session.oldToken != null && !session.oldToken.isEmpty()) {
            h.put("XFX-CDN-CROSS-NODE", session.oldToken);
        }
        return h;
    }

    private Map<String, String> oldSignedParams(Map<String, String> params, boolean withRefreshToken) {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("timespan", String.valueOf(System.currentTimeMillis()));
        map.put("nonce", LmCrypto.randomNonce());
        map.put("deviceID", session.deviceId);
        if (withRefreshToken) map.put("refreshtoken", session.oldRefreshToken);
        else map.put("token", session.oldToken);
        if (params != null) map.putAll(params);
        String signStr = LmCrypto.md5Short(sortAndConcat(map));
        map.remove(withRefreshToken ? "refreshtoken" : "token");
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : map.entrySet()) {
            if (e.getValue() != null) out.put(e.getKey(), e.getValue());
        }
        out.put("signStr", signStr);
        return out;
    }

    private Map<String, String> newGatewayHeaders(Map<String, String> params,
                                                  boolean needLogin,
                                                  byte[] signKeyOverride) throws ApiException {
        String nonce = LmCrypto.randomNonce();
        String timestamp = String.valueOf(System.currentTimeMillis());
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("source", "leapmotor");
        headers.put("channel", "1");
        headers.put("acceptLanguage", "zh-CN");
        headers.put("x-region", "CN");
        headers.put("x-api-signature-version", "2.0");
        headers.put("digest", "");
        headers.put("version", LmSession.APP_VERSION);
        headers.put("deviceType", "android");
        headers.put("nonce", nonce);
        headers.put("timestamp", timestamp);
        headers.put("deviceId", session.deviceId);
        headers.put("userId", nonNull(session.accountId.isEmpty() ? session.oldAccountId : session.accountId));
        headers.put("carvin", nonNull(session.vin));
        headers.put("cartype", nonNull(session.carType));
        headers.put("x-subversion", LmSession.SUB_VERSION);

        Map<String, String> signHeaders = new LinkedHashMap<>();
        signHeaders.put("acceptLanguage", "zh-CN");
        signHeaders.put("channel", "1");
        signHeaders.put("deviceId", session.deviceId);
        signHeaders.put("deviceType", "android");
        signHeaders.put("nonce", nonce);
        signHeaders.put("source", "leapmotor");
        signHeaders.put("timestamp", timestamp);
        signHeaders.put("version", LmSession.APP_VERSION);

        String signBase = sortAndConcat(signHeaders, params);
        if (needLogin) {
            if (session.accessToken == null || session.accessToken.isEmpty()) {
                throw new ApiException("未完成网关登录", "auth");
            }
            headers.put("token", session.accessToken);
            headers.put("userId", nonNull(session.accountId));
            byte[] key = signKeyOverride != null ? signKeyOverride : session.signKey;
            if (key == null) throw new ApiException("缺少签名密钥", "auth");
            headers.put("sign", LmCrypto.hmacSha256Hex(key, signBase));
        } else {
            headers.put("sign", LmCrypto.sha256Hex(signBase));
        }
        return headers;
    }

    /** 合并多个 map（后者覆盖前者，null 值跳过），按键名升序，只拼值。 */
    private static String sortAndConcat(Map<String, String>... maps) {
        TreeMap<String, String> merged = new TreeMap<>();
        for (Map<String, String> m : maps) {
            if (m == null) continue;
            for (Map.Entry<String, String> e : m.entrySet()) {
                if (e.getValue() != null) merged.put(e.getKey(), e.getValue());
            }
        }
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : merged.entrySet()) sb.append(e.getValue());
        return sb.toString();
    }

    // ── 解析助手 ──

    private JSONObject parse(LmHttp.Resp r, String stage) throws ApiException {
        if (r.code == -1) {
            throw new ApiException(r.body, stage);
        }
        if (!r.ok()) {
            throw new ApiException("HTTP " + r.code + "：" + snippetText(r.body), stage);
        }
        if (r.body.trim().isEmpty()) {
            throw new ApiException("服务端返回空内容", stage);
        }
        try {
            return new JSONObject(r.body);
        } catch (Exception e) {
            throw new ApiException("非 JSON 响应：" + snippetText(r.body), stage);
        }
    }

    private static String businessCode(JSONObject json) {
        for (String key : new String[]{"result", "code", "status"}) {
            String v = optScalar(json, key);
            if (v != null) return v;
        }
        return null;
    }

    private static boolean isAuthFailure(JSONObject resp) {
        String code = businessCode(resp);
        if ("401".equals(code) || "403".equals(code)) return true;
        String msg = (optStringOr(resp, "msg", "") + optStringOr(resp, "message", "")
                + optStringOr(resp, "error", "")).toLowerCase();
        boolean hasToken = msg.contains("token") || msg.contains("登录") || msg.contains("鉴权") || msg.contains("认证");
        boolean hasExpired = msg.contains("expire") || msg.contains("invalid") || msg.contains("过期")
                || msg.contains("失效") || msg.contains("无效") || msg.contains("重新登录");
        return hasToken && hasExpired;
    }

    /** 把服务端的错误码/文案翻成能看懂的提示。 */
    private static String friendly(JSONObject json, String code) {
        String msg = optStringOr(json, "msg", optStringOr(json, "message", ""));
        if (msg.contains("临时管制")) return "登录触发安全风控临时管制，请过一会儿再试";
        if (msg.contains("验证码") && (msg.contains("过期") || msg.contains("失效"))) return "验证码已失效，请重新获取";
        if (msg.contains("验证码") && (msg.contains("错误") || msg.contains("不正确"))) return "验证码错误，请检查后重试";
        if (msg.contains("频繁")) return "请求过于频繁，请稍后再试";
        if (msg.contains("高风险") || "1023".equals(code)) return "账号环境被判定为高风险（设备指纹未被接受）";
        if (!msg.isEmpty()) return msg + "（code=" + code + "）";
        return "服务端拒绝请求（code=" + code + "）";
    }

    private static JSONObject findAuthNode(Object root) {
        return findNode(root, new String[]{"accountId"});
    }

    /** 深度优先找第一个同时含有全部指定键的对象；命中 signalMap 时优先返回其外层 data。 */
    private static JSONObject findNode(Object node, String[] keys) {
        if (node instanceof JSONObject) {
            JSONObject o = (JSONObject) node;
            boolean all = true;
            for (String k : keys) {
                if (!o.has(k)) { all = false; break; }
            }
            if (all) return o;
            java.util.Iterator<String> it = o.keys();
            while (it.hasNext()) {
                JSONObject found = findNode(o.opt(it.next()), keys);
                if (found != null) return found;
            }
        } else if (node instanceof JSONArray) {
            JSONArray arr = (JSONArray) node;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject found = findNode(arr.opt(i), keys);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static void collect(Object node, List<JSONObject> out, String[] keys) {
        if (node instanceof JSONObject) {
            JSONObject o = (JSONObject) node;
            boolean all = true;
            for (String k : keys) {
                if (!o.has(k) || optStringOr(o, k, "").length() < 8) { all = false; break; }
            }
            if (all) out.add(o);
            java.util.Iterator<String> it = o.keys();
            while (it.hasNext()) collect(o.opt(it.next()), out, keys);
        } else if (node instanceof JSONArray) {
            JSONArray arr = (JSONArray) node;
            for (int i = 0; i < arr.length(); i++) collect(arr.opt(i), out, keys);
        }
    }

    private static String optString(JSONObject o, String key) {
        Object v = o.opt(key);
        if (v == null || v == JSONObject.NULL) return null;
        if (v instanceof String) return (String) v;
        return null;
    }

    private static String optStringOr(JSONObject o, String key, String def) {
        String v = optString(o, key);
        return v == null ? def : v;
    }

    private static String optScalar(JSONObject o, String key) {
        Object v = o.opt(key);
        if (v == null || v == JSONObject.NULL) return null;
        if (v instanceof String) return (String) v;
        if (v instanceof Number) return String.valueOf(v);
        return null;
    }

    private static String optScalarOr(JSONObject o, String key, String def) {
        String v = optScalar(o, key);
        return v == null ? def : v;
    }

    private static String nonNull(String s) {
        return s == null ? "" : s;
    }

    private static String snippet(JSONObject o) {
        String s = o == null ? "" : o.toString();
        return s.length() > 240 ? s.substring(0, 240) + "…" : s;
    }

    private static String snippetText(String s) {
        if (s == null) return "";
        String t = s.replace('\n', ' ').trim();
        return t.length() > 240 ? t.substring(0, 240) + "…" : t;
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s == null ? "" : s, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            return s;
        }
    }
}
