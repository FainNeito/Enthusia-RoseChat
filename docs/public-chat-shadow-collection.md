# Optional public-chat shadow collection (v1)

**Disabled by default.** This is an optional data-collection integration,
not a moderation decision maker, Discord relay, or training pipeline.
It has no effect on the outcome of chat or staff punishment.

## Eligibility and notice

Enable only on an authorized server after appropriate public player
notice and source-use/privacy review. Configure one explicitly public
global channel. The ChatListener marks player-origin messages. The collector observes only
messages after normal AI, mute, filter and Staff dispatch authorization, using
the filtered input. Staff-only redirects and blocked attempts are excluded.
The public EnthusiaStaff visibility service must be present and confirm the
sender is not vanished; unavailable visibility fails closed for collection.
This is authorization to dispatch, not proof any client received the message. No command listener, console broadcast,
private message, guild/party channel, proxy echo, Discord ingress, or
general outbound bridge subscription. Require ordinary RoseChatChannel,
visible anywhere, joinable, no radius/world/conditional audience,
installed Staff bridge, matching global channel and PUBLIC classification.
Plugins capable of synthesizing player chat events are within the
trusted server boundary; this is not cryptographic proof of human origin.
The hook intentionally does not export the player's UUID or display name.
Worker derives a scope-bound HMAC pseudonym and replaces the sender's
name, common contact/identifier patterns, and drops obvious privacy cues.
This is best-effort pseudonymization, NOT complete anonymization:
messages can contain names, personal information or secrets not recognized
by the filter. Treat the spool and receiver database as private sensitive
data, restrict access, and independently review before using for training.

## Configuration (Bloom-compatible private file)

No environment variables are required on the Minecraft server. Copy
the disabled public example at `tools/shadow-intake/server.example.json`
to `plugins/RoseChat/shadow-private.json` using the host file manager.
Edit only the private deployed copy, never the public example.

| JSON field | Meaning |
| --- | --- |
| enabled | Boolean true opts in; missing/false disables |
| notice_confirmed | Boolean true only after verifying notice and eligible source |
| scope | Unique stable source identifier, lowercase letters/digits/underscore/hyphen |
| channel | Explicit public global RoseChat channel ID |
| endpoint | HTTPS URL ending exactly /v1/collect, no query or credentials |
| alias_key | Independent random 32-byte key, hex encoded; server only |
| send_key | Independent random 32-byte key, hex encoded; server and desktop |
| receipt_key | Independent random 32-byte key, hex encoded; server and desktop |

All keys must differ. The populated file contains secrets: restrict access
in the hosting panel and protect server backups. Never paste it into a
public PR, shared config, support ticket or log. Missing file disables
collection; malformed JSON, unknown/duplicate fields, wrong types, symlinks
or files larger than 4096 bytes are rejected. No environment override is
used by the plugin. Apply changes by controlled server restart, not reload.
The binding digest pins scope, channel, endpoint and key identities.
Do not repurpose a populated spool or erase it to bypass a binding mismatch.

The reference receiver runs only on literal 127.0.0.1 and requires an
explicitly provisioned database. Put an operator-approved private HTTPS
route or authenticated TLS gateway in front of it. Do not expose the raw
receiver port. Optional Cloudflare Access service-token headers are supported (see below).
Tunnel provisioning and production TLS configuration are not performed.

## Persistent queue and desktop restart

Player chat offers a bounded memory queue (256 inputs) without filesystem,
network or inference work on the chat path. One worker drains up to 64
inputs per cycle, writes each bounded row to a forced temporary file,
then atomically renames it into an exclusive, single-owner spool inside
the plugin data directory. The on-disk queue holds up to 10,000 records
(max 8,192 bytes per row, about 82 MB payload maximum) and retains them
for up to 72 hours. This is not unlimited outage coverage. Disk capacity
or memory pressure drops new observations and increments aggregate
counters; old rows expire. A blocked/failed worker does not block chat.
Abrupt server death can lose memory-only rows, and directory metadata
durability, filesystem failure, backups/rollback and full disk remain
operator responsibilities. Counters are process-local, while the pending
disk count is restored from the spool. Aggregate status is logged at
most once a minute when enabled; no message bodies, endpoints or keys
are logged. Shutdown attempts to stop the worker before releasing the
spool lock and flush remaining memory without network. A timed-out
worker retains its lock until process exit. This is not a hard real-time
shutdown deadline.

