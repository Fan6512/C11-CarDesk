#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
fuse-blind-dex.py —— 把「乐盯补盲助手」的 dex 融合进车机桌面 APK（B 方案）。

输入：
  * --car-apk      Gradle 打出来的 CarDesk APK（debug 包，已带签名）
  * --leding-apk   乐盯原包（仓库内 app/src/main/assets/blind/leding.apk，原样不改）
输出：
  * --out          融合后的 APK（注入 classesN.dex + 乐盯 assets/native 库，
                   重签名；不改动原 APK）

脚本做的事（每一步都打印计数，方便排查）：
  1. 用 baksmali 反汇编乐盯 classes.dex 到 smali 文本；
  2. 文本级最小补丁（见 PATCH 说明）：
       - 自身包名/组件名/authority 常量改为 CarDesk 的 applicationId；
       - R$drawable / R$style 字段值改为 CarDesk 编译出的资源 ID；
       - LegacyWindowBridge.required() 恒返回 false（不再依赖 windowbridge 伴随包）；
       - AssistantUpdate.start() 置空（融合后禁止乐盯自更新覆盖 CarDesk）；
  3. smali 重新组装成 dex；
  4. 把 dex 作为下一个 classesN.dex、把乐盯 assets/ 与 lib/arm64-v8a/liblegacyais.so
     写入 CarDesk APK 的副本（去掉旧 META-INF 签名）；
  5. zipalign + apksigner 用 debug 密钥重签名并校验。

