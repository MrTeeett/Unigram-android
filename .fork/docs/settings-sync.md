# Settings transfer and synchronization

## Server settings interactions — 19 October 2026

Ping now updates the right-hand row value without replacing the page or opening
a dialog. Automatic exchange and archive exchange use the same switch style and
keep the page visible while saving; success does not add a status message.
Forget dismisses its confirmation, removes cached information and ping, and
refreshes the open page without a success dialog. Removal queues behind a
cancelled request on the existing single worker, preventing a busy rejection
or a late server-info response from restoring the forgotten cache.

Acceptance after the owner's build: forget while information is loading,
verify the disconnected page, reconnect, ping and toggle both exchanges.
Repeat without network access and verify that errors retain the server page
and the previous switch state. These changes have only passed source checks;
runtime acceptance is pending. Related work:
[Desktop](../../../nx-desktop/.fork/docs/settings-sync.md).

> Verified on 2026-10-10 with Windows Qt6 Debug under CDB and a physical
> Android device under JDB. Both client builds and shared native conformance
> checks passed. Runtime coverage includes device enrollment, manual and automatic
> exchange in both directions, offline recovery, updates, forgetting/rejoining,
> VPS removal/reinstallation and restoration of working data and TLS keys.

The first implementation step is the shared v1 field registry and the generated
`org.unigram.shared.contracts.UnigramSettingsSync` policy/value adapter. Its snapshot and
golden policy cases are under `.fork/contracts/settings-sync-*.v1.json`.

The registry covers General, Chats, active translator and account ghost fields:
244 canonical IDs, including 12 provider-key slots. `chats.showTranslate`
resolves to `translator.showTranslate` through the native binding resolver;
the alias is not a second wire field. Enum metadata preserves stored values,
including non-sequential button values, rather than UI row indices. The value
codec still rejects device-only buttons even when their mapping is known.

[Ghost mode](ghost-mode.md) is one atomic account field in its own default-shared
category. Options, pins and exceptions require encrypted transfer; automatic
sync services observe its edits alongside existing preferences.

Sync starts disabled; content encryption defaults on. Network, resources and
each API-key field need explicit category and field selection. API/network
transfer requires payload encryption, including encrypted file export; HTTPS
alone does not satisfy this gate. Ordinary preference projection rejects
secret slots, never-transfer values, unsupported platforms and unknown IDs.
Secret values require a separate adapter; an empty value cannot implicitly
delete a credential. Resource paths use local logical-profile mapping.

`preferencesBatch` applies a local selection snapshot independently per field.
It converts native values to wire IDs, or previews wire IDs as native values;
incoming network/resources remain separate from ordinary preferences.
Invalid selected values fail the batch without returning a partial result.
File import/export rules work while sync is disabled. The encrypted fact is
trusted outer-envelope metadata; this adapter does not perform cryptography.

The native policy is pure: it does not read preferences or the vault, change
settings, create invitations, open connections or run an installer. Persistent
selection and native store/UI integration live in the client coordinator described
below. Native server device control and transport are described below. Historical foundation checks remain separate.

`python3 -B .fork/tests/check_settings_sync.py` verifies the local snapshot
hashes without compiling. Shared unit and Java/C++ conformance tests live in
`nx-shared`; native compilation requires a verified OS cgroup <= 4 GiB,
swap 0, one compiler job and conservative JVM heaps. Full APK/runtime
acceptance remains separate from these contract checks.

## Cloud settings entry point — 13 October 2026

The Unigram root opens a compact **Cloud settings** dialog: a native cloud header,
**Sync with cloud**, **Restore from cloud**, **Clear cloud data**, an
**Automatic sync** switch, a status footer and **Detailed sync settings**.
The detailed entry opens the existing Settings transfer page with encrypted
file export/import, category counts and individual field switches.

**Sync method** in that page offers **Telegram bot (default)** and **Own
server**. The local choice is scoped to the Telegram account and its
production/test environment; it is not a transferred setting. Selecting a
method pauses the other transport's automatic sending/receiving before saving
the choice. Its connection, stored password and remote data are retained.
Automatic work remains opt-in. The bot switch controls automatic saving;
automatic receiving and the check interval remain in **Bot settings**.
Manual sync/restore use the chosen transport's existing encrypted operations.
Restore opens the existing preview; ordinary fields are preselected and API
keys require individual approval.

