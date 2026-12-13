import os
from pathlib import Path
import stat
import subprocess
import tempfile
import unittest
from zipfile import ZipFile


SCRIPTS = Path(__file__).resolve().parent
ADB = r"""#!/usr/bin/env bash
shift 2
case "$*" in
  get-state) echo device ;;
  'shell pidof '*)
    if [[ -f "$MOCK_DIR/pid-seen" ]]; then
      case "$FINAL_PID" in gone) exit 1 ;; *) printf '%s\n' "$FINAL_PID" ;; esac
    else
      touch "$MOCK_DIR/pid-seen"
      echo 42
    fi ;;
  'exec-out content read '*)
    cat "$MOCK_DIR/artifact.zip" ;;
  'shell pm path '*)
    printf 'package:/example/app/base.apk\r\n' ;;
  'pull '*)
    if [[ "$TRUNCATE_APK" == true ]]; then printf 'partial' > "$3"
    else cp "$MOCK_DIR/artifact.zip" "$3"; fi ;;
  'forward '*) exit 1 ;;
  'shell dumpsys window')
    if [[ "$FAIL_WINDOW" == true ]]; then
      echo partial
      exit 1
    fi
    echo complete ;;
  *) echo artifact ;;
esac
"""


class CaptureTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        fake_adb = self.root / "adb"
        fake_adb.write_text(ADB)
        fake_adb.chmod(0o700)
        with ZipFile(self.root / "artifact.zip", "w") as archive:
            archive.writestr("test.txt", "mock artifact")
        self.output = self.root / "capture"

    def capture(self, final_pid="42", fail_window="false", truncate_apk="false"):
        return subprocess.run(
            [str(SCRIPTS / "capture-input-diagnostics.sh"), "mock", str(self.output)],
            env={**os.environ, "PATH": f"{self.root}:{os.environ['PATH']}",
                 "MOCK_DIR": str(self.root), "FINAL_PID": final_pid,
                 "FAIL_WINDOW": fail_window, "TRUNCATE_APK": truncate_apk},
            text=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=10,
        )

    def check_manifest(self):
        subprocess.run(["sha256sum", "--check", "--quiet", "SHA256SUMS"], cwd=self.output, check=True)
        return (self.output / "capture-state.txt").read_text()

    def test_complete_capture_preserves_private_files(self):
        self.assertEqual(self.capture().returncode, 0)
        manifest = self.check_manifest()
        self.assertIn("identity=unchanged", manifest)
        self.assertIn("installed-base.apk=available", manifest)
        self.assertIn("cdp_page_state=unavailable", manifest)
        self.assertEqual(stat.S_IMODE(self.output.stat().st_mode), 0o700)
        self.assertEqual(stat.S_IMODE((self.output / "installed-base.apk").stat().st_mode), 0o600)

    def test_process_exit_preserves_manifest_and_partial_artifact(self):
        self.assertEqual(self.capture(final_pid="gone", fail_window="true").returncode, 1)
        manifest = self.check_manifest()
        self.assertIn("identity=missing_or_unreachable", manifest)
        self.assertIn("window.txt=failed", manifest)
        self.assertFalse((self.output / "window.txt").exists())
        self.assertEqual((self.output / "window.txt.partial").read_text(), "partial\n")

    def test_pid_replacement_is_incomplete_and_checksummed(self):
        self.assertEqual(self.capture(final_pid="43").returncode, 1)
        manifest = self.check_manifest()
        self.assertIn("pid_before=42", manifest)
        self.assertIn("pid_after=43", manifest)
        self.assertIn("identity=changed", manifest)

    def test_existing_directory_is_rejected_before_adb(self):
        self.output.mkdir()
        sentinel = self.output / "installed-base.apk"
        sentinel.write_text("prior capture")
        self.assertEqual(self.capture().returncode, 2)
        self.assertEqual(sentinel.read_text(), "prior capture")
        self.assertFalse((self.root / "pid-seen").exists())

    def test_invalid_apk_is_kept_as_partial_even_when_adb_succeeds(self):
        self.assertEqual(self.capture(truncate_apk="true").returncode, 1)
        self.assertIn("installed-base.apk=failed", self.check_manifest())
        self.assertFalse((self.output / "installed-base.apk").exists())
        self.assertTrue((self.output / "installed-base.apk.partial").exists())


if __name__ == "__main__":
    unittest.main()
