"""Generate a Windows startup task without registering or embedding secrets."""
import argparse
from pathlib import Path
import re
import subprocess
import sys
import xml.etree.ElementTree as ET

NS = "http://schemas.microsoft.com/windows/2004/02/mit/task"
ET.register_namespace("", NS)


def element(parent, name, value=None, **attributes):
    child = ET.SubElement(parent, f"{{{NS}}}{name}", attributes)
    child.text = value
    return child


def local_file(value):
    path = Path(value)
    if not path.is_absolute() or not path.is_file() or path.is_symlink():
        raise ValueError("existing absolute local file required")
    # UNC paths are unsupported by the non-password S4U task.
    if str(path).startswith(("\\\\", "//")):
        raise ValueError("network paths are not supported")
    return path.resolve()


def task_xml(sid, python, receiver, config, db, port, logon_only=False):
    if not re.fullmatch(r"S-1-5-21-(?:[0-9]+-){3}[0-9]+", sid):
        raise ValueError("explicit local/domain user SID required")
    if not 1 <= port <= 65535:
        raise ValueError("invalid port")
    python, receiver, config, db = map(local_file, (python, receiver, config, db))
    if len({python, receiver, config, db}) != 4:
        raise ValueError("separate task files required")
    task = ET.Element(f"{{{NS}}}Task", {"version": "1.3"})
    registration = element(task, "RegistrationInfo")
    element(registration, "Description", "Private local RoseChat shadow receiver; no secrets in task XML.")
    triggers = element(task, "Triggers")
    if not logon_only:
        boot = element(triggers, "BootTrigger")
        element(boot, "Enabled", "true")
        element(boot, "Delay", "PT30S")
    logon = element(triggers, "LogonTrigger")
    element(logon, "Enabled", "true")
    element(logon, "UserId", sid)
    element(logon, "Delay", "PT15S")
    principal = element(element(task, "Principals"), "Principal", id="Receiver")
    element(principal, "UserId", sid)
    element(principal, "LogonType", "InteractiveToken" if logon_only else "S4U")
    element(principal, "RunLevel", "LeastPrivilege")
    settings = element(task, "Settings")
    for name, value in (
        ("MultipleInstancesPolicy", "IgnoreNew"),
        ("DisallowStartIfOnBatteries", "false"),
        ("StopIfGoingOnBatteries", "false"),
        ("AllowHardTerminate", "true"),
        ("StartWhenAvailable", "true"),
        ("RunOnlyIfNetworkAvailable", "false"),
        ("AllowStartOnDemand", "true"),
        ("Enabled", "true"),
        ("Hidden", "false"),
        ("RunOnlyIfIdle", "false"),
        ("ExecutionTimeLimit", "PT0S"),
        ("Priority", "7"),
    ):
        element(settings, name, value)
    restart = element(settings, "RestartOnFailure")
    element(restart, "Interval", "PT1M")
    element(restart, "Count", "999")
    actions = element(task, "Actions", Context="Receiver")
    action = element(actions, "Exec")
    element(action, "Command", str(python))
    element(action, "Arguments", subprocess.list2cmdline(
        ["-u", str(receiver), "--config", str(config), "--db", str(db), "--port", str(port)]))
    element(action, "WorkingDirectory", str(receiver.parent))
    ET.indent(task, space="  ")
    return ET.tostring(task, encoding="utf-16", xml_declaration=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--sid", required=True)
    parser.add_argument("--python", type=Path, default=Path(sys.executable).resolve())
    parser.add_argument("--receiver", type=Path, default=Path(__file__).resolve().with_name("receiver.py"))
    parser.add_argument("--config", type=Path, required=True)
    parser.add_argument("--db", type=Path, required=True)
    parser.add_argument("--port", type=int, default=8765)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--logon-only", action="store_true")
    args = parser.parse_args()
    try:
        xml = task_xml(args.sid, args.python, args.receiver, args.config, args.db,
                       args.port, args.logon_only)
        # Explicit output only, never replace an existing task definition.
        if not args.output.is_absolute():
            raise ValueError("absolute task output path required")
        check = subprocess.run(
            [str(args.python), str(args.receiver), "--config", str(args.config),
             "--db", str(args.db), "--port", str(args.port), "--check"],
            capture_output=True, timeout=15, check=False)
        if check.returncode:
            raise ValueError("receiver preflight failed")
        with args.output.open("xb") as stream:
            stream.write(xml)
        print("Task XML generated; no task was registered or started.")
    except (OSError, ValueError, subprocess.SubprocessError):
        raise SystemExit("Task generation failed; verify private paths, account and receiver configuration.") from None


if __name__ == "__main__":
    main()