依赖：JDK（java/keytool）、Android build-tools（aapt2 / zipalign / lib/apksigner.jar）。
smali/baksmali 2.5.2 的 jar 会自动下载到 --smali-lib 目录（默认 tools/smali-lib）。
"""

import argparse
import hashlib
import os
import re
import shutil
import subprocess
import sys
import tempfile
import urllib.request
import zipfile

try:
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    sys.stderr.reconfigure(encoding="utf-8", errors="replace")
except Exception:
    pass

REPO_ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))

# smali / baksmali 2.5.2 及其运行时依赖（Maven 相对路径）
SMALI_JARS = [
    "org/smali/smali/2.5.2/smali-2.5.2.jar",
    "org/smali/baksmali/2.5.2/baksmali-2.5.2.jar",
    "org/smali/dexlib2/2.5.2/dexlib2-2.5.2.jar",
    "org/smali/util/2.5.2/util-2.5.2.jar",
    "com/google/guava/guava/27.1-android/guava-27.1-android.jar",
    "com/beust/jcommander/1.64/jcommander-1.64.jar",
    "org/antlr/antlr-runtime/3.5.2/antlr-runtime-3.5.2.jar",
    "org/antlr/stringtemplate/3.2.1/stringtemplate-3.2.1.jar",
    "org/antlr/antlr/3.5.2/antlr-3.5.2.jar",
    "com/google/code/findbugs/jsr305/3.0.2/jsr305-3.0.2.jar",
]
MAVEN_MIRRORS = [
    "https://repo1.maven.org/maven2/",
    "https://maven.aliyun.com/repository/public/",
]

# 乐盯原包（0.84-MOD92）的原始资源 ID，融合时替换为 CarDesk 的资源 ID
LEDING_RES = {
    "R$drawable": {"blind_assistant_icon": "0x7f010000"},
    "R$style": {"AssistantDark": "0x7f020000", "AssistantLight": "0x7f020001"},
}


def log(msg):
    print("[fuse] " + msg, flush=True)


def run(cmd, cwd=None, timeout=600):
    log("run: " + " ".join(str(c) for c in cmd[:6]) + (" ..." if len(cmd) > 6 else ""))
    proc = subprocess.run(cmd, cwd=cwd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                          timeout=timeout)
    out = proc.stdout.decode("utf-8", errors="replace")
    if out.strip():
        tail = out.strip().splitlines()
        for line in tail[-12:]:
            print("    " + line)
    if proc.returncode != 0:
        raise RuntimeError("command failed (%d): %s\n%s" % (proc.returncode, cmd[0], out))
    return out


# ---------------------------------------------------------------- 工具定位
def find_java():
    java_home = os.environ.get("JAVA_HOME")
    if java_home:
        exe = os.path.join(java_home, "bin", "java.exe" if os.name == "nt" else "java")
        if os.path.isfile(exe):
            return exe
    found = shutil.which("java")
    if not found:
        raise RuntimeError("找不到 java（需要 JDK 8+）")
    return found


def find_keytool(java_exe):
    exe = os.path.join(os.path.dirname(java_exe), "keytool.exe" if os.name == "nt" else "keytool")
    if os.path.isfile(exe):
        return exe
    found = shutil.which("keytool")
    if not found:
        raise RuntimeError("找不到 keytool")
    return found


def candidate_sdk_dirs():
    dirs = []
    for env in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        if os.environ.get(env):
            dirs.append(os.environ[env])
    local_props = os.path.join(REPO_ROOT, "local.properties")
    if os.path.isfile(local_props):
        try:
            with open(local_props, "r", encoding="utf-8", errors="replace") as f:
                for line in f:
                    if line.strip().startswith("sdk.dir="):
                        dirs.append(line.strip().split("=", 1)[1].replace("\\:", ":"))
        except Exception:
            pass
    home = os.path.expanduser("~")
    dirs.extend([
        os.path.join(home, "AppData", "Local", "Android", "Sdk"),
        os.path.join(home, "Library", "Android", "sdk"),
        os.path.join(home, "Android", "Sdk"),
    ])
    return dirs


def version_key(name):
    return [int(x) for x in re.findall(r"\d+", name)] or [0]


def find_build_tools(explicit=None):
    candidates = []
    if explicit:
        candidates.append(explicit)
    for sdk in candidate_sdk_dirs():
        bt = os.path.join(sdk, "build-tools")
        if not os.path.isdir(bt):
            continue
        for ver in sorted(os.listdir(bt), key=version_key, reverse=True):
            candidates.append(os.path.join(bt, ver))
    suffix = ".exe" if os.name == "nt" else ""
    for d in candidates:
        aapt2 = os.path.join(d, "aapt2" + suffix)
        zipalign = os.path.join(d, "zipalign" + suffix)
        apksigner = os.path.join(d, "lib", "apksigner.jar")
        if os.path.isfile(aapt2) and os.path.isfile(zipalign) and os.path.isfile(apksigner):
            return {"dir": d, "aapt2": aapt2, "zipalign": zipalign, "apksigner": apksigner}
    raise RuntimeError("找不到 Android build-tools（需要 aapt2 / zipalign / lib/apksigner.jar）")


# ---------------------------------------------------------------- 下载 smali
def ensure_smali_jars(lib_dir):
    os.makedirs(lib_dir, exist_ok=True)
    paths = []
    for rel in SMALI_JARS:
        name = os.path.basename(rel)
        dest = os.path.join(lib_dir, name)
        if not (os.path.isfile(dest) and os.path.getsize(dest) > 1024):
            last_err = None
            for mirror in MAVEN_MIRRORS:
                url = mirror + rel
                try:
                    log("download " + url)
                    with urllib.request.urlopen(url, timeout=60) as resp:
                        data = resp.read()
                    if len(data) < 1024:
                        raise RuntimeError("downloaded too small: %d" % len(data))
                    with open(dest, "wb") as f:
                        f.write(data)
                    last_err = None
                    break
                except Exception as exc:  # noqa: BLE001
                    last_err = exc
            if last_err is not None:
                raise RuntimeError("下载 %s 失败: %s" % (name, last_err))
        paths.append(dest)
    return os.pathsep.join(paths)


# ---------------------------------------------------------------- 查询 APK 信息
def dump_resources(aapt2, apk):
    out = subprocess.check_output([aapt2, "dump", "resources", apk], stderr=subprocess.STDOUT)
    return out.decode("utf-8", errors="replace")


def find_res_id(res_dump, kind, name):
    pat = re.compile(r"^\s*resource (0x[0-9a-fA-F]+) %s/%s\b" % (re.escape(kind), re.escape(name)),
                     re.M)
    m = pat.search(res_dump)
    return m.group(1) if m else None


def dump_badging(aapt2, apk):
    out = subprocess.check_output([aapt2, "dump", "badging", apk], stderr=subprocess.STDOUT)
    return out.decode("utf-8", errors="replace")


# ---------------------------------------------------------------- smali 补丁
def patch_smali_tree(smali_dir, app_id, res_ids):
    """返回统计 dict；任何必需补丁没打上都会抛异常。"""
    stats = {"string_replace": 0, "files": 0, "r_fields": 0, "stubs": []}

    # 长串在前，避免前缀误伤（都是带引号的整串匹配，本身不会误伤）
    replacements = [
        ('"com.leaplay.blindassistant/com.leapstare.adbui.WifiAdbAccessibilityService"',
         '"%s/com.leapstare.adbui.WifiAdbAccessibilityService"' % app_id),
        ('"com.leaplay.blindassistant/com.leaplay.blindassistant.MainActivity"',
         '"%s/com.leaplay.blindassistant.MainActivity"' % app_id),
        ('"com.leaplay.blindassistant/.MainActivity"',
         '"%s/com.leaplay.blindassistant.MainActivity"' % app_id),
        ('"content://com.leaplay.blindassistant.hd-control-surface"',
         '"content://%s.blind.hd-control-surface"' % app_id),
        ('"com.leaplay.blindassistant.hd-control-surface"',
         '"%s.blind.hd-control-surface"' % app_id),
        ('"com.leaplay.blindassistant.c23-diagnostics"',
         '"%s.blind.c23-diagnostics"' % app_id),
        ('"com.leaplay.blindassistant.camera-lease"',
         '"%s.blind.camera-lease"' % app_id),
        ('"com.leaplay.blindassistant"', '"%s"' % app_id),
    ]

    stub_required = (
        ".method public static required(Landroid/content/Context;)Z\n"
        "    .registers 2\n"
        "\n"
        "    const/4 v0, 0x0\n"
        "\n"
        "    return v0\n"
        ".end method"
    )
    stub_update_start = (
        ".method public start()V\n"
        "    .registers 1\n"
        "\n"
        "    return-void\n"
        ".end method"
    )

    method_required_re = re.compile(
        r"\.method public static required\(Landroid/content/Context;\)Z\n.*?\.end method",
        re.S)
    method_update_start_re = re.compile(r"\.method public start\(\)V\n.*?\.end method", re.S)

    for root, _dirs, files in os.walk(smali_dir):
        for fn in files:
            if not fn.endswith(".smali"):
                continue
            path = os.path.join(root, fn)
            with open(path, "r", encoding="utf-8", errors="replace") as f:
                text = f.read()
            orig = text

            for old, new in replacements:
                n = text.count(old)
                if n:
                    text = text.replace(old, new)
                    stats["string_replace"] += n

            rel = os.path.relpath(path, smali_dir).replace("\\", "/")

            # LegacyWindowBridge.required() -> 恒 false
            if rel == "com/leaplay/blindassistant/LegacyWindowBridge.smali":
                text, n = method_required_re.subn(stub_required, text, count=1)
                if n != 1:
                    raise RuntimeError("补丁失败：LegacyWindowBridge.required() 未找到")
                stats["stubs"].append("LegacyWindowBridge.required=false")

            # AssistantUpdate.start() -> 空实现（禁止自更新）
            if rel == "com/leaplay/blindassistant/AssistantUpdate.smali":
                text, n = method_update_start_re.subn(stub_update_start, text, count=1)
                if n != 1:
                    raise RuntimeError("补丁失败：AssistantUpdate.start() 未找到")
                stats["stubs"].append("AssistantUpdate.start=noop")

            # R$drawable / R$style 字段值改成 CarDesk 资源 ID
            base = os.path.splitext(fn)[0]
            if rel.startswith("com/leaplay/blindassistant/") and base in LEDING_RES:
                for field_name, old_id in LEDING_RES[base].items():
                    new_id = res_ids.get((base, field_name))
                    if not new_id:
                        raise RuntimeError("缺少 CarDesk 资源 ID：%s.%s" % (base, field_name))
                    field_re = re.compile(
                        r"^(\.field public static %s:I = )0x[0-9a-fA-F]+$" % re.escape(field_name),
                        re.M)
                    text, n = field_re.subn(lambda mm: mm.group(1) + "0x%08x" % int(new_id, 16),
                                            text, count=1)
                    if n != 1:
                        raise RuntimeError("补丁失败：%s 字段 %s 未找到" % (base, field_name))
                    stats["r_fields"] += 1

            if text != orig:
                with open(path, "w", encoding="utf-8", newline="\n") as f:
                    f.write(text)
                stats["files"] += 1

    # 自检：不允许残留旧包名身份串
    leftovers = []
    for root, _dirs, files in os.walk(smali_dir):
        for fn in files:
            if not fn.endswith(".smali"):
                continue
            with open(os.path.join(root, fn), "r", encoding="utf-8", errors="replace") as f:
                txt = f.read()
            for bad in ('"com.leaplay.blindassistant"',
                        '"com.leaplay.blindassistant.hd-control-surface"',
                        '"content://com.leaplay.blindassistant.hd-control-surface"',
                        '"com.leaplay.blindassistant.c23-diagnostics"',
                        '"com.leaplay.blindassistant/.MainActivity"',
                        '"com.leaplay.blindassistant/com.leaplay.blindassistant.MainActivity"',
                        '"com.leaplay.blindassistant/com.leapstare.adbui.WifiAdbAccessibilityService"'):
                if bad in txt:
                    leftovers.append((os.path.relpath(os.path.join(root, fn), smali_dir), bad))
    if leftovers:
        raise RuntimeError("补丁后仍有旧身份串残留: %r" % leftovers[:5])
    return stats


# ---------------------------------------------------------------- 组装 APK
def write_fused_apk(car_apk, leding_apk, dex_bytes, out_unsigned):
    with zipfile.ZipFile(car_apk, "r") as zin:
        existing = set(zin.namelist())
        dex_names = [n for n in existing if re.match(r"^classes\d*\.dex$", n)]
        used_idx = set()
        for n in dex_names:
            m = re.match(r"^classes(\d*)\.dex$", n)
            used_idx.add(int(m.group(1)) if m.group(1) else 1)
        next_idx = 2 if 1 in used_idx else 1
        while next_idx in used_idx:
            next_idx += 1
        new_dex_name = "classes.dex" if next_idx == 1 else "classes%d.dex" % next_idx
        log("CarDesk 现有 dex: %s -> 乐盯注入为 %s" % (sorted(dex_names), new_dex_name))

        with zipfile.ZipFile(leding_apk, "r") as zled:
            leding_entries = zled.infolist()

            with zipfile.ZipFile(out_unsigned, "w", zipfile.ZIP_DEFLATED) as zout:
                # 1) 复制 CarDesk 原有条目（去掉旧签名）
                for info in zin.infolist():
                    name = info.filename
                    if name.startswith("META-INF/") and name.upper().endswith(
                            (".SF", ".RSA", ".DSA", ".MF", "MANIFEST.MF")):
                        continue
                    data = zin.read(info)
                    zout.writestr(info, data)

                # 2) 注入乐盯 dex
                zout.writestr(new_dex_name, dex_bytes)

                # 3) 复制乐盯 assets/ 与 native 库
                added_assets = 0
                for info in leding_entries:
                    name = info.filename
                    if info.is_dir():
                        continue
                    if name.startswith("assets/"):
                        if name in existing:
                            raise RuntimeError("assets 冲突: %s" % name)
                        zout.writestr(name, zled.read(info))
                        added_assets += 1
                    elif name.startswith("lib/") and name.endswith(".so"):
                        if name in existing:
                            log("跳过已存在的 native 库: " + name)
                            continue
                        zi = zipfile.ZipInfo(name, date_time=info.date_time)
                        zi.compress_type = zipfile.ZIP_STORED
                        zi.external_attr = info.external_attr
                        zout.writestr(zi, zled.read(info))
                        added_assets += 1
                log("注入 dex + assets/native 共 %d 项" % added_assets)
    return new_dex_name


def sha256_file(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def ensure_keystore(java_exe, ks_path):
    if os.path.isfile(ks_path):
        return
    log("debug keystore 不存在，生成: " + ks_path)
    os.makedirs(os.path.dirname(ks_path), exist_ok=True)
    keytool = find_keytool(java_exe)
    run([keytool, "-genkeypair", "-v", "-keystore", ks_path,
         "-storepass", "android", "-keypass", "android",
         "-alias", "androiddebugkey", "-keyalg", "RSA", "-keysize", "2048",
         "-validity", "10000", "-dname", "CN=Android Debug,O=Android,C=US"])


def main():
    ap = argparse.ArgumentParser(description="把乐盯补盲助手 dex 融合进 CarDesk APK")
    ap.add_argument("--car-apk", required=True)
    ap.add_argument("--leding-apk",
                    default=os.path.join(REPO_ROOT, "app", "src", "main", "assets", "blind", "leding.apk"))
    ap.add_argument("--out", required=True)
    ap.add_argument("--app-id", default=None, help="默认从 car-apk 清单读取")
    ap.add_argument("--smali-lib", default=os.path.join(REPO_ROOT, "tools", "smali-lib"))
    ap.add_argument("--build-tools", default=None)
    ap.add_argument("--ks", default=os.path.join(os.path.expanduser("~"), ".android", "debug.keystore"))
    ap.add_argument("--ks-pass", default="android")
    ap.add_argument("--key-alias", default="androiddebugkey")
    ap.add_argument("--key-pass", default="android")
    ap.add_argument("--keep-work", action="store_true")
    args = ap.parse_args()

    car_apk = os.path.abspath(args.car_apk)
    leding_apk = os.path.abspath(args.leding_apk)
    out_apk = os.path.abspath(args.out)
    for p in (car_apk, leding_apk):
        if not os.path.isfile(p):
            raise RuntimeError("输入文件不存在: " + p)

    java = find_java()
    bt = find_build_tools(args.build_tools)
    log("java=%s" % java)
    log("build-tools=%s" % bt["dir"])

    # applicationId
    badging = dump_badging(bt["aapt2"], car_apk)
    m = re.search(r"package: name='([^']+)'", badging)
    if not m:
        raise RuntimeError("无法读取 car-apk 包名")
    app_id = args.app_id or m.group(1)
    if args.app_id and args.app_id != m.group(1):
        raise RuntimeError("--app-id=%s 与 car-apk 实际包名 %s 不一致" % (args.app_id, m.group(1)))
    log("applicationId=%s" % app_id)

    # CarDesk 侧资源 ID
    car_res = dump_resources(bt["aapt2"], car_apk)
    res_ids = {}
    for cls, fields in LEDING_RES.items():
        kind = "drawable" if cls == "R$drawable" else "style"
        for name in fields:
            rid = find_res_id(car_res, kind, name)
            if not rid:
                raise RuntimeError("car-apk 中找不到资源 %s/%s（检查 res 是否已合入）" % (kind, name))
            res_ids[(cls, name)] = rid
            log("资源映射 %s/%s -> %s" % (kind, name, rid))

    classpath = ensure_smali_jars(os.path.abspath(args.smali_lib))

    work = tempfile.mkdtemp(prefix="fuse-blind-")
    log("workdir=%s" % work)
    try:
        # 取乐盯 classes.dex
        with zipfile.ZipFile(leding_apk, "r") as z:
            dex_entries = [n for n in z.namelist() if re.match(r"^classes\d*\.dex$", n)]
            if len(dex_entries) != 1:
                raise RuntimeError("乐盯 APK 期望只有 1 个 dex，实际: %r" % dex_entries)
            leding_dex = os.path.join(work, "leding-classes.dex")
            with open(leding_dex, "wb") as f:
                f.write(z.read(dex_entries[0]))
        log("乐盯 dex: %s (%d bytes)" % (dex_entries[0], os.path.getsize(leding_dex)))

        # 反汇编
        smali_dir = os.path.join(work, "smali")
        run([java, "-cp", classpath, "org.jf.baksmali.Main", "d", leding_dex, "-o", smali_dir])

        # 打补丁
        stats = patch_smali_tree(smali_dir, app_id, res_ids)
        log("补丁统计: 字符串替换=%d 处, R 字段=%d 个, 改动文件=%d 个, 方法置空=%s"
            % (stats["string_replace"], stats["r_fields"], stats["files"], stats["stubs"]))

        # 重新组装 dex
        patched_dex = os.path.join(work, "leding-patched.dex")
        run([java, "-cp", classpath, "org.jf.smali.Main", "a", smali_dir, "-o", patched_dex])
        with open(patched_dex, "rb") as f:
            dex_bytes = f.read()
        log("补丁后 dex: %d bytes" % len(dex_bytes))

        # 写 APK（未签名）
        unsigned = os.path.join(work, "fused-unsigned.apk")
        new_dex_name = write_fused_apk(car_apk, leding_apk, dex_bytes, unsigned)

        # zipalign + 重签名
        aligned = os.path.join(work, "fused-aligned.apk")
        run([bt["zipalign"], "-p", "-f", "4", unsigned, aligned])

        ensure_keystore(java, os.path.abspath(args.ks))
        os.makedirs(os.path.dirname(out_apk), exist_ok=True)
        if os.path.exists(out_apk):
            os.remove(out_apk)
        run([java, "-jar", bt["apksigner"], "sign",
             "--ks", os.path.abspath(args.ks),
             "--ks-key-alias", args.key_alias,
             "--ks-pass", "pass:" + args.ks_pass,
             "--key-pass", "pass:" + args.key_pass,
             "--out", out_apk, aligned])
        run([java, "-jar", bt["apksigner"], "verify", "--verbose", out_apk])

        # 输出自检
        out_badging = dump_badging(bt["aapt2"], out_apk)
        m2 = re.search(r"package: name='([^']+)'", out_badging)
        if not m2 or m2.group(1) != app_id:
            raise RuntimeError("输出包名异常: %r" % (m2.group(1) if m2 else None))
        with zipfile.ZipFile(out_apk, "r") as z:
            names = z.namelist()
            if new_dex_name not in names:
                raise RuntimeError("输出 APK 缺少 " + new_dex_name)
            dex_list = sorted(n for n in names if re.match(r"^classes\d*\.dex$", n))
        log("输出: %s" % out_apk)
        log("包名: %s, dex: %s, 大小: %.2f MB, sha256=%s"
            % (app_id, dex_list, os.path.getsize(out_apk) / 1048576.0, sha256_file(out_apk)))
    finally:
        if args.keep_work:
            log("保留工作目录: " + work)
        else:
            shutil.rmtree(work, ignore_errors=True)


if __name__ == "__main__":
    try:
        main()
    except Exception as exc:  # noqa: BLE001
        print("[fuse][ERROR] %s" % exc, file=sys.stderr)
        sys.exit(1)
