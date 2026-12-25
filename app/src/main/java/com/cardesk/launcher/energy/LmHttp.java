package com.cardesk.launcher.energy;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.UnknownHostException;
import java.util.Locale;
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
            return new Resp(-1, describe(e));
        } finally {
            if (conn != null) {
                try { conn.disconnect(); } catch (Exception ignored) {}
            }
        }
    }

    /**
     * 把底层网络/证书异常拆成可读的中文根因提示。
     *
     * <p>之前直接把 {@code SSLHandshakeException} 的整段 message 丢到登录框里，
     * 用户只能看到一长串 "SSLHandshakeException: ..." 却不知道怎么办。车机上最常见的
     * 三类根因是：系统时间不对（证书尚未生效/已过期）、系统 CA 被裁剪（缺 DigiCert 根证书）、
     * 网络代理或 DNS 异常；这里按异常链逐层识别，给出对应处理建议。
     */
    private static String describe(Exception e) {
        StringBuilder kinds = new StringBuilder();
        StringBuilder chain = new StringBuilder();
        Throwable t = e;
        for (int depth = 0; t != null && depth < 8; depth++) {
            if (kinds.length() > 0) kinds.append(" > ");
            kinds.append(t.getClass().getSimpleName());
            chain.append(' ').append(t.getClass().getSimpleName())
                    .append(' ').append(t.getMessage() == null ? "" : t.getMessage());
            Throwable cause = t.getCause();
            if (cause == t) break;
            t = cause;
        }
        String low = chain.toString().toLowerCase(Locale.ROOT);

        if (low.contains("notyetvalid") || low.contains("not yet valid")) {
            return "安全连接失败：车机时间早于服务器证书生效时间，请先把车机日期校准到当前时间后重试（" + kinds + "）";
        }
        if (low.contains("expired")) {
            return "安全连接失败：服务器证书已过期或车机时间不正确，请校准车机日期后重试（" + kinds + "）";
        }
        if (low.contains("trust anchor") || low.contains("unable to find valid certification path")
                || low.contains("certpathvalidator")) {
            return "安全连接失败：系统证书库不受信任（缺少 DigiCert 根证书），请检查车机时间并确认系统 CA 未被裁剪（" + kinds + "）";
        }
        if ((low.contains("hostname") && (low.contains("not verified") || low.contains("not match")))
                || low.contains("no name matching") || low.contains("no subject alternative")) {
            return "安全连接失败：证书域名与零跑服务器不匹配，可能被代理劫持，请检查网络环境（" + kinds + "）";
        }
        if (low.contains("ssl") || low.contains("handshake") || low.contains("certificate")
                || low.contains("certpath")) {
            return "安全连接失败：TLS 握手或证书校验未通过，请检查车机时间、系统证书与网络代理（" + kinds + "）";
        }
        if (e instanceof UnknownHostException || low.contains("unknownhost")) {
            return "无法解析零跑服务器域名，请检查车机网络连接（" + kinds + "）";
        }
        if (e instanceof SocketTimeoutException || low.contains("timed out") || low.contains("timeout")) {
            return "连接零跑服务器超时，请检查车机网络后重试（" + kinds + "）";
        }
        if (e instanceof ConnectException || low.contains("connection refused") || low.contains("failed to connect")) {
            return "无法连接零跑服务器，请检查车机网络后重试（" + kinds + "）";
        }
        if (e instanceof SocketException || low.contains("connection reset") || low.contains("broken pipe")) {
            return "网络连接中断，请检查车机网络后重试（" + kinds + "）";
        }
        if (e instanceof MalformedURLException) {
            return "请求地址格式错误（" + kinds + "）";
        }
        String detail = e.getMessage();
        if (detail != null && detail.length() > 120) detail = detail.substring(0, 120) + "…";
        return "网络请求失败：" + kinds + (detail == null || detail.isEmpty() ? "" : " " + detail);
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
