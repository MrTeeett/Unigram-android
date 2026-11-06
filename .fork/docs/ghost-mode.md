# Ghost mode — Android task, 14 October 2026

Task `ghost-mode-2026-10-14` implements Android account storage, settings, chat
exceptions and request enforcement. Cross-repository dependencies:
[shared state/sync](../../../nx-shared/docs/ghost-mode.md) and
[Desktop](../../../nx-desktop/.fork/docs/ghost-mode.md).

Open **Unigram → Ghost mode**. Long press any of the five options to pin/unpin it;
the main switch preserves pinned values. Read-after-send has its own switch and
disclosure. Open a message's menu → **Ghost mode** for separate read/typing chat
exceptions. Existing exceptions are editable/removable from the main page.
**Set up synchronization** opens cloud settings. Enroll both devices in the same
encrypted server profile and enable automatic sync. Options, pins, read-after-send
and exceptions travel atomically as `ghost.State`; its selection is under
**Detailed sync settings → Ghost mode**.

The dialogs header shows the Nagram ghost beside Unigram while privacy options are
enabled. A fully enabled mode uses the profile accent color; a partial state uses
the normal icon color at reduced opacity. The badge opens ghost settings. The top
menu provides a checked **Enable/Disable ghost mode** action; tap to switch and
long press for settings. It preserves pins and captures account identity while
the menu is open. Local edits and received sync values notify the existing account
observer group, so the header refreshes immediately. Disabling restores the
ordinary emoji or Premium badge. This latest UI addition is left for the user's
build; the agent stopped its in-progress APK build at the user's request.

Follow-up task `ghost-ui-2026-10-14` fixes the disappearing ghost when stories
collapse: that cell uses a separate status drawable. `UnigramGhostBadge` now supplies
both renderers, keeping a cached drawable per surface and identical account state
and colors. The collapsed badge opens settings with captured account identity;
disabling clears its click handler and restores the normal emoji/Premium path.
Existing stories positioning, clipping and collapse alpha are preserved.

`markDialogAsRead` returns before changing local read cursors, persisted read state,
counts, unread marks and notifications when the read policy blocks that chat.
Read exceptions retain native behavior. After a permitted after-send read succeeds,
the client fetches the actual dialog read state and feeds it through the existing
server-update path, retaining unread messages that arrived meanwhile.

Foreground/startup and events reconnection request a sync pull immediately; periodic
checks also continue while the event stream is ready. Local ghost edits request
an immediate cycle and now persist their value/version at the toggle in the
encrypted queue described in [durable local edits](../../../nx-shared/docs/sync-local-edits.md)
(task `sync-durable-edits-2026-10-14`). Pull/retry preserve that version. An
unobserved stored ghost value is deferred throughout pull and native rebasing; imported
values refresh the badges without becoming local edits. Related
[Desktop UI/read correction](../../../nx-desktop/.fork/docs/ghost-mode.md) and
[shared restart handling](../../../nx-shared/docs/ghost-mode.md) use this task ID.
No compilation or APK build was run for this follow-up, as requested.

`UnigramGhostRequests` intercepts typed requests before native serialization. Suppressed
reads, typing and story views get the response type accepted by Telegram's normal
decoder. Local reads do not advance pts. View-count fetching remains native with
increment disabled; online updates become offline. Other requests and outgoing
message payloads retain their normal path. Synthetic replies complete after
callback registration; user callbacks keep the existing queued dispatch, with no
separate pending synthetic request registry surviving cleanup.

After-send reads use request-specific account permits and the latest stored
message ID. Completion and storage callbacks recheck the captured user/backend.
Failed/scheduled sends grant no read/offline action. MessagesController annotates
content-read requests that only carry message IDs with their known chat, so voice
and mention reads respect exceptions. Unknown content context remains blocked.

`UnigramGhostSettings` uses the automatically encrypted `unigram-ghost-v1` namespace and
sync account scope. Server/bot listeners observe local edits. Imports use silent
commit/journal followed by publication and presence update. The page subscribes
while open and unregisters on destruction. Invalid storage suppresses privacy
requests with read-after-send off; failed commits preserve the prior state.

## Checks and manual acceptance

`python3 -B .fork/tests/check_ghost_java.py` compiles production settings/requests
against actual previously built Telegram TL classes. Host doubles cover Android
storage/services/schedulers. Checks cover reply decoding, exceptions, callbacks,
immediate/scheduled/failed sends, delayed completion after account reuse, separate
backends and storage failures. Set JAVA_HOME; use a verified cgroup <= 4 GiB,
swap zero, one compiler job. Changed Java integration also requires compilation
against the actual SDK/dependencies. Host tests do not establish JNI/UI acceptance.

With updated Android/Desktop clients and automatic encrypted server sync, enable
on Android and verify Desktop's open page; disable on Desktop and verify Android.
Repeat with pins, partial options, read-after-send and both exception types. Check
restart, offline/reconnect, field opt-out and a second account. Use an independent
observer for read/typing/story suppression, exceptions and presence after sends.
Cancel requests, close pages and switch accounts during pending sends. Full APK
and live two-client acceptance remain separate from host/native checks.

For the follow-up, enable ghost with stories expanded and collapse/expand repeatedly;
check the badge, taps, sync changes and account switching in both header states.
Verify normal emoji/Premium status after disabling and long titles without menu
overlap. Open/read a chat without sending: counts and unread marks must remain after
reopening and restarting. Check off/excepted reads and actual after-send receipts,
including new messages arriving during the request. Close one enabled client,
disable on the other and reopen in both directions; also toggle during startup.
These rendered checks require the user's updated builds.
