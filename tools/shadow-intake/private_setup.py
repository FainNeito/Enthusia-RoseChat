"""Generate disabled private config pairs and probe an authorized HTTPS receiver."""
import argparse
import hashlib
import hmac
import json
import os
from pathlib import Path
import re
import secrets
import ssl
import time
import urllib.parse
import urllib.request

from receiver import ID, mac, strict_object


def endpoint(value):
    uri = urllib.parse.urlsplit(value)
    if (uri.scheme != "https" or not uri.hostname or uri.username is not None
            or uri.password is not None or uri.query or uri.fragment or uri.path != "/v1/collect"):
        raise ValueError("HTTPS collector endpoint required")
    return uri


def generate(directory, scope, channel, url):
    if not ID.fullmatch(scope) or not ID.fullmatch(channel):
        raise ValueError("invalid scope or channel")
    endpoint(url)
    directory = Path(directory)
    if not directory.is_absolute():
        raise ValueError("absolute private directory required")
    directory.mkdir(mode=0o700, exist_ok=False)
    server = dict(enabled=False, notice_confirmed=False, scope=scope, channel=channel,
                  endpoint=url, alias_key=secrets.token_hex(32), send_key=secrets.token_hex(32),
                  receipt_key=secrets.token_hex(32), access_client_id="", access_client_secret="")
    desktop = {key: server[key] for key in
               ("notice_confirmed", "scope", "channel", "send_key", "receipt_key")}
    for name, config in (("shadow-private.json", server), ("receiver.shadow-private.json", desktop)):
        fd = os.open(directory / name, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
        with os.fdopen(fd, "w", encoding="utf-8") as stream:
            json.dump(config, stream, indent=2)
            stream.write("\n")


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def probe(config):
    uri = endpoint(config["endpoint"])
    scope, channel = config["scope"], config["channel"]
    if not ID.fullmatch(scope) or not ID.fullmatch(channel):
        raise ValueError("invalid binding")
    keys = [config[k] for k in ("send_key", "receipt_key")]
    if any(not isinstance(k, str) or not re.fullmatch(r"[0-9a-fA-F]{64}", k) for k in keys):
        raise ValueError("invalid keys")
    send, receipt = map(bytes.fromhex, keys)
    if send == receipt:
        raise ValueError("distinct keys required")
    raw = json.dumps(dict(scope=scope, channel=channel, nonce=secrets.token_hex(16),
                          time_ms=int(time.time()*1000)), separators=(",", ":")).encode()
    headers = {"Content-Type": "application/json", "User-Agent": "RoseChatShadow/1.0",
               "X-Shadow-MAC": mac(send, "shadow-probe-v1", raw)}
    access = [config.get(k, "") for k in ("access_client_id", "access_client_secret")]
    if bool(access[0]) != bool(access[1]) or any(
            not isinstance(v, str) or (v and not re.fullmatch(r"[A-Za-z0-9._-]{1,256}", v))
            for v in access):
        raise ValueError("invalid access credentials")
    if access[0]:
        headers.update({"CF-Access-Client-Id": access[0], "CF-Access-Client-Secret": access[1]})
    url = urllib.parse.urlunsplit((uri.scheme, uri.netloc, "/v1/probe", "", ""))
    request = urllib.request.Request(url, data=raw, headers=headers)
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}), NoRedirect(),
                                        urllib.request.HTTPSHandler(context=ssl.create_default_context()))
    with opener.open(request, timeout=7) as response:
        expected = mac(receipt, "shadow-probe-ok-v1", hashlib.sha256(raw).hexdigest().encode("ascii"))
        values = response.headers.get_all("X-Shadow-Receipt") or []
        if response.status != 204 or len(values) != 1 or not hmac.compare_digest(expected, values[0]):
            raise ValueError("unverified probe response")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    gen = commands.add_parser("generate")
    gen.add_argument("--directory", type=Path, required=True)
    gen.add_argument("--scope", required=True)
    gen.add_argument("--channel", required=True)
    gen.add_argument("--endpoint", required=True)
    check = commands.add_parser("probe")
    check.add_argument("--config", type=Path, required=True)
    args = parser.parse_args()
    try:
        if args.command == "generate":
            generate(args.directory, args.scope, args.channel, args.endpoint)
            print("Disabled private files generated. Verify directory ACLs; no activation performed.")
        else:
            if not args.config.is_file() or args.config.is_symlink() or args.config.stat().st_size > 4096:
                raise ValueError("invalid config")
            probe(json.loads(args.config.read_text(encoding="utf-8"), object_pairs_hook=strict_object))
            print("Authenticated probe succeeded; no chat submitted.")
    except (OSError, ValueError, TypeError, KeyError, RecursionError):
        raise SystemExit("Private setup or probe failed; no secrets printed.") from None


if __name__ == "__main__":
    main()
