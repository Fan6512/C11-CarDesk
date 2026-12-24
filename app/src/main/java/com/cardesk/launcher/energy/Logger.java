package com.cardesk.launcher.energy;

import com.cardesk.launcher.core.log.Logx;

/**
 * 云端取数模块的日志适配层。
 *
 * <p>这套电量油量代码原本属于「车机工具箱」（`com.c11.toolbox`），
 * 调用的是它自己的 `Logger.info/warn/debug(...)`。移植进 CarDesk 后
 * 希望**保持业务代码零改动**，所以在这里做一个同名同签名的转发层：
 * 全部落到 CarDesk 的 {@link Logx}，统一进诊断日志文件、统一级别与格式。
 *
 * <p>为什么不做成「直接全局替换 Logger→Logx」：
 * 那要改 7 个文件里十几处调用点、还要处理 `Logger.warn(tag,msg,throwable)`
 * 这种带异常的重载 —— 改错一处不会编译报错（都是 String），只会在运行时
 * 悄悄丢日志。用适配层则**一处对齐、业务代码原样**，后续拿上游新版本也更好比对。
 */
final class Logger {

    private Logger() {}

    /** 统一前缀：诊断包里一眼能看出这些是云端取数模块打的。 */
    private static String tag(String t) {
        return t == null ? "CarDesk/Energy" : "CarDesk/Energy/" + t;
    }

    static void debug(String t, String msg) {
        Logx.INSTANCE.d(tag(t), msg);
    }

    static void info(String t, String msg) {
        Logx.INSTANCE.i(tag(t), msg);
    }

    static void ok(String t, String msg) {
        Logx.INSTANCE.i(tag(t), msg);
    }

    static void warn(String t, String msg) {
        Logx.INSTANCE.w(tag(t), msg);
    }

    static void warn(String t, String msg, Throwable e) {
        Logx.INSTANCE.w(tag(t), msg, e);
    }

    static void error(String t, String msg) {
        Logx.INSTANCE.e(tag(t), msg);
    }

    static void error(String t, String msg, Throwable e) {
        Logx.INSTANCE.e(tag(t), msg, e);
    }

    // 无 tag 版本（原 Logger 有这套重载）
    static void debug(String msg) { debug(null, msg); }
    static void info(String msg) { info(null, msg); }
    static void ok(String msg) { ok(null, msg); }
    static void warn(String msg) { warn(null, msg); }
    static void error(String msg) { error(null, msg); }
}