**Clear cloud data** is always visible in red and requires confirmation.
For the bot it removes only Unigram's cloud namespace. For a server it uses the
existing owner-signed control update: advance `mode_epoch` while retaining the
key epoch, E2EE mode, owner and device membership. The server atomically removes
all preceding envelopes. Device credentials, keys and local app preferences
are retained; no server installation or database is removed.

Both clients accept a forward mode epoch only after verifying the pinned
owner's signature, unchanged account/profile/generation/key epoch and their own
writer membership. They discard the preceding synchronization cache, retain
local preferences and pause automatic work. The sealed checkpoint stores its
mode epoch so a restart cannot resurrect preceding envelopes. A pending signed
clear operation is persisted for an idempotent retry after a lost response.
Only the profile's main device has the owner key needed to request clearing.
The server daemon already supports this operation; no daemon rebuild is needed.

Enabling automatic server sync now performs its initial exchange itself when
the local checkpoint needs initialization or the selection changed. It first
publishes the selected local settings through the existing authenticated
exchange, then persists automatic enablement after success. Failure or cancel
leaves automatic work off. A manual sync click is not required beforehand.
Receiving a newer cleared epoch pauses the operation without republishing the
discarded copy; the user can explicitly sync or enable again.
The bot footer shows the real **Last check** time and result.

The source change is reviewed with static contract, resource and integration
checks. The user owns the new Android/Desktop builds and subsequent visual
acceptance. Check both themes and a narrow viewport: open from the root, enter
details, change the method and reopen the cloud dialog; cancel a first-use
password prompt; sync/restore one selected ordinary field; verify the preview,
automatic-switch state and confirmed bot/server clearing. Also enable automatic
server sync on a newly connected device without pressing manual Sync first.
New client compilation and runtime checks, and the server regression test with
compilation, are left to the user at their request.

## Field selection switches — 13 October 2026

Settings transfer groups fields by category and shows the selected/available
count next to each category. Open a category to switch individual settings on
or off. The direction chooser and category-mode control are removed. Selected
fields participate in both sending and receiving after their switch is edited;
unselected fields are excluded from sync and encrypted file transfer.

Short labels identify the setting without showing its current value. Rows use
the normal readable font and a toggle on the right. A long title wraps when it
cannot fit; the row grows and the toggle stays centered beside the title.

Existing local selections remain readable and are not changed by opening the
page. A field edit materializes the category's previous effective directions
before opening its internal gate, then saves the edited field as both/off.
Every other field retains its previous send/receive permissions. Selecting
one API key, network preference or resource cannot select its siblings.
Transport enablement, encryption and manual import approval remain separate.

Run `python3 -B .fork/tests/check_transfer_selection.py` inside a verified
MemoryMax <= 4 GiB / MemorySwapMax=0 cgroup. It checks all transferable fields,
both platform policies, legacy category/field modes, sibling preservation and
rejection of local/unsupported fields. The companion implementation is in
[nx-desktop](../../../nx-desktop/.fork/docs/settings-sync.md).

## Encrypted file core

`UnigramSettingsFile` adds the shared binary `.nxsettings` codec, authenticated import
preview, merge/category replacement and the apply/recovery state machine.
`UnigramSettingsFileCrypto` calls the common C crypto implementation through JNI in
`TMessagesProj/jni/unigram/settings_file`; the native library links this target.
The pinned libsodium 1.0.22 source archive, verified minisign signature,
provenance and ISC license live under `jni/third_party/unigram_sodium`.

Export through the snapshot/local-selection entry point. Import through
`importEncrypted`: raw `decode` output cannot enter preview. Account ID and
test/production environment must match. Network/resources stay staged and are
refused by ordinary apply; secret previews are masked, absent keys are retained
and only explicitly approved fields are eligible for replacement.

