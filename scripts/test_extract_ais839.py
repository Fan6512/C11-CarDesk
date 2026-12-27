"""Offline regression checks for the local opt-in native staging/packaging contract."""
import hashlib
import importlib.util
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import warnings
from zipfile import ZipFile

spec = importlib.util.spec_from_file_location("ais_packaging", Path(__file__).with_name("extract-ais839.py"))
ais = importlib.util.module_from_spec(spec)
spec.loader.exec_module(ais)


class AisPackagingTest(unittest.TestCase):
    def setUp(self):
        self.folder = tempfile.TemporaryDirectory()
        self.root = Path(self.folder.name)
        self.apk = self.root / "debug.apk"
        self.addCleanup(self.folder.cleanup)
        self.payload = b"fixture only"
        self.start = [("AndroidManifest.xml", b"manifest"), ("classes.dex", b"dex"),
                      (ais.ENTRY, self.payload)]
        self.addCleanup(patch.stopall)
        patch.object(ais, "LIB_SIZE", len(self.payload)).start()
        patch.object(ais, "LIB", hashlib.sha256(self.payload).hexdigest()).start()

    def write(self, entries):
        with warnings.catch_warnings():
            warnings.simplefilter("ignore", UserWarning)
            with ZipFile(self.apk, "w") as zipfile:
                for name, data in entries:
                    zipfile.writestr(name, data)

    def test_one_host_with_exact_native_payload(self):
        self.write(self.start)
        ais.verify_debug_output(self.root)

    def test_missing_changed_duplicate_or_nested_payload_rejected(self):
        for entries in (self.start[:-1], self.start[:-1]+[(ais.ENTRY,b"bad")],
                        self.start+[(ais.ENTRY,self.payload)],
                        self.start+[("lib/x86/liblegacyais.so",self.payload)],
                        self.start+[("assets/old.apk",b"nested")]):
            self.write(entries)
            with self.assertRaises(ValueError):
                ais.verify_package(self.apk)

    def test_multiple_outputs_rejected(self):
        self.write(self.start)
        (self.root / "second.apk").touch()
        with self.assertRaises(ValueError):
            ais.verify_debug_output(self.root)


if __name__ == "__main__":
    unittest.main()