The worker sends up to 32 records as a JSON array using HTTPS, a
2-second connect and 4-second request timeout, no redirect or proxy,
and exponential retry backoff (2 to 60 seconds). The exact request body
is authenticated by hex HMAC-SHA256 with domain shadow-batch-v1 plus
LF. Each event has a stable UUID across spool retries, pseudonymous
speaker, scope, channel, capture epoch milliseconds, text and source
minecraft_public_attempt (legacy wire identifier; current hook collects only dispatch-authorized public messages). Same-millisecond order is not guaranteed;
there is no canonical moderation event linkage yet. Receiver verifies
source binding, signature, schema, timestamps, IDs and size, then
atomically stores all records in SQLite with FULL synchronization.
Conflicting duplicates or any failure roll back the batch. A successful
204 response includes X-Shadow-Receipt: HMAC-SHA256 over
shadow-committed-v1 + LF + lowercase hex SHA-256 of the exact request
bytes using the independent receipt key. Only this exact signed receipt
allows the sender to delete the queued batch. Lost receipts and receiver
restart therefore cause safe idempotent replay against an intact
database. This is at-least-once delivery with idempotent storage, not a
promise of exactly-once across database loss or restoration of an old
backup. A receiver with missing or mismatched database will not
automatically create a replacement.

## Desktop reference receiver

Python standard library only. Operator supplies the same scope/channel,
send/receipt keys and notice confirmation in private JSON configuration or
private process environment.
Choose a private local directory with appropriate filesystem permissions.
Provision once, then start (example paths are placeholders):

    python tools/shadow-intake/receiver.py --db /private/path/intake.sqlite --provision
    python tools/shadow-intake/receiver.py --db /private/path/intake.sqlite --port 8765

On Windows use a private directory path and an operator-managed scheduled
task or service at startup with the same working directory, database and
protected environment. That service has not been installed; a task XML generator is documented below. The server
spool works independently while it is unavailable. Receiver retention
removes records older than seven days while running, including periodic
idle cleanup, and bounds stored rows to 100,000. SQLite pages/WAL/backups
may retain data beyond logical deletion; private storage and backup
retention require operator management. The single-loopback listener is a
reference intake, not an internet-facing production web server. Validate
the ingress gateway, rate/resource limits, local ACLs, backup custody,
clock synchronization and real source notice before any activation.

All stored rows have training_approved=0 (database CHECK constraint);
they are neither gold labels nor automatically used for training. No
model calls, automatic punishment, cloud storage or raw logs are
introduced. Next step is integration with the approved-source,
independently reviewed shadow-intake process, not automatic model fitting.

## Validation

From repo root:

    ./gradlew --no-daemon test shadowJar
    python -m unittest discover -s tools/shadow-intake -v
    python tools/shadow-intake/cross_language.py

The final command uses Gradle's cached Gson 2.11.0 and compiled Java
classes to exercise a real Java sender, disposable SQLite DB and
separate Python receiver processes. Fixture keys and messages are
synthetic; no actual server or player data. Tests simulate receiver
offline, committed batch with lost receipt, receiver restart, exact
replay, signed acknowledgment and no duplicate or training approval.
Java tests cover disabled default/notice, unrestricted audience,
spool capacity/expiry/binding, forged receipt and bounded memory.
Windows line-ending normalization in an existing test preserves its
assertions; Paper API is now a test compile dependency only.
Hosted CI runs both Python test commands after Java build. No test
fixtures are shipped in the plugin JAR. Real server/tunnel/desktop
startup, load testing and privacy/source verification remain outstanding.

## Windows desktop startup

For unattended launches, the receiver accepts a private JSON config file via
`--config` instead of relying on inherited environment variables. The public
`tools/shadow-intake/receiver.example.json` is intentionally disabled and
contains no real keys. Copy it to a private directory **outside the repository**;
only set notice_confirmed=true after the source/notice requirements are met.
The server uses its own private shadow-private.json file with matching source and keys.
Protect the private directory using restrictive Windows ACLs; never put secrets
in task arguments, task XML, a public config, or a shared repository.