The `Store` contract requires a native exclusive writer lock, encrypted durable
checkpoint, silent durable preference/vault writes and startup recovery.
Those platform adapters and the export/import UI are implemented in source below.
Current fault tests exercise the common state machine with controlled stores;
they do not establish SharedPreferences/OS-vault crash durability.

`python3 -B .fork/tests/check_settings_file.py` verifies all copied file-engine
and crypto sources. Shared checks exercise real crypto through JVM JNI and
encrypted C++/Java round trips, plus NDK 27.2 linkage for all four Android ABIs.
These targeted checks do not replace APK/device acceptance.

## Native file transfer

`UnigramSettingsTransferActivity` is reachable from Unigram → Settings transfer. Android
SAF selects files; the file password is separate from device/profile protection.
Export asks for password confirmation. Merge/replace previews allow an approved
subset; each API-key row starts unchecked and never displays the key. Network
and resource rows remain informational until their dedicated adapters exist.
Individual field switches persist locally, with optional fields defaulting off.
One file job runs per process; callbacks are ignored after fragment destruction.

`UnigramSettingsTransfer` serializes General/Chats/translator setters using the shared
writer lock. It validates all values before mutation, uses existing OS secret
slots, writes preferences silently and publishes changes only after commit.
`UnigramSettingsJournal` encrypts the private bounded NXR1 checkpoint with an independent
AndroidKeyStore AES-256-GCM key in the no-backup directory, even when profile
encryption is off. AtomicFile writes include fsync, readback and directory fsync.
Commit uses an authenticated hash of the encrypted pending record; every write
and rollback first invalidates that marker durably. The latest encrypted
checkpoint is retained until the next import. Missing keys/corrupt records are
preserved and block startup; no replacement key or plaintext fallback is used.
ApplicationLoader recovers app-wide preferences before starting consumers.

Full file-transfer acceptance is incomplete. Follow the current file-slice checklist in
[the plan](../../../docs/SETTINGS_SYNC_PLAN.md): file round trips, wrong password/account,
subset and per-key approval, stale preview, profile encryption off, preference/
vault failure and process termination at every journal/write/commit boundary.
Device crash durability and full APK/UI acceptance remain open.

## Native server synchronization

The **Sync server** button in Settings transfer opens the native server screen.
The coordinator uses the shared `UnigramSyncClient` / `unigram_sync_client.h` per-field
Lamport merge and the pinned libsodium sync crypto implementation. XChaCha20-
Poly1305 context 1 protects envelopes; context 2 wraps enrollment keys; context
3 protects the independent local checkpoint. Ed25519 owner/writer signatures
bind profile, generation, epochs, operation, revision/sequence and payload hash.
Root/owner/device/token/checkpoint keys remain in the native private vault.

Exchange starts off. Connect using QR or a five-minute server code and select
individual settings. Restore the server copy if desired, or enable automatic
sync directly: it performs the initial exchange and publishes selected local
values before enabling background work. Connecting alone does not upload local
defaults. A second device generates its own request, which
the main app approves; it receives a private, short-lived invitation and keeps
its own writer key/token. Enrollment operations are persisted before network
I/O so an exact retry preserves identity. Adding a device again renews an unused
invitation when no more than one minute remains. QR pairing uses this same
enrollment protocol.

The foreground coordinator maintains an authenticated SSE connection on the
configured pinned HTTPS port. Hints carry only a state cursor. A hint or
reconnect triggers an atomic state request and only changed envelopes are read,
verified and decrypted. Coalescing and backoff bound failed retries. Local edits
made during a request queue another cycle and are observed again before applying
remote values. Native import journals protect the apply; a baseline update
prevents sending received values back as local edits. Changed field policy or
an interrupted apply requires review again before automatic exchange.

**Ping** checks `/health`, TLS identity/readiness and total HTTPS request time.
It does not verify delivery of any setting. **Forget this device's connection**
removes its local sync keys/checkpoint, keeps app settings/server data and does
not revoke the server's token. Forgetting the main device loses its owner key;
restoring management requires a new profile. Invalid identity, authorization,
generation or epochs pause exchange instead of applying unverified data.

