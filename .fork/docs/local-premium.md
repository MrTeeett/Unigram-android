# Local Premium and message editors

## Local folder unread counters — 19 October 2026

Local folders now participate in MessagesStorage's initial, incremental and
mute/reset unread calculations. They are supplied as a separate in-memory list
on the storage queue. Server filters, their ID map, database writes and remote
folder updates keep their original list, so a local and server folder sharing
an ID are counted independently. Disabling local folders clears the extra list;
storage cleanup also releases it. Folder rules and the Unigram muted-count preference
are applied by the existing native counter implementation.

On the connected phone, local folders were enabled and Hide unread counts was
Disabled, but all six icon tabs lacked unread numbers in their accessibility
descriptions as well as visually. The projected local filters started with
unreadCount/pendingUnreadCount = -1 and were absent from the storage counter
list. Correcting title geometry alone could not populate those counters.

The source change still requires a rebuilt APK. Verify counts after startup,
new messages, reads, mute/unmute, folder edits/imports, local-mode on/off,
account switching and logout. Cover all three tab label modes and all three
Hide unread counts values, including unread muted chats and overlapping local
and server folder IDs. Confirm that local edits do not change server folders.

Tracking: `LP-ANDROID-01/02/03/04/06/09/10`; shared state and Desktop counterparts are linked
in [the implementation record](../../../nx-shared/docs/local-premium-implementation.md).

Open **Unigram settings → Premium**. Local appearance starts disabled. It provides
a self-profile badge, emoji status/expiry, name/profile colors and background
emoji, available animated avatars and optional hiding of sponsored inserts.
Choose the launcher icon in Telegram's normal appearance settings. Choose the
status and name/profile colors through the existing Telegram profile/settings
controls. Premium contains their local capability switches. The entire speech
recognition group and Premium display switches have moved from Chats without
changing preference keys or values.

Expanded message editing and **AI Editor: Unigram translator** are independent
switches, initially on. The existing native editor can author rich documents
without a subscription. Sending preserves real Telegram entitlement checks and
offers ordinary-text conversion for unsupported blocks. Local AI mode only
translates through the selected Unigram provider/key settings. Styles, proofreading,
emojify, generation and an on-device model are marked planned. Disabling the
local editor/AI switches restores the upstream behavior.

The editor is labeled **Expanded editor (beta)** in settings. Markdown parsing
and table conversion are in beta.
With this option enabled, plain Markdown is converted on
opening the editor and on paste. Headings become bold, lists keep their
markers/indentation, links remain clickable, and quotes/code use ordinary
Telegram formatting. Already formatted input and code are not reparsed.
The result is editable before sending and readable by ordinary Telegram clients.
Markdown paragraphs/sections retain a blank line between them; list rows remain
compact, and code's internal line breaks are retained. Explicit blank paragraph
rows survive subsequent ordinary-editor conversion.

**Auto-convert without Premium** is a separate, initially disabled editor
option. With local editing enabled and no official subscription, pressing Send
converts supported text/table content and continues sending without the Premium
conversion sheet. Pending uploads, unsupported attachments/blocks and existing
limits keep their guards; scheduling and the normal sending pipeline remain in
use. Turning the option on or pasting text does not send a message. Appearance
reset retains it; it syncs in `premium.State` (bit 128), requiring current clients.

Small plain tables become monospaced grids up to 36 character positions;
wider tables, uncertain Unicode widths, styled cells and tables within quotes
become labeled cards retaining every value and link. Merged cells use generic
column labels. Very long repeated headers become a single numbered legend.
Markdown images become links to the image with the alt text; formatting does
not download them. Manual tables use the same formatter when converting to an
ordinary message. Existing size/row/depth limits still apply; an unsuccessful
Markdown auto-import leaves the source text available. Sending/splitting is
not automatic. CommonMark and the native rich-text import/conversion are reused;
there is no AI request, new model download or sync-server change.

Self-profile overrides are resolved for rendering without rewriting TL users.
`UnigramPremiumSettings` scopes encrypted preferences by account ID and environment;
`UnigramLocalPremium` is generated from nx-shared. There is no global fake Premium
flag. The synchronized `premium.State` includes the flags, selected document
IDs, expiry and colors. **Settings transfer → Premium** owns sync selection
alongside the other categories. Configure the bot or server there. New snapshots
use v3, read v2/v1 when absent, and retain previous snapshots for older clients.

**Local quick replies** provides 32 named slots with a title and plain text.
Hold the chat's attachment button or use the Unigram attachment menu to insert a
template at the caret/selection. Sending is a separate normal action. Each slot
has its own account/environment-scoped encrypted value and sync version.
Use the single **Quick replies** switch in Settings transfer → Premium.
It selects all templates in one preference write while retaining their separate
sync versions. An existing partial selection stays intact until toggled;
the switch is on when any template is selected. Off disables all templates.
Clearing a slot writes an empty value with a new version. The appearance reset
does not erase templates. Local Premium must be enabled to insert a template.

**Local folders, pins and tags** is a separate switch under Premium, independent
of the appearance switch and official subscription. The first activation copies
the current folders and pins. Edit them through Telegram's normal folder page,
chat pin menus and drag gestures. Limits: 32 folders; 200 explicit inclusions,
exclusions or pins per list. Tags are the native colored folder labels beside
chats, including multiple labels for membership in several folders.

