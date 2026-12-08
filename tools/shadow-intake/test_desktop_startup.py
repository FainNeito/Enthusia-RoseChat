import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET

from desktop_startup import task_xml, NS
from receiver import load_config, intake_from_config

SID = "S-1-5-21-100-200-300-1001"
HERE = Path(__file__).resolve().parent
CONFIG = {"notice_confirmed": True, "scope": "fixture", "channel": "global",
          "send_key": "02"*32, "receipt_key": "03"*32}


class DesktopStartupTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(prefix="shadow fixture ")
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.config = self.root / "private config.json"
        self.config.write_text(json.dumps(CONFIG), encoding="utf-8")
        self.db = self.root / "private data.sqlite"
        intake_from_config(self.db, load_config(self.config)).provision()

    def test_config_strict_notice_and_keys(self):
        for invalid in (CONFIG | {"notice_confirmed": 1},
                        CONFIG | {"scope": None},
                        CONFIG | {"receipt_key": CONFIG["send_key"]},
                        CONFIG | {"send_key": "bad"}):
            self.config.write_text(json.dumps(invalid), encoding="utf-8")
            with self.assertRaises(ValueError):
                intake_from_config(self.db, load_config(self.config))
        self.config.write_text(json.dumps(CONFIG | {"unexpected": "value"}), encoding="utf-8")
        with self.assertRaises(ValueError):
            load_config(self.config)
        raw = json.dumps(CONFIG).replace('"scope":', '"scope":"duplicate","scope":')
        self.config.write_text(raw, encoding="utf-8")
        with self.assertRaises(ValueError):
            load_config(self.config)

    def test_check_and_provision_do_not_overwrite(self):
        cmd = [sys.executable, str(HERE/"receiver.py"), "--config", str(self.config),
               "--db", str(self.db)]
        checked = subprocess.run(cmd+["--check"], capture_output=True, text=True, timeout=10)
        self.assertEqual(0, checked.returncode)
        self.assertIn("verified", checked.stdout)
        before = self.db.read_bytes()
        again = subprocess.run(cmd+["--provision"], capture_output=True, text=True, timeout=10)
        self.assertNotEqual(0, again.returncode)
        self.assertEqual(before, self.db.read_bytes())
        missing = self.root/"missing.sqlite"
        check = subprocess.run([sys.executable, str(HERE/"receiver.py"),
                                "--config", str(self.config), "--db", str(missing), "--check"],
                               capture_output=True, text=True, timeout=10)
        self.assertNotEqual(0, check.returncode)
        self.assertFalse(missing.exists())

    def test_xml_has_boot_restarts_no_secrets_or_elevation(self):
        xml = task_xml(SID, Path(sys.executable).resolve(), HERE/"receiver.py", self.config, self.db, 8765)
        root = ET.fromstring(xml)
        def get(path):
            return root.find(path, {"t": NS})
        self.assertIsNotNone(get("t:Triggers/t:BootTrigger"))
        self.assertEqual("S4U", get("t:Principals/t:Principal/t:LogonType").text)
        self.assertEqual("LeastPrivilege", get("t:Principals/t:Principal/t:RunLevel").text)
        self.assertEqual("IgnoreNew", get("t:Settings/t:MultipleInstancesPolicy").text)
        self.assertEqual("PT0S", get("t:Settings/t:ExecutionTimeLimit").text)
        self.assertEqual("PT1M", get("t:Settings/t:RestartOnFailure/t:Interval").text)
        self.assertIn("--config", get("t:Actions/t:Exec/t:Arguments").text)
        self.assertIn('"', get("t:Actions/t:Exec/t:Arguments").text)
        self.assertNotIn(CONFIG["send_key"], xml.decode("utf-16"))
        self.assertNotIn(CONFIG["receipt_key"], xml.decode("utf-16"))
        logon = ET.fromstring(task_xml(SID, Path(sys.executable).resolve(), HERE/"receiver.py",
                                      self.config, self.db, 8765, True))
        self.assertIsNone(logon.find("t:Triggers/t:BootTrigger", {"t": NS}))
        self.assertEqual("InteractiveToken", logon.find(
            "t:Principals/t:Principal/t:LogonType", {"t": NS}).text)

    def test_generation_checks_binding_and_never_overwrites_output(self):
        output = self.root/"startup.xml"
        cmd = [sys.executable, str(HERE/"desktop_startup.py"), "--sid", SID,
               "--config", str(self.config), "--db", str(self.db), "--output", str(output)]
        result = subprocess.run(cmd, capture_output=True, text=True, timeout=20)
        self.assertEqual(0, result.returncode, result.stderr)
        original = output.read_bytes()
        self.assertNotEqual(0, subprocess.run(cmd, capture_output=True, timeout=20).returncode)
        self.assertEqual(original, output.read_bytes())
        self.config.write_text(json.dumps(CONFIG | {"scope": "other"}), encoding="utf-8")
        wrong = self.root/"wrong.xml"
        result = subprocess.run(cmd[:-1]+[str(wrong)], capture_output=True, timeout=20)
        self.assertNotEqual(0, result.returncode)
        self.assertFalse(wrong.exists())


if __name__ == "__main__":
    unittest.main()