**Set up server over SSH** supports a password or identity file, a separate sudo
password, explicit or automatic sync port, and a default-on prohibition of 80/443.
It confirms/pins the SSH host key and downloads the matching CPU archive directly
on the VPS from `MrTeeett/nx-sync-server`. Stable is the default; **Use development
version** explicitly selects dev. A missing stable release never selects dev.
The VPS needs curl or wget, tar, gzip, sha256sum and trusted HTTPS CA certificates;
no compiler or local bundle picker is needed. Private SSH credentials are not
persisted or transferred as settings. The helper owns its systemd/firewall
objects and does not modify existing nginx or other services. Provider firewall
ingress may still require an administrator. The advanced online path is
`nx-sync-server/scripts/setup-online`; `scripts/setup` remains for offline CLI
bundles. Detailed commands are in `nx-sync-server/docs/OPERATIONS.md`.

SSH setup failures show the operation stage, a recognized cause and the remote
command's exit code when available. Authentication, DNS/connection/timeouts,
unsupported proxies, host-key mismatch, sudo, missing releases, package checks,
server memory/platform and firewall errors have separate Russian/English hints.
Unknown errors still identify the failed stage. Cancelled confirmation is shown
as cancellation, and a failure payload cannot become an installation preview.
Only fixed error identifiers reach the UI; exception messages and raw remote
stderr are never displayed or logged. Stderr is bounded to 64 KiB, retained until
classification using [JSch's stream ownership option](https://github.com/mwiede/jsch/blob/jsch-2.28.7/src/main/java/com/jcraft/jsch/ChannelExec.java),
then wiped on every command exit.
The fingerprint repository returns empty key-row arrays instead of null: JSch
iterates those arrays after a successful pin check. Trust remains in `check()`;
a changed fingerprint is rejected and never replaced automatically.

Before installer execution, **Cancel / Continue** explains that unsigned packages
cannot identify their author and administrator execution may compromise the VPS.
No publisher-key field is required for current unsigned releases. Present invalid
signatures remain rejected; target, expiry, sequence and hashes are still checked.
**Update sync server** opens SSH maintenance with manual updates, the same explicit
dev checkbox, opt-in automatic updates and an interval of 1–720 hours (default 24).
Saving an enabled automatic policy explicitly authorizes future unsigned packages
from that selected channel. Automatic updating defaults off. Root management runs
through SSH/local CLI and a separate owned timer, never through the public API.
Updates keep port, TLS key and data. Retained compatible schema-3 executables can
be restored on a failed health check or explicit rollback without restoring an old
SQLite snapshot. Legacy manifests without release metadata cannot roll back their
first upgrade; schema-1/2 executables cannot open a migrated schema-3 database.
Current protocol version 1 remains supported. These management commands
require compatible nx-syncctl release assets.
Bot transport, plaintext mode transitions, owner-transfer/revocation/key-rotation
screens and dedicated network/resource application remain future work.

The verified scenarios above do not cover every failure boundary. The
checklist below retains additional cases for vault/disk failures, lost replies,
account changes, hostile inputs and platform scheduling. Battery consumption
was not measured; the mobile review used source inspection and CPU/job proxies.

## QR-first device enrollment

The server page separates connection, synchronization, server administration and
local connection data. Both QR directions are normal enrollment actions. The
obsolete older-client screen and three-step raw device-code workflow are removed;
manual entry accepts the code from a current QR or an account invitation.

## SSH server removal and setup progress

Setup, update and removal keep one progress view throughout host-key approval,
release confirmation, preflight, execution and the final result. Cancelling or
leaving the view closes its transports safely.

**Remove the sync service from the VPS** uses the installed management helper
over SSH. A preview and explicit confirmation precede removal; the installation
identity and TLS pin are checked again before execution. Removal retains data
and TLS keys by default. The separate purge option also removes owned data,
keys and backups. Other VPS services are preserved. Retained installations can
be reinstalled with their existing device credentials; purge creates a fresh
database and TLS identity. Account ownership, audit and antirollback metadata
remain available for guarded reinstallation.

Issued removal pauses automatic exchange for the matching server independently
of the progress view's lifetime. Android also reconciles the returned switch
and status after leaving setup. Actual retained removal, full purge, reinstall,
cancel-after-issue and backup restoration were exercised on the test VPS.

## Additional acceptance and fault-injection coverage

1. Use the same Telegram account/environment on Android and Desktop. Start with
   exchange disabled and all optional fields off; connect by bootstrap/invitation.
   A mismatched account, wrong code/key/pin or expired code must change no settings.
2. Select ordinary fields and enable automatic exchange without first pressing
   manual Sync. Confirm initial publication and that cancel/failure leaves it off.
   Also restore a server copy before enabling. Change one ordinary setting on each
   app. Confirm two-way convergence and no unchecked API-key upload or remote echo.
3. Disconnect one app, edit both, reconnect and verify deterministic convergence.
   Edit during an active request; it must reach the next cycle. Drop an accepted
   write/enrollment response, retry and restart; no duplicate identity/write results.
4. Disable/re-enable a field, leave preview unchecked, or change selection after
   preview. Review again; unavailable/staged network/resource values stay unchanged.
   Approved secret edits and explicit deletions work without displaying key text.
5. Verify SSE arrival with both apps open, stream reconnection/fallback and no
   constant state requests while the stream is healthy and nothing changes.
   Test Android foreground/background transitions, Doze and OS-scheduled jobs.
6. Reset the server generation/revoke access, tamper with ciphertext/signatures,
   change SAN/SPKI or expire the certificate. Exchange pauses without applying data;
   a network outage retries with backoff. Forget/re-enroll uses a fresh identity.
7. Test vault/disk failures and terminate the client at checkpoint/apply/commit/ack
   boundaries. Recovery must complete before consumers or remain visibly blocked.
   Switch/logout accounts during requests; values must not apply to another account.
8. On a supported VPS, check host fingerprint, downloaded signature/target/expiry,
   manual/busy/automatic ports and the 80/443 checkbox. Cancel/reconnect SSH around
   each operation, inspect the owned journal, test provider ingress with Ping and
   confirm that existing nginx/SSH/firewall rules work before and after install.
9. With stable missing, observe an error and no automatic dev fallback. Enable dev
   explicitly. Check an unchanged release, a corrupted/expired/incompatible archive,
   changed automatic policy during download, configured intervals and disabling
   checks. Test a failed health check and explicit compatible rollback with newer
   settings/revocations still in SQLite. Existing services must remain available.

Android closes SSE on pause and uses non-persisted, network-required JobScheduler
jobs (minimum periodic interval 15 minutes, with possible OS delays). Foreground
HTTPS follows a compatible selected SOCKS5 proxy; unsupported MTProto/authenticated
proxy combinations fail closed. The SSH wizard uses JSch, downloads on the VPS
and can use a selected SOCKS5 proxy. License/dependency details are in
[sync-ssh-dependencies.md](sync-ssh-dependencies.md).

The deleted-message archive uses the separate server-only, per-chat protocol
from [message-history.md](message-history.md#server-archive-synchronization--13-october-2026).
Its consent and local memory budget never travel as ordinary preferences; selecting
the bot disables archive exchange. Cloud clear also removes staged/committed
archives on the new schema-3 server.

## Account-wide server management

The first admitted account owns the installation on all its trusted enrolled
devices. The server page displays the authenticated role, daemon version, and
automatic-update policy. A separate native account list shows device metadata;
the owner can disconnect an entire account or all other accounts. Returning
requires a fresh invitation and a fresh profile.

SSH access is retained in the encrypted account store and shared only through
account-encrypted administration packets. It is excluded from exports and bot
sync. Saved options load off the UI thread; management reads stop when the page
or app becomes inactive. Interrupted mutations retain operation IDs for retries.
Legacy installations with multiple profiles require explicit owner confirmation
over verified SSH. Compatible daemon/update-helper binaries are required.

### Account-list cold start regression — 14 October 2026

The first loaded account used a class literal to request its cell factory before
Java initialized that factory. This threw `UItemFactory was not setuped` in
`accountItem()` when the server response rebuilt the list. Account rows now use
the factory's static creation method, matching the other Unigram settings cells.

`.fork/tests/check_server_accounts.py` compiles the actual activity and `UItem`
against existing debug module classes. Its host JVM replay starts with an empty
list, then loads an owner or member in separate fresh processes. It also checks
refreshes, owner ordering, device counts, renames, Russian labels, and disabled
actions during requests. Compilation requires a verified cgroup limit of at most
4 GiB, swap disabled, and one compiler worker. This replay covers the exception;
full APK and on-device screen acceptance remain separate.

Related Desktop work groups Unigram settings into native sections; see
[Desktop settings](../../../nx-desktop/.fork/docs/general-settings.md).

## Durable local edits

Task `sync-durable-edits-2026-10-14` records actual preference-key changes in an
encrypted account `.edits` queue before returning from the change handler.
General, chat and translation settings, selected secrets, ghost toggles and
approved manual imports retain their original versions across shutdown, pull
and pending-upload retries. Remote server imports do not record new edits.
Checkpoint incorporation is flushed before clearing the queue under `WRITER_LOCK`.
Local-value comparison uses the public `UnigramSyncClient.matchesLocalValue` adapter;
the package-scoped settings-file helper is accessed only by shared contracts.
See the [shared contract and acceptance cases](../../../nx-shared/docs/sync-local-edits.md)
and [Desktop implementation](../../../nx-desktop/.fork/docs/settings-sync.md).
No compilation or client build was run for this task, as requested.

## Automatic exchange responsiveness

Sync snapshots create the forced selection once per snapshot, rather than for
each field. Replay and observation share one immutable local snapshot inside
each writer-locked phase; a real native import still takes a fresh snapshot.
Server imports capture the exact server listener to exclude before posting UI
notifications. Other preference listeners, ordinary edits, ghost enforcement
and imports from other channels retain their notifications and durability.

After rebuilding, repeat the same foreground idle/slow-scroll capture with Unigram
server synchronization enabled. A remote import must converge without scheduling
another server cycle from its own deferred callback. Make a user edit immediately
after that import and verify its durable version reaches the other device;
repeat with another import channel, ghost changes, account/selection changes,
disk failures and restart. Checkpoint/journal I/O still shares the writer lock.
Post-fix timing and battery consumption remain unmeasured.


## Connecting another device of the same Telegram account

Use either direction from **Sync server**:

- On the enrolled device, choose **Show QR for a new device**. On the new phone,
  choose **Scan another device's QR**, then approve the new device on the enrolled
  client.
- On the new device, choose **Show this device's QR**. On the enrolled phone,
  choose **Scan a new device's QR** and approve it. The new device completes
  enrollment automatically; no reply code needs to be copied.

Desktop can **Read QR from an image**, using a file or clipboard image, in either
direction. PNG, JPEG, WebP and BMP are bounded to 16 MB and 16 megapixels; use one
QR per image. Without image access or a camera, **Enter QR or invitation code**
accepts the code copied from the other device's QR window. Scanning or entering a
code cannot silently replace an enrolled device's current server connection.

Use the same Telegram account and keep both clients open. QR and code expire
after five minutes; closing or pausing the waiting view cancels enrollment.
The enrolled-device confirmation shows the device and current server endpoint.
After connection, review server changes before enabling automatic sync if the
existing server copy should be restored. SSH credentials are not transferred.

**Invite another Telegram account** remains a separate administrator action and
gives that account its own encrypted profile. SSH setup/recovery, administration
rights, individual field selection and automatic-sync opt-in remain available.

The Desktop and Android implementations use the same `nxpair-offer1:` format.
It contains the account/environment, endpoint, profile/generation, an ephemeral
request ID, a 32-byte transport key and expiry. It never contains the server
authorization token, root encryption key or owner signing seed. The new device
creates its own existing `nxdevice1:` request and sends it encrypted as
`nxpair-request1:<offer-id>:<ciphertext>` through its own Saved Messages. The
receiver consumes one matching request, asks for explicit confirmation and uses
the existing signed AddDevice/join protocol and `nxpair-reply1:` response. The
server HTTP API and deployment do not change.

Offer AEAD binds account/environment, profile, generation, endpoint, request ID
and expiry under `NX-SYNC-QR-OFFER\0v1\0`. The request carries those target fields;
AddDevice checks them against the current protected connection before changing
membership. The new client checks the reply against the scanned offer. A closed,
expired or logged-out waiting session cannot continue. Only exact temporary
message IDs are deleted; sent requests and replies retain the existing durable
five-minute cleanup. No continuous pairing poll is introduced.

Related implementation: `../nx-desktop` (Qt settings and pairing),
`../nx-android` (Android settings and pairing). Both clients need rebuilding for
the updated controls. Live acceptance should cover both directions with PC and
Android, QR images and pasted codes, phone-to-phone scanning, cancellation,
expiry, wrong account/QR role, replay and a server switch during confirmation.
Do not perform these on a real
account automatically.


Local verification (no real accounts or network): build `unigram_sync_pairing_tests`
from the Desktop `.fork/tests/native` with `UNIGRAM_SYNC_CRYPTO_BUILD_DIR` pointing to
an existing native settings crypto build. Run it with a fixture output path as
its only argument. Then run Android `.fork/tests/check_sync_pairing.py` with
`JAVA_HOME`, the same `UNIGRAM_SYNC_CRYPTO_BUILD_DIR`, and `UNIGRAM_PAIRING_VECTORS` set to
that fixture. The script needs the existing Gradle Gson cache. Both steps must
run under a verified total 4 GiB cgroup, swap 0 and one compiler job. Tests use
real production pairing/wire code and JNI crypto; Android framework JSON/Base64,
Telegram transport and the existing HTTPS enrollment are replaced by local host
adapters. This checks transport/state transitions and Qt/Java cryptographic
interoperability, not camera rendering or live server enrollment.


## Root account recovery

Task `root-account-recovery-2026-10-19` adds **Connect and recover through VPS**
on the sync page, including for enrolled accounts without management rights.
**Connect through VPS** uses verified root SSH (or sudo) to find the current
Telegram account's group. An enrolled device saves a client-encrypted recovery
copy; a fresh device restores group encryption/signing keys, creates its own
identity/token and joins the existing signed membership. Root grants account-wide
administration, preserving the original installation owner and old device tokens.
New installations save a recovery copy after successful HTTPS bootstrap.

This option trusts VPS root to recover group keys and settings. The HTTPS daemon
cannot read the root wrapping secret. A legacy group needs its first copy from
an enrolled device; until then the flow reports `recovery_not_configured`, never
a replacement profile. Database generation reset and owner/encryption-key rotation
require refreshing the copy from a device with the current keys. Background copy
refresh across rotations is not implemented. Settings clear that advances only
the mode epoch can retain the copy; the client verifies current signed membership.
Port 0 discovers the server's current listener. HTTPS uses the current SPKI pin
obtained through SSH and retains ordinary certificate checks.

Pending membership/token state is stored in the account's native vault before
admission; retries do not add a second device or rotate old tokens. Restored
settings use normal review/import for selected fields. The client does not
publish defaults on recovery. Cancellation/account changes interrupt its own
in-flight HTTPS operation as well as the SSH operation.

See [server protocol](../../../nx-sync-server/docs/PROTOCOL.md#root-account-recovery),
[trust decision](../../../nx-sync-server/docs/adr/0001-root-account-recovery.md),
and [Desktop](../../../nx-desktop/.fork/docs/settings-sync.md#root-account-recovery).
The guarded `.fork/tests/check_sync_pairing.py` also compiles the production
recovery codec and `UnigramSyncRecoveryTest`. Set `UNIGRAM_RECOVERY_VECTORS` to the synthetic
`recovery-vectors.json` emitted by Desktop's native `sync_recovery` test to replay
actual Qt/JNI key/settings decryption, account isolation, tampering and retry.
Compilation/tests and APK/device/VPS acceptance were not run by the agent, as the
user owns the builds. Update server/helper binaries as well as the clients.