The existing database is required for ordinary startup. With private config
and database paths, explicitly provision once, then validate the binding:

    python tools/shadow-intake/receiver.py --config "<private config>" --db "<private database>" --provision
    python tools/shadow-intake/receiver.py --config "<private config>" --db "<private database>" --check

Use an installed Python executable and a stable private checkout/install path.
Obtain your Windows user SID locally using `whoami /user`. Generate a task XML
file in the private directory (absolute paths required):

    python tools/shadow-intake/desktop_startup.py --sid "<your SID>" --config "<absolute private config>" --db "<absolute private database>" --output "<absolute private task XML>" --logon-only

The default (omit --logon-only) generates boot and logon triggers with a
least-privilege S4U principal, no stored password, restart-on-failure and
single-instance operation. It may require administrator-approved registration
and local batch-logon rights. The --logon-only variant uses an interactive
user token and does not run before the user signs in. The generator checks
existing config/database binding and never overwrites an existing output.
It creates no scheduled task. After operator review, register the generated
XML as a new task from an appropriate Windows PowerShell session:

    Register-ScheduledTask -TaskName RoseChatShadowIntake -Xml ([IO.File]::ReadAllText('<absolute private task XML>'))
    Start-ScheduledTask -TaskName RoseChatShadowIntake

Do not replace an existing task without reviewing its ownership and settings.
Verify that it starts under the intended account, uses only loopback, and
keeps the same database across restart. Do not treat an XML schema check as
proof of unattended boot behavior. A private TLS gateway (e.g. an authorized
Tailscale HTTPS route if both hosts are permitted) is separately required.
Never expose the bare receiver directly to the internet. This tooling does
not alter VPN, firewall, gateway or production settings.

Validation: private config strict fields/notice/key tests, existing database
preflight, duplicate provision/output protection, least-privilege task XML and
quoted paths. Ten Python tests pass, including the original six intake tests.
On a Windows development host, Task Scheduler's COM API parsed the boot XML
(two triggers, S4U, restart count 999). Boot-trigger task registration was
denied under the available account; no task remained. The login-only variant
registered and started successfully using a randomly named disposable task.
A separate stop/start smoke test authenticated the same fictional event on
both launches, checked the signed commit receipts and identical single
SQLite row, and removed the task; no test task remained. This does not test
an actual OS reboot, pre-login startup, TLS ingress or production chat.
The operator must provision the authorized live configuration, verify the
private network route and install the real task; nothing is enabled by this PR.

### Managed hosting compatibility

On hosts without custom environment variable support (including Bloom),
the plugin reads only its private JSON file in the plugin data folder.
The disabled server example is a separate repository file, not an enabled
runtime configuration. The public source and public default settings
contain neither credentials nor an operator-specific endpoint. Two new
Java tests cover missing/disabled/malformed private files, strict booleans,
duplicate/unknown keys, oversized input, notice gating, distinct keys and
explicit channel settings. Real Bloom configuration, source notice and
network acceptance remain outstanding.

## Cloudflare Access and private connection preflight

For a managed host that cannot join a private VPN, use a dedicated
Cloudflare Tunnel hostname backed by the desktop loopback receiver,
with an Access self-hosted application and a Service Auth policy allowing
only the dedicated service token. Protect the entire hostname, including
/v1/collect and /v1/probe; do not use a Bypass rule. Keep the existing
moderation read and staff routes unchanged. Configure cache bypass and
avoid payload logging. No new Cloudflare resource is created by this PR.
The optional private server fields access_client_id and access_client_secret
must both be present or both blank; when configured they are sent only
via HTTPS in CF-Access-Client-Id and CF-Access-Client-Secret. No redirects
or proxies. Service token rotation does not change the spool binding;
endpoint and collector key rotation still require explicit coordination.
The application HMAC and durable signed receipt remain mandatory even
behind Access. See https://developers.cloudflare.com/cloudflare-one/access-controls/service-credentials/service-tokens/.

