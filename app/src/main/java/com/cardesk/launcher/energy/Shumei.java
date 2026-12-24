package com.cardesk.launcher.energy;

import android.content.Context;
import android.os.Build;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import dalvik.system.DexClassLoader;

/**
 * 数美（Shumei）设备指纹。
 *
 * <p>零跑的登录接口要一个 {@code smDeviceId}，由数美反欺诈 SDK 在本地采样生成。
 * 服务端拿它做风控判定 —— 缺了它、或者随便编一个，都会返回
 * {@code {"code":1023,"msg":"您的账号环境疑似高风险"}}（之前逆向时就是卡在这里）。
 *
 * <p>做法和开源的「零跑智控」一致：把 {@code assets/shumei.dex} 落到 codeCacheDir，
 * 用 {@link DexClassLoader} 加载，native 库 {@code libsmsdk.so} 从 APK 的 lib 目录搜。
 * 全程反射调用，不依赖编译期符号，SDK 换版本也不用改代码。
 */
public final class Shumei {

    private Shumei() {}

    private static final String TAG = "Shumei";

    /** 与零跑官方 App 内嵌 SDK 相同的组织标识。 */
    private static final String ORGANIZATION = "mRCScLRggvJAYnjU7WgS";
    private static final String APP_ID = "default";
    private static final String PUBLIC_KEY =
            "MIIDLzCCAhegAwIBAgIBMDANBgkqhkiG9w0BAQUFADAyMQswCQYDVQQGEwJDTjELMAkGA1UECwwCU00xFjAU"
            + "BgNVBAMMDWUuaXNodW1laS5jb20wHhcNMjMwMzEzMDcwMDM4WhcNNDMwMzA4MDcwMDM4WjAyMQswCQYDVQQG"
            + "EwJDTjELMAkGA1UECwwCU00xFjAUBgNVBAMMDWUuaXNodW1laS5jb20wggEiMA0GCSqGSIb3DQEBAQUAA4IB"
            + "DwAwggEKAoIBAQCeaT5VtCQdHxs8vJYrn5v+gcIuHHK46wVD+EmHJoQyfG0po4/TJiqLNTMkmXRkSpnNXQkI"
            + "1ISa8WJEdx98bEeh+k0PejTeMnMnh/N3pl0RoQwUJdSZ2JGYv7wI2G0T2yaltVLE9SfuJ94CS2jS1sMqR5T"
            + "ZNgDncGdNnTWmU+JBjyHvw4WDukIE+ut6XTmXOFuc2M/sUENGpAmDKydIba8eE+UqczskLeHHZEK3OIBb/rX"
            + "RceA2Ev0OS3E8+440XNj1rSEM6GDowJstX0g4AHVlXyfIX9Q5CUt8ou2yLM/sV2DoyOZhlO8VOVlROyoEPSJ"
            + "2zB4PXT5Wh59REeU6fOjXAgMBAAGjUDBOMB0GA1UdDgQWBBRPX/BD6jvfsAAvNtuIQG3MJEAb+jAfBgNVHSME"
            + "GDAWgBRPX/BD6jvfsAAvNtuIQG3MJEAb+jAMBgNVHRMEBTADAQH/MA0GCSqGSIb3DQEBBQUAA4IBAQAan9/t"
            + "QSgVH4ecCzqK+0t96mkNt/w14k3QFD0ix5UehTrk3d4v2fJ9Vf4RzWe2MsM6VfXIgRJwNi1msYiz+Z1flsDa"
            + "Vuw0RZGaAbPKkidbsd6nL8EQfL/VANi7P31G6u1/Nk3E8bfAAnFesYogVK0/T/WlXhJo1P9/HXRaKPydoS0u"
            + "8uNPR4RN0aPeKglOYlzykcmCFDowNsMmq4ktYOtyuyTNQm2HkHYPREbkxr5nnvQwrzlvARnqH9Fu/4ZIQxMSZ"
            + "tQnCVLmQ3FO0eICDw/jAXrCnWAgtgc9kNNonaEnXItp/KQliEPlMvOTNyklffwKQwiCDC5OXTIVBQj5prsR";

    private static final long TIMEOUT_MS = 12000;

    private static volatile Class<?> sdkClass;
    private static volatile String failure;

    public static boolean isReady() {
        return sdkClass != null;
    }

    public static String lastError() {
        return failure == null ? "" : failure;
    }

    /** 初始化 SDK。失败不抛异常，返回 false，原因记在 {@link #lastError()}。 */
    public static synchronized boolean init(Context context) {
        if (sdkClass != null) return true;
        Context app = context.getApplicationContext();
        try {
            File dex = prepareDex(app);
            String libDir = app.getApplicationInfo().nativeLibraryDir;
            DexClassLoader loader = new DexClassLoader(
                    dex.getAbsolutePath(), app.getCodeCacheDir().getAbsolutePath(), libDir,
                    app.getClassLoader());
            sdkClass = bootSdk(app, loader);
            failure = null;
            Logger.info(TAG, "设备安全组件就绪（" + Build.SUPPORTED_ABIS[0] + "）");
            return true;
        } catch (Throwable t) {
            failure = describe(t);
            Logger.warn(TAG, "设备安全组件初始化失败：" + failure);
            return false;
        }
    }

