package com.cardesk.launcher.energy;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONObject;

/**
 * 车辆读数：电量 / 油量，走<b>零跑官方云接口</b>。
 *
 * <p>早期版本靠 adb 读车机日志，精度不行：油量百分比在本地根本不存在（VHAL 19 个属性、
 * 162 个 XML 节点、34 个车控 APK 字符串里都没有），只能拿「自上次加油里程」反推，
 * 和仪表会漂。现在改成和官方 App 同一条通道，直接拿服务端算好的值：
 *
 * <pre>
 * 1204    电量百分比         100003  高精电量（一位小数）
 * 3235    油量百分比（增程）  3256/3259 燃油续航（标准 / 动态）
 * 3257/3260 纯电续航          3261    综合续航
 * </pre>
 *
 * <p>取数节奏按需求设定：<b>前台每 30 秒一次，退到后台立刻停，回到前台马上拉一次</b>。
 * 后台完全不发请求 —— 既不耗流量，也避免和官方 App 抢 refreshToken 轮换。
 */
public final class EnergyCloud {

    private EnergyCloud() {}

    /** 轮询间隔：30 秒（2026-12-12 由 50 秒缩短，状态栏读数跟车变得更快）。 */
    private static final long INTERVAL_MS = 30_000L;

    /** 一次采集的结果。数值为 -1 表示没取到（不是 0）。 */
    public static final class Snap {
        public int soc = -1;          // 电量 %（1204）
        public float socPrecise = -1; // 高精电量（100003）
        public int fuel = -1;         // 油量 %（3235）
        public int fuelKm = -1;       // 燃油续航 km（3259 优先，其次 3256）
        public int rangeEv = -1;      // 纯电续航 km
        public int rangeTotal = -1;   // 综合续航 km
        public boolean charging;      // 1149 == 1
        public boolean hasData;       // 至少读到一个有效值
        public boolean stale;         // 本轮失败，展示的是上次缓存
        public boolean loggedIn;      // 是否有登录凭证
        public long ts;               // 采集时刻
        public String vin = "";
        public String note = "";      // 失败原因 / 提示
    }

    public interface Listener {
        void onSnap(Snap s);
    }

    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static final Object LOCK = new Object();
    /** 串行化云端 HTTP 拉取，避免 30s 轮询与用户点「云端辅助识别」并发打网关触发风控。 */
    private static final Object FETCH_LOCK = new Object();

    private static volatile Snap last = new Snap();
    /** 最近一次成功拉取的原始 signalMap（键是信号 ID 字符串，未做任何反推加工）。 */
    private static volatile java.util.Map<String, Object> lastRawMap = new java.util.LinkedHashMap<>();
    private static volatile long lastRawMapAtMs = 0L;
    private static volatile boolean running = false;
    private static volatile boolean foreground = false;
    private static Thread worker;
    private static Listener listener;
    private static Context appContext;
    private static SharedPreferences cache;

    /**
     * 谁需要这份数据。轮询的充要条件是"至少有一方需要"，而不是"主界面是否在前台"。
     *
     * <p>原来只有 Activity 一个使用方（进前台 start、退后台 stop），但悬浮球显示电量时
     * 恰恰是 Activity 在后台、球在前台 —— 按旧逻辑球上的数字会定格在最后一次读数。
     * 所以拆成两个需求位：界面可见 / 悬浮球在显示电量。
     */
    private static volatile boolean wantActivity = false;
    private static volatile boolean wantBall = false;

    private static final String PREF = "vehicle-cache";
    private static final String K_SOC = "soc";
    private static final String K_FUEL = "fuel";
    private static final String K_FUEL_KM = "fuelKm";
    private static final String K_TS = "ts";

