"""Proofs about the final local Android APK, never vehicle access or distribution rights."""
import hashlib
from pathlib import Path
import re
import subprocess

HOST = "com.cardesk.launcher"
SERVICE = HOST + ".blind.AisCaptureService"


def verify_manifest(dump):
    # aapt (Build Tools) prints binary XML in tree order. Never use global
    # substring matches: exported=false on a different component proves nothing.
    stack, nodes = [], []
    for line in dump.splitlines():
        element = re.fullmatch(r"( *)E: (\S+)(?: .*)?", line)
        if element:
            depth = len(element[1])
            while stack and stack[-1][0] >= depth:
                stack.pop()
            path = tuple(n[1] for n in stack) + (element[2],)
            attrs = {}
            stack.append((depth, element[2], attrs))
            nodes.append((path, attrs))
            continue
        attr = re.fullmatch(r"( *)A: ([\w:.-]+)(?:\(0x[0-9a-fA-F]+\))?=(.*)", line)
        if attr and stack and len(attr[1]) == stack[-1][0] + 2:
            attrs = stack[-1][2]
            if attr[2] in attrs:
                raise ValueError("Ambiguous attribute in packaged manifest")
            attrs[attr[2]] = attr[3].split(' (Raw: ', 1)[0]
    def select(*path):
        return [attrs for p, attrs in nodes if p == path]
    manifests, apps = select("manifest"), select("manifest", "application")
    if (len(manifests) != 1 or manifests[0].get("package") != '"' + HOST + '"'
            or "android:sharedUserId" in manifests[0]):
        raise ValueError("Expected a single non-shared CarDesk host identity")
    if len(apps) != 1 or apps[0].get("android:debuggable") != "(type 0x12)0xffffffff":
        raise ValueError("Expected a local debug application")
    services = [s for s in select("manifest", "application", "service")
                if s.get("android:name") in ('"' + SERVICE + '"', '".blind.AisCaptureService"')]
    if (len(services) != 1 or services[0].get("android:exported") != "(type 0x12)0x0"
            or services[0].get("android:process") != '":ais839"'):
        raise ValueError("Expected one private capture service in :ais839")


def check_final(apk, aapt, java, signer_jar):
    # Windows aapt cannot round-trip every Unicode absolute input path. Run
    # beside the artifact and pass only its Gradle-generated basename.
    apk = Path(apk).resolve()
    def output(args):
        return subprocess.run([str(a) for a in args], check=True, stdout=subprocess.PIPE,
                              encoding="utf-8", errors="replace", cwd=apk.parent).stdout
    verify_manifest(output([aapt, "dump", "xmltree", apk.name, "AndroidManifest.xml"]))
    signature = output([java, "-jar", signer_jar, "verify", "--print-certs", apk.name])
    digests = re.findall(r"(?m)^Signer #\d+ certificate SHA-256 digest: ([0-9a-fA-F]{64})\s*$",
                         signature)
    if len(digests) != 1:
        raise ValueError("Expected exactly one verified local APK signer")
    digest = hashlib.sha256()
    with Path(apk).open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    print(f"Local APK: {apk.name}; SHA256={digest.hexdigest()}; signer SHA256={digests[0]}")
    print(f"Host={HOST}; private process=:ais839; NOT vehicle acceptance or a release")
