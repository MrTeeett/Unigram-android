# Message history

## Local copy context actions — 18 October 2026

Long-press an inline saved deleted message and choose Remove local copy. The
confirmation removes only this account/dialog/message's deleted snapshot from
the encrypted local archive; it makes no Telegram deletion request. Revisions,
bookmarks and other messages/accounts remain. Archive publication refreshes the
inline chat after success; failed persistence leaves its snapshot available.
The history viewer's message cells also open actions on tap or long press.
Removing a viewer entry confirms first, retains the current search and updates
the loaded list. Account/owner/lifetime checks reject stale actions after logout.

Acceptance: test inline text/media, selected text, another dialog/account and a
failed write; the message disappears only after successful local persistence.

## Inline deletion history — 13 October 2026

The `deleted-inline-2026-10-13` task adds deleted snapshots to the ordinary chat
with a 🗑 marker beside the original time. Native text, entities, media references,
sender, date and outgoing/incoming layout are preserved. Telegram's normal
server deletion handling still runs; the archive is the source of the local copy.
Copies survive reopening and restart, and disappear when removed from storage,
expired, pruned or reset. A failed archive write cannot retain an unconfirmed copy.

**Messages to save** selects **All messages** (existing default) or **Incoming
only**. Incoming means messages from the interlocutor, independent of contact-list
membership. This controls subsequent capture; changing the mode does not erase
previously saved history. Saving itself remains off until explicitly enabled.

**History storage limit** accepts a whole number from 1 to 256 MB, default 16 MB
(1 MB = 1048576 bytes). It is the per-account encrypted archive budget shared by
deleted messages, revisions, observations where used, and bookmarks. It stays on
this device and is excluded from file transfer and cloud sync. Shrinking the
budget prunes old non-bookmark history. A limit that cannot fit the protected
bookmarks of a signed-in account is rejected without changing the preference.
Native media files remain in Telegram's separate cache.

Read-only copies cannot be edited, replied to, pinned, reacted to, deleted from
Telegram again or forwarded by their removed server ID. Copying text and opening
cached media remain available; the history viewer can remove the saved entry.

Cross-repository implementation and shared preference classification:
[Desktop](../../../nx-desktop/.fork/docs/message-history.md) and [nx-shared](../../../nx-shared/README.md).

Android preserves eligible visible messages in their native rows, confirms the
archive write asynchronously and merges stored copies into subsequent native
pages. Page counts and account generations keep pagination and logout separate
from the local overlay.

Source/catalog and transfer-policy checks run without compilation. Client builds,
host JVM/native archive tests and visual runtime acceptance remain with the user.
Extend acceptance with both capture modes, deleted albums, topic and migrated-chat
pages, a chat containing only deleted snapshots, narrowing the storage budget,
bookmark-protected limit rejection, restart, per-entry removal/reset and account
switch/logout while a page or archive write is pending.

## Server archive synchronization — 13 October 2026

The same `deleted-inline-2026-10-13` task adds an **off-by-default**, per-account
**Sync message archive** switch. Select **Own server** in cloud synchronization
and enable saving deleted messages before enabling it. With the bot selected,
the row is disabled and explains that it is available only through the server.
Switching to the bot cancels work and turns off archive authorization. The bot
never receives message snapshots or archive keys.

The server exchange uses the existing enrolled profile, pinned HTTPS transport,
root key and device signing key. It uploads chat snapshots separately. Only the
chat currently displayed in the active window/fragment is downloaded; other
chats' message contents are not fetched. Members' snapshots are merged by
chat/message ID, preserving any existing local copy and attachment paths.
Revisions and bookmarks remain local. Imported messages obey the receiving
client's capture mode, retention and memory budget. Changing those policies
allows a fresh read of an unchanged cloud snapshot for the open chat.

Each page is at most 768 KiB before encryption. The client encrypts it with the
shared profile root and the existing authenticated data cipher, under a separate
history AAD domain binding profile, device, generation, upload, opaque chat name,
epochs, sequence and part index. A writer-signed manifest authenticates ordered
ciphertext hashes and sizes. The server stages parts and atomically commits a
complete snapshot; interrupted uploads leave the previous copy readable. A
changed snapshot during download is retried. No plaintext staging file is made.

The real chat ID, sender, text, entities and native media metadata are inside
ciphertext. Server routing uses a 128-bit HMAC-SHA256 name derived from the profile
root, Telegram account, environment and canonical peer. The server sees grouping,
writer identities and sizes, but neither Telegram peer IDs nor message contents.
Current Android/Desktop network message TL is interoperable (layer 229); Android
local attachment-path tails are excluded from transfer. Actual media file bytes
remain in Telegram's ordinary cache and are not uploaded to this archive.

The local reset/removal controls act on this device. They do not propagate global
per-message tombstones: a later changed peer snapshot can restore that message.
Use the owner's **Clear cloud data** action to erase settings and all server
archive copies together, retaining enrolled devices and local archives. Signed
mode-epoch advancement rejects stale pending writes and pauses both automatic
settings exchange and archive authorization on updated clients. Expiry and quota
pruning of local history do not delete another device's cloud snapshot.

The server's configured profile quota includes archive ciphertext, signed
manifests, staged reservations, settings and invitation boxes. A quota rejection
leaves the previous cloud snapshot and local archive intact. Client storage limits
do not automatically change the server administrator's quota.