Generate new disabled matching private configurations without displaying
keys (use an absolute new private directory, and verify its ACLs):

    python tools/shadow-intake/private_setup.py generate --directory "<new private directory>" --scope "<source>" --channel "<global channel>" --endpoint "https://<dedicated hostname>/v1/collect"

The resulting shadow-private.json is for Bloom, and
receiver.shadow-private.json is for the desktop. Only the Bloom file has
the alias key. Both have notice_confirmed=false, and the server is disabled.
Do not place either file in a shared repository or publicly accessible
folder. File mode 0600 is requested on POSIX; Windows ACLs are an operator
responsibility. Provision the receiver only after authorization and notice
requirements. Set Access token credentials privately in the Bloom file.

After the actual protected hostname is configured, the following command
checks the TLS route, application keys and existing receiver database binding
without creating a chat event or sending a player message:

    python tools/shadow-intake/private_setup.py probe --config "<private server config>"

The probe uses a fresh nonce, scope/channel, timestamp and separate
HMAC domain. A signed 204 receipt binds the exact challenge. It checks
connectivity/read access, not database write durability or live capture.
A probe from the desktop is not evidence of Bloom egress. Verify separately
from the authorized hosting environment; keep collection disabled until
source notice, TLS/Access policy, load, and receiver startup are verified.
A dedicated protected HTTPS staging route has been tested using synthetic records; Bloom egress has not been tested.


### HTTPS staging verification

Both the Java sender and Python probe use the explicit product identifier
RoseChatShadow/1.0 rather than a library-default User-Agent. In an isolated
Cloudflare staging test, the default Python identifier was rejected by the
edge (error 1010). The descriptive identifier worked without changing
existing firewall or Access policy. Missing Access credentials returned
403, an invalid application MAC returned 401, and unrecognized routes
returned 404. With valid credentials, the signed probe wrote no records,
a synthetic batch received an exact signed commit receipt, and replay
after receiver stop/start preserved a single record. A separate compiled
Java sender persisted two synthetic records while the receiver was offline
and delivered exactly two after the tunnel/receiver restarted. No live
player messages were involved. Temporary desktop processes were stopped.
This does not establish managed-host egress, permanent service startup,
production privacy/notice, or full server load acceptance.

## Private review export

`tools/shadow-intake/review_export.py` bridges the local collector SQLite
store to the existing offline moderation API review schema
(Enthusia AI Moderation API #296). It opens an existing bound database
read-only, validates event payload digests, scope, channel, source, retention
and zero training approval, and exports only explicitly selected target IDs.
Select up to 200 UUIDs in a private JSON array. It takes at most 11 prior
messages from the preceding 120 seconds in one snapshot; same-timestamp
ordering is not known, so ties are excluded. Each case uses local P1/P2
aliases and ends with the selected target. The output format uses the legacy
minecraft_public channel kind, but the collector observed *attempts*, not
verified publication. Context may be incomplete because of drops, redaction,
clock ordering, retention or delivery gaps. The output is unapproved and
must not be treated as a labeled dataset or evidence of actual publication.

    python tools/shadow-intake/review_export.py --db "<absolute private database>" --config "<absolute private receiver config>" --selection "<absolute private selected UUID array>" --output "<unused absolute private JSONL>"

Inputs and outputs must be outside Git worktrees, no output overwrite.
The tool reports an exact source SHA and explicitly false training,
publication/context completeness and model inference status. It does not
create a permission manifest or approve a source. Independently inspect
and redact the private export, verify source rights, notice and privacy,
and only then pass the exact bytes to the existing API intake validator
with an independently issued, time-limited permission manifest. Never
assume pseudonyms establish anonymity. Keep private exports on the same
retention/access policy as the database, and do not put them in Git.

Four new synthetic regression tests cover chronological context, ties,
local aliases, bounds, no overwrite, corrupt digest, stale/missing/duplicate
targets. All 17 Python tests pass. Exact existing API #296 validator at
306261c695648aa0e8c6e0df28a504233f5c227c and its blinded worksheet function
accepted a three-message synthetic fixture; no real player data, no labels,
no training or model calls. Existing fixture source kind compatibility does
not constitute permission to import live attempts.