    /**
     * 绑定 Context 并载入上次缓存。要在建界面之前调，首帧就有数，不会先闪一屏 "--"。
     */
    public static void attach(Context c) {
        if (c == null) return;
        appContext = c.getApplicationContext();
        if (cache != null) return;
        try {
            cache = appContext.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        } catch (Exception e) {
            return;
        }
        Snap s = new Snap();
        s.soc = cache.getInt(K_SOC, -1);
        s.fuel = cache.getInt(K_FUEL, -1);
        s.fuelKm = cache.getInt(K_FUEL_KM, -1);
        s.ts = cache.getLong(K_TS, 0);
        s.loggedIn = LmSession.load(appContext).isLoggedIn();
        s.hasData = s.soc >= 0 || s.fuel >= 0;
        s.stale = true;
        s.note = s.hasData ? "上次读数" : (s.loggedIn ? "等待首次同步" : "未登录零跑账号");
        last = s;
    }

    public static Snap last() {
        return last;
    }

    public static void setListener(Listener l) {
        listener = l;
    }

    public static boolean isLoggedIn() {
        return appContext != null && LmSession.load(appContext).isLoggedIn();
    }

    /**
     * 主界面进入前台：立刻拉一次，然后每 30 秒一轮。
     * 重复调用是安全的（已在跑就只补一次立即刷新）。
     */
    public static void start() {
        wantActivity = true;
        apply(true);
    }

    /**
     * 主界面退到后台。注意：如果悬浮球正在显示电量，这里不会真停 —— 停不停由
     * {@link #apply} 统一裁决，不是由调用方一句话决定。
     */
    public static void stop() {
        wantActivity = false;
        apply(false);
    }

    /**
     * 悬浮球切到「车辆电量」时调用：占住轮询。
     *
     * <p>之后即使工具箱退到后台，轮询也会继续（30 秒一轮），球上的数字才会跟着车变。
     * 幂等，可以随便重复调；不会补拉，避免球每次重绘都打一次接口。
     */
    public static void pin() {
        wantBall = true;
        apply(false);
    }

    /** 悬浮球不再是「车辆电量」时调用。没人要就真停。 */
    public static void unpin() {
        wantBall = false;
        apply(false);
    }

    /**
     * 按需求位决定轮询的启停。
     *
     * @param pokeNow 已在跑时是否立刻补拉一次（只有主界面进前台才需要）
     */
    private static void apply(boolean pokeNow) {
        boolean want = wantActivity || wantBall;
        synchronized (LOCK) {
            if (want) {
                foreground = true;
                if (running) {
                    if (pokeNow) poke();
                    return;
                }
                running = true;
                worker = new Thread(EnergyCloud::loop, "vehicle-cloud");
                worker.setDaemon(true);
                worker.start();
            } else {
                foreground = false;
                running = false;
                if (worker != null) {
                    worker.interrupt();
                    worker = null;
                }
            }
        }
    }

    /** 打断休眠，立刻进入下一轮（登录成功后、点「立即刷新」时用）。 */
    public static void poke() {
        Thread t = worker;
        if (t != null) t.interrupt();
    }

    /** 最近一次成功拉取的原始 signalMap 快照（不可变副本）。 */
    public static java.util.Map<String, Object> rawSignalMap() {
        return new java.util.LinkedHashMap<>(lastRawMap);
    }

    /** 原始 signalMap 最近一次成功拉取的时间戳（0 表示还没拉到过）。 */
    public static long rawSignalMapAtMs() {
        return lastRawMapAtMs;
    }

    /**
     * 供「云端辅助识别动力类型」主动拉取一次原始 signalMap。
     *
     * - 与 30s 轮询共享同一把 [FETCH_LOCK]，不会并发打云端网关；
     * - 不改动 [last] 轮询缓存（也不把失败回退缓存当成实时结果返回）；
     * - 返回 null 表示未初始化 / 未登录 / 网络或服务端失败，调用方必须按「未知」处理，绝不能当纯电。
     */
    public static java.util.Map<String, Object> queryRawSignalMapForDetect() {
        synchronized (FETCH_LOCK) {
            if (appContext == null) return null;
            try {
                LmApi api = new LmApi(appContext);
                if (!api.session().isLoggedIn()) return null;
                JSONObject map = api.querySignalMap();
                if (map == null || map.length() == 0) return null;
                noteRawMap(map);
                return rawSignalMap();
            } catch (Throwable t) {
                Logger.warn("EnergyCloud", "云端辅助判型拉取失败: " + t.getMessage());
                return null;
            }
        }
    }

