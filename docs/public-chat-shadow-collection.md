# Optional public-chat shadow collection (v1)

**Disabled by default.** This is an optional data-collection integration,
not a moderation decision maker, Discord relay, or training pipeline.
It has no effect on the outcome of chat or staff punishment.

## Eligibility and notice

Enable only on an authorized server after appropriate public player
notice and source-use/privacy review. Configure one explicitly public
global channel. The ChatListener hook runs after player permission,
blank-message, mute and channel-selection checks, before AI enforcement
or remaining message rules. It observes **attempts**, not proof a
message was actually published. No command listener, console broadcast,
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

## Configuration (private operator environment only)

The published source does not include a deployed endpoint, credentials,
player data, or an enabled configuration. Supply the following privately
to the server JVM; do not commit a populated environment/config file.

| Variable | Meaning |
| --- | --- |
| ROSECHAT_SHADOW_ENABLED | Exactly true opts in; missing/other values disable |
| ROSECHAT_SHADOW_NOTICE_CONFIRMED | Exactly true only after operator verifies notice and eligible source |
| ROSECHAT_SHADOW_SCOPE | Unique stable source identifier, lowercase letters/digits/underscore/hyphen |
| ROSECHAT_SHADOW_CHANNEL | Explicit public global RoseChat channel ID |
| ROSECHAT_SHADOW_ENDPOINT | HTTPS URL ending exactly /v1/collect, no query or credentials |
| ROSECHAT_SHADOW_ALIAS_KEY | Independent random 32-byte key, hex encoded; server only |
| ROSECHAT_SHADOW_SEND_KEY | Independent random 32-byte key, hex encoded; server and desktop |
| ROSECHAT_SHADOW_RECEIPT_KEY | Independent random 32-byte key, hex encoded; server and desktop |

All three keys must differ. Store privately using the host's secret
management mechanism. Apply by controlled server restart, not an
automatic production change. A binding digest in the spool pins scope,
channel, endpoint and key identities. Do not repurpose a populated spool
or silently erase it on endpoint/key changes. Arrange explicit rotation
and retention with the operator. No configured source/notice/keys exist in
this PR. The reference receiver runs only on literal 127.0.0.1 and
requires an explicitly provisioned database. Put an operator-approved
private HTTPS route or authenticated TLS gateway in front of it; do not
open the raw receiver port to the internet. A Cloudflare Access service
token integration, tunnel provisioning, production TLS configuration and
Windows startup task registration are not performed by this PR; see the task generator below.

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
minecraft_public_attempt. Same-millisecond order is not guaranteed;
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
send/receipt keys and notice confirmation in private process environment.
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
The server still needs its own privately supplied environment settings.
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