Implementation/protocol and checks: [server](../../../nx-sync-server/docs/PROTOCOL.md#message-history-archives),
[shared wire fixture](../../../nx-shared/vectors/message-history-server.v1.json).
A server built from the new schema-3 sources is required. Native/JVM and Go
regression tests are added but not run by the agent because builds belong to the
user. Python contract and SQL checks do not establish runtime acceptance.

Extend manual acceptance: opt-in on both clients; bot-disabled row and backend
switch during upload; upload on one client and lazy restore on the other; IDs
hidden in HTTP/database payloads; incomplete upload/restart/retry; quota failure;
cloud clear during pending work; changing the local budget/capture mode; account
switch/logout; and text, formatted text, albums, topics and unavailable media.

## Use

Open **Unigram → Chats → Message history** and enable **Save deleted messages**
and/or **Save edit history**. Both switches default to off. They are separate
from the switches that show menu items. Saving starts with subsequent deletion
and edit events for ordinary messages already present in this client's cache.

The chat header menu offers **Deleted messages**, **Clear history** and,
in groups, **Delete my messages**. A topic's history is filtered to that topic;
clear history removes deletion and edit history for the entire chat, including
its migrated group. Bookmarks survive that action.

Enable **Add to bookmarks** under message menu items to add a local snapshot
from a message's context menu and show **Bookmarks** in the chat header menu.
Open a bookmark to copy its text, return to the original message or remove the
saved snapshot. **History** in the message menu opens previous versions when
edit saving is enabled. History lists support text search and pages of 50.
Cached photos, videos and GIFs can be opened from a saved entry. Other message
types remain visible in the list; unavailable media shows a notice.

**Delete my messages** searches the current group or topic for messages sent
by the signed-in user before the operation starts, including the migrated
group. Channel identities, anonymous posts and messages the user cannot delete
are excluded. After confirmation, batches of at most 100 are deleted for
everyone. Native local deletion follows the server acknowledgment. Cancellation
stops further requests; a request already accepted by Telegram cannot be undone.
An API error stops the job and reports the completed count.

## Storage and limits

The client profile is additionally protected against copying without the original
OS vault/Keystore key. See [device-profile.md](device-profile.md) for key creation,
migration, backup exclusions and security limits.

- One versioned encrypted archive per user in Android's no-backup directory;
  contents and dialog metadata use AES-256-GCM with a fresh nonce. Owner ID and
  format version are authenticated. Per-user random keys are wrapped by the
  existing Android Keystore-backed `UnigramSecretStore`.
- Native message snapshots are copied before SQLite replaces or deletes them.
  Encryption, archive file access and search run on a serial background queue.
  SQLite snapshot reads run on Telegram's existing storage queue.
- Retention is 30 days by default, with 7, 30, 90 and 365 days available. Expiry
  and quotas are applied on reads and writes. The configured per-user budget is
  1–256 MiB, default 16 MiB. A separate decoder safety bound allows at most 65536
  records, with at most 256 KiB per message. Encryption
  adds a small fixed overhead. Oldest history is evicted first. Bookmarks are
  exempt from time expiry; a bookmark-only full archive rejects new writes.
- Turning saving off stops future capture. Existing history remains viewable.
  **Reset local history** removes all history, bookmarks and the per-user key,
  including a corrupt archive. It does not disable future capture.
- Logout invalidates queued callbacks and removes that user's file and key.
  Account slot reuse, including logging back into the same user, cannot revive
  tasks queued before logout. Other users' archives are unaffected.
- Secret chats, scheduled messages, service messages, TTL, disappearing and
  view-once content are excluded. Media files are references to Telegram's
  ordinary cache and are not copied into the encrypted archive. Cache cleanup
  or Telegram availability can make those files unavailable. This feature
  can recover only snapshots already saved locally or by another enrolled device.

The bounded whole-file archive replaces the donor's plaintext Room database;
it encrypts message identifiers and text together. The separate native chat cache
now uses SQLCipher as part of profile protection.
Version 1 rejects unsupported versions and authenticated corruption without
silently replacing the existing file. There is no import of old donor databases.
Revisions and bookmarks stay local. Deleted-message snapshots can be synchronized through the explicitly enabled server archive.
Message hiding remains deferred because it also changes rendering and albums.

## Source and verification

Behavior was inspected in the local unpacked `NagramX-Privacy-dev` snapshot,
including Ayu capture/DAO/view code and Nagram's delete-own/bookmark helpers.
Exact source hashes and license attribution are in
[donor-history.json](../donor-history.json). The implementation is an Unigram rewrite;
the donor's GPL-3.0 license text remains at `.fork/translation/COPYING`.

The host JVM regression runner is `.fork/tests/check_message_history.py`. It
refuses to compile outside an OS process-tree limit of at most 4 GiB with swap
disabled. It checks encrypted restart, fresh nonces, owner/key separation,
authenticated corruption, duplicate edits, retention and record/byte quotas.
Compile `:TMessagesProj:compileDebugJavaWithJavac` with one worker under the same
hard limit. Actual results are recorded in the workspace
`docs/MESSAGE_HISTORY_PORT.md`; a successful compile is not device acceptance.

Manual acceptance on a signed-in test account is still required:

1. With saving off, delete/edit received text and media; history stays empty.
2. Enable saving, delete and edit text/media in private chats, groups, channels,
   topics and a migrated group. Search, page, copy, open and remove records;
   restart and check previous versions and bookmarks.
3. Verify retention and quotas preserve bookmarks; clear a chat, then reset the
   account. Corrupt a copied test archive and verify error/reset behavior.
4. Switch two accounts with colliding message IDs; logout and log in to the same
   slot while a write/search is pending. No old content or callback may appear.
5. Delete own messages across more than 100 results, including topics, channel
   identities, lost rights, migration, cancellation and partial server errors.
   Messages sent after the operation started must survive.
6. Verify excluded secret/TTL/view-once/scheduled content, missing media and light/
   dark themes, large text and navigation while work is pending.

Compilation results reported before profile protection do not verify the new
profile integration. The user requested no further compilation.