    private static void noteRawMap(JSONObject map) {
        if (map == null) return;
        java.util.Map<String, Object> copy = new java.util.LinkedHashMap<>();
        java.util.Iterator<String> it = map.keys();
        while (it.hasNext()) {
            String k = it.next();
            Object v = map.opt(k);
            if (v != null && v != JSONObject.NULL) copy.put(k, v);
        }
        lastRawMap = copy;
        lastRawMapAtMs = System.currentTimeMillis();
    }

    /** 手动刷新（已在轮询就打断，没在轮询就临时拉一次）。 */
    public static void refreshNow() {
        if (running) {
            poke();
        } else {
            new Thread(new Runnable() {
                @Override public void run() {
                    Snap s = fetch();
                    last = s;
                    deliver(s);
                }
            }, "vehicle-once").start();
        }
    }

    private static void loop() {
        while (running) {
            long t0 = System.currentTimeMillis();
            try {
                Snap s = fetch();
                if (!foreground) break;      // 拉取期间被切到后台：结果照样用，但不再循环
                last = s;
                deliver(s);
            } catch (Throwable t) {
                Logger.warn("EnergyCloud", "拉取异常: " + t.getMessage());
            }
            long spent = System.currentTimeMillis() - t0;
            long sleep = INTERVAL_MS - spent;
            if (sleep < 1000) sleep = 1000;
            try {
                Thread.sleep(sleep);
            } catch (InterruptedException e) {
                // poke() 或 stop()：stop 直接退出，poke 立刻重来一轮
                if (!running) break;
            }
        }
        synchronized (LOCK) {
            // 只有自己还是"当前线程"时才清，避免 stop→start 快速切换时把新线程的标记抹掉
            if (worker == Thread.currentThread()) {
                running = false;
                worker = null;
            }
        }
    }

    private static Snap fetch() {
        synchronized (FETCH_LOCK) {
            return fetchLocked();
        }
    }

    private static Snap fetchLocked() {
        Snap s = new Snap();
        s.ts = System.currentTimeMillis();
        if (appContext == null) {
            s.note = "未初始化";
            return s;
        }

        LmApi api;
        try {
            api = new LmApi(appContext);
        } catch (Throwable t) {
            s.note = "初始化失败: " + t.getMessage();
            return s;
        }

        LmSession session = api.session();
        s.loggedIn = session.isLoggedIn();
        s.vin = session.vin;
        if (!s.loggedIn) {
            s.note = "未登录零跑账号";
            applyCache(s);
            return s;
        }

        try {
            JSONObject map = api.querySignalMap();
            parse(s, map);
            s.hasData = s.soc >= 0 || s.fuel >= 0 || s.fuelKm >= 0;
            if (!s.hasData) {
                s.note = "服务端未返回电量/油量信号（signalMap 共 "
                        + map.length() + " 项）";
                Logger.warn("EnergyCloud", s.note);
                applyCache(s);
            } else {
                // 只有解析出可用信号时才刷新原始 signalMap 快照，避免空/无效 map 被当成「新鲜云端值」。
                noteRawMap(map);
                save(s);
            }
        } catch (Exception e) {
            s.note = e.getMessage() == null ? "拉取失败" : e.getMessage();
            Logger.warn("EnergyCloud", "拉取失败: " + s.note);
            applyCache(s);
        }
        return s;
    }

