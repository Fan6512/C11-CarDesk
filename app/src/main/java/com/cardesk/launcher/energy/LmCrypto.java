package com.cardesk.launcher.energy;

import android.util.Base64;

import org.json.JSONObject;

import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.spec.X509EncodedKeySpec;
import java.util.UUID;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * 零跑官方 App 的密码学原语。
 *
 * <p>算法与 {@code leapauto}（零跑智控，开源）的 {@code Crypto.kt} 逐位一致：
 * <ul>
 *   <li>手机号：RSA/ECB/PKCS1Padding，输出 URL-Safe Base64 并去掉 {@code =}</li>
 *   <li>旧链路签名：MD5(排序拼接值) 取第 8~23 位共 16 位小写 Hex</li>
 *   <li>新网关签名：HmacSHA256(signKey, 排序拼接值) 转 Hex</li>
 *   <li>signKey：JWT 第三段 ⊕ r2 ⊕ r3（取三者最短长度）</li>
 * </ul>
 */
public final class LmCrypto {

    private LmCrypto() {}

    /** 零跑 App 登录用的 RSA 公钥（X.509 / Base64）。 */
    public static final String PUBLIC_KEY =
            "MIGfMA0GCSqGSIb3DQEBAQUAA4GNADCBiQKBgQDHUIQKhkwNqJFTZPe98mC1lmpbY9r/+7PEWZg8ebqYXT3"
            + "sumKRaQ0zcoTx42x0iybmCRXy4CcZrgGAbwKzwqwNw0rFquJ6c7mgQA6k3lZU3p96qBlzK7DSkoFR6mO9"
            + "pjcd2hlJ8wH+IwI5b8IWWZhwVN/4cM7npG0S0zeRn3soEwIDAQAB";

    /** 32 位无横杠的 deviceId。 */
    public static String randomDeviceId() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    /** 5~7 位随机数（10000..10009999）。 */
    public static String randomNonce() {
        return String.valueOf(10000 + (int) (Math.random() * 10_000_000));
    }

    /** MD5 后取第 8~23 位（16 位小写 Hex）。 */
    public static String md5Short(String input) {
        String hex = hex(digest("MD5", input.getBytes(java.nio.charset.Charset.forName("UTF-8"))));
        return hex.substring(8, 24);
    }

    public static String sha256Hex(String input) {
        return hex(digest("SHA-256", input.getBytes(java.nio.charset.Charset.forName("UTF-8"))));
    }

    /** 直接对字节做 SHA-256（dexdump 之类的二进制校验用，避免字符串编码把字节改坏）。 */
    public static String sha256Hex(byte[] input) {
        return hex(digest("SHA-256", input));
    }

    public static String hmacSha256Hex(byte[] key, String input) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return hex(mac.doFinal(input.getBytes(java.nio.charset.Charset.forName("UTF-8"))));
        } catch (Exception e) {
            throw new IllegalStateException("HmacSHA256 不可用: " + e.getMessage());
        }
    }

    /** 手机号 RSA 加密 → URL-Safe Base64（去掉尾部 =）。 */
    public static String rsaEncryptPhone(String phone) {
        try {
            byte[] der = Base64.decode(PUBLIC_KEY, Base64.DEFAULT);
            java.security.PublicKey key = KeyFactory.getInstance("RSA")
                    .generatePublic(new X509EncodedKeySpec(der));
            Cipher cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding");
            cipher.init(Cipher.ENCRYPT_MODE, key);
            byte[] enc = cipher.doFinal(phone.getBytes(java.nio.charset.Charset.forName("UTF-8")));
            String b64 = Base64.encodeToString(enc, Base64.URL_SAFE | Base64.NO_WRAP);
            return b64.replace("=", "");
        } catch (Exception e) {
            throw new IllegalStateException("手机号加密失败: " + e.getMessage());
        }
    }

    /** signKey = JWT 第三段 ⊕ r2 ⊕ r3，长度取三者最小值。 */
    public static byte[] deriveSignKey(String accessToken, String r2, String r3) {
        String[] parts = accessToken.split("\\.");
        if (parts.length != 3) throw new IllegalStateException("accessToken 不是三段式 JWT");
        byte[] tail = base64UrlDecode(parts[2]);
        byte[] r2b = Base64.decode(r2, Base64.DEFAULT);
        byte[] r3b = Base64.decode(r3, Base64.DEFAULT);
        int len = Math.min(tail.length, Math.min(r2b.length, r3b.length));
        byte[] out = new byte[len];
        for (int i = 0; i < len; i++) {
            out[i] = (byte) (tail[i] ^ r2b[i] ^ r3b[i]);
        }
        return out;
    }

    /** JWT 的 exp（秒）→ 毫秒；解析失败返回 0。 */
    public static long jwtExpiryMs(String token) {
        String[] parts = token.split("\\.");
        if (parts.length != 3) return 0L;
        try {
            String payload = new String(base64UrlDecode(parts[1]), "UTF-8");
            long exp = new JSONObject(payload).optLong("exp");
            return exp > 0 ? exp * 1000L : 0L;
        } catch (Exception e) {
            return 0L;
        }
    }

    /** JWT 里 user_name 形如 {@code xxx;deviceId:abc123}，取出服务端绑定的 deviceId。 */
    public static String jwtDeviceId(String token) {
        String[] parts = token.split("\\.");
        if (parts.length != 3) return null;
        try {
            String payload = new String(base64UrlDecode(parts[1]), "UTF-8");
            String userName = new JSONObject(payload).optString("user_name", "");
            int idx = userName.indexOf("deviceId:");
            if (idx < 0) return null;
            String tail = userName.substring(idx + "deviceId:".length());
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < tail.length(); i++) {
                char c = tail.charAt(i);
                if (Character.isLetterOrDigit(c) || c == '_' || c == '-') sb.append(c);
                else break;
            }
            return sb.length() == 0 ? null : sb.toString();
        } catch (Exception e) {
            return null;
        }
    }

    public static byte[] base64UrlDecode(String input) {
        String normalized = input.replace('-', '+').replace('_', '/');
        StringBuilder sb = new StringBuilder(normalized);
        while (sb.length() % 4 != 0) sb.append('=');
        return Base64.decode(sb.toString(), Base64.DEFAULT);
    }

    private static byte[] digest(String alg, byte[] data) {
        try {
            return MessageDigest.getInstance(alg).digest(data);
        } catch (Exception e) {
            throw new IllegalStateException(alg + " 不可用: " + e.getMessage());
        }
    }

    public static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }
}
