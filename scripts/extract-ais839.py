"""Stage exactly the reviewed arm64 JNI library from the owner's local MOD92 APK."""
import hashlib
from pathlib import Path
import sys
from zipfile import ZipFile

APK = "ab3c6c28fce379601443e2df9a9c8387c8b9287579ef316483aefd2ec38a9d03"
LIB = "696c56f9f9eb29b8815bb2e2553e4c2602467d5e70f40ab3145c794175828ad1"
ENTRY = "lib/arm64-v8a/liblegacyais.so"

def stage(source, output):
    with source.open("rb") as stream:
        if hashlib.sha256(stream.read(3546230)).hexdigest() != APK:
            raise ValueError("Unexpected AIS input APK")
        stream.seek(0)
        with ZipFile(stream) as archive:
            data = archive.read(ENTRY)
    if hashlib.sha256(data).hexdigest() != LIB:
        raise ValueError("Unexpected AIS JNI library")
    output.parent.mkdir(parents=True, exist_ok=True)
    output.write_bytes(data)

if __name__ == "__main__":
    stage(Path(sys.argv[1]), Path(sys.argv[2]))