    private static void parse(Snap s, JSONObject map) {
        int socRaw = intOf(map, "1204");
        float precise = floatOf(map, "100003");
        if (precise >= 0) {
            s.socPrecise = precise;
            s.soc = Math.round(precise);
        } else if (socRaw >= 0) {
            s.soc = socRaw;
        }
        if (s.soc < 0 && socRaw < 0 && precise < 0) s.soc = -1;

        int fu = intOf(map, "3235");
        if (fu >= 0 && fu <= 100) s.fuel = fu;

        int fDyn = intOf(map, "3259");
        int fStd = intOf(map, "3256");
        s.fuelKm = fDyn >= 0 ? fDyn : fStd;

        int evDyn = intOf(map, "3260");
        int evStd = intOf(map, "3257");
        s.rangeEv = evDyn >= 0 ? evDyn : evStd;

        int total = intOf(map, "3261");
        if (total < 0) total = intOf(map, "3258");
        s.rangeTotal = total;

        int chargeState = intOf(map, "1149");
        s.charging = chargeState == 1;

        // 没有油量百分比但有燃油续航时，用满箱基准兜一个百分比，进度条不至于空着
        if (s.fuel < 0 && s.fuelKm >= 0 && FUEL_FULL_KM > 0) {
            s.fuel = Math.min(100, Math.round(s.fuelKm * 100f / FUEL_FULL_KM));
        }
    }

    /** 满箱续航基准，仅用于「有续航、没百分比」时估算进度条。 */
    private static final int FUEL_FULL_KM = 649;

    private static int intOf(JSONObject o, String key) {
        if (o == null || !o.has(key)) return -1;
        Object v = o.opt(key);
        if (v == null || v == JSONObject.NULL) return -1;
        try {
            if (v instanceof Number) return ((Number) v).intValue();
            String str = String.valueOf(v).trim();
            if (str.isEmpty()) return -1;
            return (int) Math.floor(Double.parseDouble(str));
        } catch (Exception e) {
            return -1;
        }
    }

    private static float floatOf(JSONObject o, String key) {
        if (o == null || !o.has(key)) return -1;
        Object v = o.opt(key);
        if (v == null || v == JSONObject.NULL) return -1;
        try {
            if (v instanceof Number) return ((Number) v).floatValue();
            String str = String.valueOf(v).trim();
            if (str.isEmpty()) return -1;
            return Float.parseFloat(str);
        } catch (Exception e) {
            return -1;
        }
    }

    private static void applyCache(Snap s) {
        if (cache == null) return;
        boolean used = false;
        if (s.soc < 0) {
            int v = cache.getInt(K_SOC, -1);
            if (v >= 0) { s.soc = v; used = true; }
        }
        if (s.fuel < 0) {
            int v = cache.getInt(K_FUEL, -1);
            if (v >= 0) { s.fuel = v; used = true; }
        }
        if (s.fuelKm < 0) {
            int v = cache.getInt(K_FUEL_KM, -1);
            if (v >= 0) { s.fuelKm = v; used = true; }
        }
        if (used) s.stale = true;
        s.hasData = s.soc >= 0 || s.fuel >= 0 || s.fuelKm >= 0;
    }

    private static void save(Snap s) {
        if (cache == null) return;
        try {
            SharedPreferences.Editor e = cache.edit();
            if (s.soc >= 0) e.putInt(K_SOC, s.soc);
            if (s.fuel >= 0) e.putInt(K_FUEL, s.fuel);
            if (s.fuelKm >= 0) e.putInt(K_FUEL_KM, s.fuelKm);
            e.putLong(K_TS, s.ts);
            e.apply();
        } catch (Exception ignored) {}
    }

    private static void deliver(final Snap s) {
        final Listener l = listener;
        if (l == null) return;
        UI.post(new Runnable() {
            @Override public void run() {
                try { l.onSnap(s); } catch (Exception ignored) {}
            }
        });
    }
}
