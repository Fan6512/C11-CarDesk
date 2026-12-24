package com.cardesk.launcher.energy;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Map;

/**
 * 极简 HTTP 客户端。
 *
 * <p>为什么不用 OkHttp：本工程是离线构建（{@code --offline}，无网下载依赖），
 * 所以只用 JDK 自带的 {@link HttpURLConnection}。零跑接口只用到 GET / POST-JSON 两种，
 * 这点能力足够。
 */
public final class LmHttp {

    private LmHttp() {}

    private static final int CONNECT_TIMEOUT = 12000;
    private static final int READ_TIMEOUT = 20000;

    public static final class Resp {
        public final int code;
        public final String body;

        Resp(int code, String body) {
            this.code = code;
            this.body = body == null ? "" : body;
        }

        public boolean ok() {
            return code >= 200 && code < 300;
        }
    }

    public static Resp get(String url, Map<String, String> headers) {
        return request("GET", url, headers, null, null);
    }

    public static Resp postJson(String url, Map<String, String> headers, String json) {
        return request("POST", url, headers, json, "application/json; charset=utf-8");
    }

    public static Resp postEmpty(String url, Map<String, String> headers) {
        // 短信验证码接口用 POST 但 body 为空，业务参数全在 query 上
        return request("POST", url, headers, "", "application/x-www-form-urlencoded");
    }

    public static Resp requestForm(String url, Map<String, String> headers, String form) {
        return request("POST", url, headers, form, "application/x-www-form-urlencoded; charset=utf-8");
    }

    private static Resp request(String method, String url,
                               Map<String, String> headers, String body, String contentType) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setRequestMethod(method);
            conn.setConnectTimeout(CONNECT_TIMEOUT);
            conn.setReadTimeout(READ_TIMEOUT);
            conn.setInstanceFollowRedirects(true);
            conn.setUseCaches(false);
            if (headers != null) {
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    if (e.getKey() == null || e.getValue() == null) continue;
                    conn.setRequestProperty(e.getKey(), e.getValue());
                }
            }
            if (body != null) {
                conn.setDoOutput(true);
                if (contentType != null) conn.setRequestProperty("Content-Type", contentType);
                byte[] payload = body.getBytes("UTF-8");
                conn.setFixedLengthStreamingMode(payload.length);
                OutputStream out = conn.getOutputStream();
                try {
                    out.write(payload);
                    out.flush();
                } finally {
                    try { out.close(); } catch (Exception ignored) {}
                }
            }
            int code = conn.getResponseCode();
            InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            String text = in == null ? "" : readAll(in);
            return new Resp(code, text);
        } catch (Exception e) {
            return new Resp(-1, "网络异常: " + e.getClass().getSimpleName()
                    + (e.getMessage() == null ? "" : " " + e.getMessage()));
        } finally {
            if (conn != null) {
                try { conn.disconnect(); } catch (Exception ignored) {}
            }
        }
    }

    private static String readAll(InputStream in) throws Exception {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return new String(bos.toByteArray(), "UTF-8");
        } finally {
            try { in.close(); } catch (Exception ignored) {}
        }
    }
}