    /** 取指纹串；任何异常都退化成空串，由调用方决定怎么提示。 */
    public static String deviceId(Context context) {
        if (!init(context)) return "";
        try {
            return requestDeviceId(sdkClass, TIMEOUT_MS);
        } catch (Throwable t) {
            failure = describe(t);
            Logger.warn(TAG, "取设备指纹失败：" + failure);
            return "";
        }
    }

    // ── 内部 ──

    private static Class<?> bootSdk(Context context, ClassLoader loader) throws Exception {
        Class<?> sm = loader.loadClass("com.ishumei.smantifraud.SmAntiFraud");
        Class<?> optionCls = loader.loadClass("com.ishumei.smantifraud.SmAntiFraud$SmOption");
        Object option = optionCls.getConstructor().newInstance();
        optionCls.getMethod("setOrganization", String.class).invoke(option, ORGANIZATION);
        optionCls.getMethod("setAppId", String.class).invoke(option, APP_ID);
        optionCls.getMethod("setPublicKey", String.class).invoke(option, PUBLIC_KEY);
        optionCls.getMethod("setUsingHttps", boolean.class).invoke(option, true);
        // 车机没有这些权限/信息，关掉采集，避免 SDK 内部空指针
        Set<String> notCollect = new HashSet<>();
        notCollect.add("wifiip");
        notCollect.add("bssid");
        notCollect.add("ssid");
        notCollect.add("oaid");
        notCollect.add("locationCls");
        optionCls.getMethod("setNotCollect", Set.class).invoke(option, notCollect);

        Object ok = sm.getMethod("create", Context.class, optionCls).invoke(null, context, option);
        if (!Boolean.TRUE.equals(ok)) throw new IllegalStateException("SmAntiFraud.create 返回 false");
        return sm;
    }

    private static String requestDeviceId(Class<?> sm, long timeoutMs) throws Exception {
        final ClassLoader loader = sm.getClassLoader();
        final Class<?> callbackCls = loader.loadClass("com.ishumei.smantifraud.SmAntiFraud$IDeviceIdCallback");
        final CountDownLatch latch = new CountDownLatch(1);
        final String[] result = new String[1];
        final Throwable[] error = new Throwable[1];

        InvocationHandler handler = new InvocationHandler() {
            @Override public Object invoke(Object proxy, Method method, Object[] args) {
                String name = method.getName();
                if ("onResult".equals(name)) {
                    if (args != null && args.length > 0 && args[0] instanceof String) {
                        result[0] = (String) args[0];
                    }
                    latch.countDown();
                    return null;
                }
                if ("equals".equals(name)) return proxy == (args == null ? null : args[0]);
                if ("hashCode".equals(name)) return System.identityHashCode(proxy);
                if ("toString".equals(name)) return "SmDeviceIdCallback";
                return null;
            }
        };
        Object proxy = Proxy.newProxyInstance(loader, new Class<?>[]{callbackCls}, handler);
        try {
            sm.getMethod("getDeviceId", callbackCls).invoke(null, proxy);
        } catch (Throwable t) {
            error[0] = t;
        }
        if (error[0] != null && latch.getCount() > 0) {
            // 有的版本回调是同步返回的，抛出时也要看一眼有没有结果
            throw new IllegalStateException("getDeviceId 调用失败: " + error[0]);
        }
        if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) {
            throw new IllegalStateException("取设备指纹超时（" + timeoutMs + "ms）");
        }
        String id = result[0];
        if (id == null || id.trim().isEmpty()) throw new IllegalStateException("SDK 未返回指纹");
        return id.trim();
    }

    /** 把 assets 里的 dex 落到 codeCacheDir（校验 sha256，避免半截文件被复用）。 */
    private static File prepareDex(Context context) throws Exception {
        byte[] asset = readAsset(context, "shumei.dex");
        if (asset.length == 0) throw new IllegalStateException("assets/shumei.dex 为空");
        File dir = new File(context.getCodeCacheDir(), "device-security");
        if (!dir.isDirectory() && !dir.mkdirs()) {
            throw new IllegalStateException("无法创建 codeCacheDir/device-security");
        }
        String digest = LmCrypto.sha256Hex(asset);
        File target = new File(dir, "shumei-" + digest + ".dex");
        if (target.isFile() && target.length() == asset.length) return target;
        File tmp = File.createTempFile("shumei-", ".dex", dir);
        FileOutputStream fos = new FileOutputStream(tmp);
        try {
            fos.write(asset);
            fos.getFD().sync();
        } finally {
            try { fos.close(); } catch (Exception ignored) {}
        }
        if (target.exists()) target.delete();
        if (!tmp.renameTo(target)) throw new IllegalStateException("无法写入 dex 文件");
        return target;
    }

    private static byte[] readAsset(Context context, String name) throws Exception {
        InputStream in = context.getAssets().open(name);
        try {
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toByteArray();
        } finally {
            try { in.close(); } catch (Exception ignored) {}
        }
    }

    private static String describe(Throwable t) {
        Throwable cause = t;
        while (cause.getCause() != null && cause.getCause() != cause) cause = cause.getCause();
        String msg = cause.getMessage();
        return cause.getClass().getSimpleName() + (msg == null ? "" : ": " + msg);
    }
}