All folder mutations, tag/color changes and pins stay in the encrypted Unigram store,
even on an officially subscribed account. Shared-folder invite links are disabled
for local folders. Disabling the mode restores the server view and retains the
private state. An editor opened in another mode cannot save into the new mode.
Local pin ordering does not rewrite the dialog's server `pinned` fields; cached
display order is invalidated on dialog sorting, local edits and imports.
The common transfer page has one opt-in for **Folders, pins and chat tags**.
Each folder retains its own sync version. Secret-chat references remain usable
only on a device that owns that secret chat; Desktop preserves them without
displaying another chat in their place.

## Runtime acceptance — pending

1. On an account without Premium, open the new page and toggle local appearance.
   Select a status, expiry and both color palettes through native Telegram
   profile/appearance controls. Check the main title,
   profile, user search and outgoing name/reply rendering. Disable/reset and
   verify the server profile is restored. Another ordinary Telegram client
   should keep the server profile throughout.
2. Change and expire a status while the app is open; restart; change accounts;
   log out/in; check a test-backend account with the same numeric ID. Another
   user's profile must never inherit these values.
   Open the native status picker from a non-selected account. Clear its recent
   statuses in local mode and verify that no Telegram mutation RPC is sent.
3. Enable sponsored hiding with an insert already visible and reopen the chat.
   Existing ordinary posts remain. Check avatar animation with Lite Mode and
   missing video files. Change launcher icon, restart and reset the icon.
4. Open the native expanded composer and attachment editor without Premium. Try formatting, table,
   link and media blocks; undo/redo, save draft and reopen. Check both lossless
   ordinary text and the explicit conversion choice for unsupported blocks.
5. Use AI translation on plain and rich drafts. Switch language, cancel/dismiss
   during a request, change provider, simulate failure and try Apply/Send.
   Failed/loading/planned content must not become a sendable result. Style/Fix
   and generation must not issue Telegram AI requests in local mode. Repeat
   from photo captions and from a chat whose account differs from the selected
   account. A late response from the previous account or backend must be ignored.
6. For each transport separately, enable the Premium category and field on
   Android and Desktop. Transfer selections, switch off/reset remotely, change
   values offline on both devices, restart before acknowledgment, and apply a
   corrupt or wrong-account file. Verify normal conflict handling and recovery.
   Restore old v1 and v2 bot copies, publish v3, and confirm old generations survive.
7. Change every speech setting from Premium; check parent visibility, model
   picker, values after restart, and absence of the group in Chats.
8. Create/edit/clear quick replies, insert into empty and nonempty composers,
   replace a selection and undo. Switch chat/account while a picker is open.
   Change different slots offline on two devices; clear one and deliver an old
   update. Verify independent merging, no resurrection, per-slot opt-in and
   no automatic sending.
9. With and without official Premium, enable local organization and create,
   edit, remove and reorder folders using automatic rules and explicit chats.
   Check colored tags, same-length renames and emoji titles. Pin/unpin and drag
   in All Chats, archive and custom folders; cover the limits and mixed secret
   and ordinary chats. Another Telegram client must retain its original folders,
   tags and pins. No corresponding mutation RPC may leave Unigram in local mode.
10. Restart offline, switch accounts/backends, import folders and disable the
    mode with an editor still open. It must not publish a local folder into
    Telegram. Repeat Android ↔ Desktop through both transports, including
    independent folder edits, deletion followed by an old update, and opt-in
    isolation from Premium appearance and quick replies.
11. Paste the Markdown sales report into the chat field before opening the
    editor, and directly into the editor with a selection. Verify headings,
    nested lists, styles, quote, links and literal fenced code. The wide report
    must retain all five column values as cards; a small two-column table must
    align. Cover emoji/CJK cells, links/styled headers, long headers, clipboard
    HTML, manual tables and code-block paste. Undo/redo and reopen drafts;
    repeat with free and officially subscribed accounts, small screens and
    large fonts. Inspect a sent message in a normal client. Exercise size/depth
    limits and preserve oversized input for manual editing.
12. Check blank lines around every heading, table, list, quote, divider and code
    in `nx-shared/vectors/message-report.v1.json`, then reopen/convert the draft.
    Turn Auto-convert on/off and Send a manual table on a free account: on must
    continue without a purchase prompt, off must retain the choice. Check a
    real Premium account, editor-off state, scheduled sends, pending uploads,
    attachment/unknown-block refusal, undo and length limits. Transfer the
    choice between clients and verify that appearance reset retains it.

The user confirmed the updated Android/Desktop builds compile successfully.
These scenarios have not yet been run against rebuilt clients. The shared
native conformance and Java type checks are recorded in nx-shared. The source
type check uses cached client classes and SDK 36;
it does not replace a complete Gradle build or a device test. Every
compiling check requires a verified process-tree limit of at most 4 GiB and one
worker; a JVM heap option alone is insufficient.

`python3 -B .fork/tests/check_message_markdown.py` tests the production pure
Markdown-to-HTML stage using the cached CommonMark dependency on the host JVM.
Its 11 cases cover the complete report, formatting, nested lists, links/emoji,
quotes, code, escaped HTML, image links and depth rejection. Six spacing cases,
16 preparation-for-send cases and attachment/unknown-block rejection also run
production methods against small UI/type substitutes. It does not run Android's
RichHtml/Spannable conversion or the UI; those are runtime acceptance above.
Run compiling checks inside the verified cgroup; shared table parity is checked
in nx-shared.
