"""Negative final-manifest tests; no signing key, APK or vehicle required."""
import unittest

from verify_ais839_artifact import verify_manifest

GOOD = '''N: android=http://schemas.android.com/apk/res/android
  E: manifest (line=2)
    A: package="com.cardesk.launcher" (Raw: "com.cardesk.launcher")
    E: application (line=5)
      A: android:debuggable(0x0101000f)=(type 0x12)0xffffffff
      E: activity (line=6)
        A: android:name(0x01010003)="com.cardesk.launcher.Dummy"
        A: android:exported(0x01010010)=(type 0x12)0x0
      E: service (line=7)
        A: android:name(0x01010003)="com.cardesk.launcher.blind.AisCaptureService"
        A: android:exported(0x01010010)=(type 0x12)0x0
        A: android:process(0x01010011)=":ais839" (Raw: ":ais839")
'''


class FinalManifestTest(unittest.TestCase):
    def test_correct_packaged_identity(self):
        verify_manifest(GOOD)

    def test_reject_other_host_or_shared_identity(self):
        for text in (GOOD.replace("com.cardesk.launcher", "a.b"),
                     GOOD.replace("    E: application", '    A: android:sharedUserId(0x0101000b)="android.uid.system"\n    E: application'),
                     GOOD.replace("(type 0x12)0xffffffff", "(type 0x12)0x0")):
            with self.subTest(text=text), self.assertRaises(ValueError):
                verify_manifest(text)

    def test_check_service_itself_not_sibling_component(self):
        svc = GOOD.index("      E: service")
        for text in (GOOD[:svc], GOOD[:svc] + GOOD[svc:].replace("0x12)0x0", "0x12)0xffffffff"),
                     GOOD.replace('":ais839"', '":somethingElse"'),
                     GOOD + GOOD[svc:]):
            with self.subTest(text=text), self.assertRaises(ValueError):
                verify_manifest(text)
