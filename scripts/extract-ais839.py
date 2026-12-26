"""Stage and verify exactly the reviewed arm64 JNI library from the owner's local MOD92 APK."""
import hashlib
from pathlib import Path
import sys
from zipfile import ZipFile

APK = "ab3c6c28fce379601443e2df9a9c8387c8b9287579ef316483aefd2ec38a9d03"
LIB = "696c56f9f9eb29b8815bb2e2553e4c2602467d5e70f40ab3145c794175828ad1"
ENTRY = "lib/arm64-v8a/liblegacyais.so"
LIB_SIZE = 21080

def stage(source, output):
    with source.open("rb") as stream:
        if hashlib.sha256(stream.read(3546230)).hexdigest() != APK:
            raise ValueError("Unexpected AIS input APK")
        stream.seek(0)
        with ZipFile(stream) as archive:
            data = archive.read(ENTRY)
    if len(data) != LIB_SIZE or hashlib.sha256(data).hexdigest() != LIB:
        raise ValueError("Unexpected AIS JNI library")
    output.parent.mkdir(parents=True, exist_ok=True)
    output.write_bytes(data)


def verify_package(apk):
    """An archive-content check, not proof of resource authority, signature or runtime."""
    with ZipFile(apk) as archive:
        names = archive.namelist()
        if len(names) != len(set(names)):
            raise ValueError("Duplicate entries in local debug APK")
        if not {"AndroidManifest.xml", "classes.dex", ENTRY}.issubset(names):
            raise ValueError("Local debug APK is missing required content")
        if any(name.lower().endswith(".apk") for name in names):
            raise ValueError("Embedded APK is not a single-host fusion")
        matches = [name for name in names if name.rsplit("/", 1)[-1].lower() == "liblegacyais.so"]
        if matches != [ENTRY]:
            raise ValueError("Unexpected AIS library location or ABI")
        if archive.getinfo(ENTRY).file_size != LIB_SIZE or hashlib.sha256(archive.read(ENTRY)).hexdigest() != LIB:
            raise ValueError("Packaged AIS library differs from the reviewed input")


def verify_debug_output(directory):
    apks = list(directory.glob("*.apk"))
    if len(apks) != 1:
        raise ValueError("Expected exactly one local debug APK")
    verify_package(apks[0])
    return apks[0]


if __name__ == "__main__":
    if len(sys.argv) == 6 and sys.argv[1] == "--verify-debug-output":
        from verify_ais839_artifact import check_final
        check_final(verify_debug_output(Path(sys.argv[2])), *map(Path, sys.argv[3:]))
    elif len(sys.argv) == 3 and sys.argv[1] != "--verify-debug-output":
        stage(Path(sys.argv[1]), Path(sys.argv[2]))
    else:
        raise SystemExit("Usage: extract-ais839.py INPUT OUTPUT | --verify-debug-output DIRECTORY AAPT JAVA APKSIGNER_JAR")
