# Chats settings native port

The source of truth is `../nx-shared/catalogs/nagram-chats.v1.json`. Run
`python3 ../nx-shared/tools/unigram_chats.py --check` from this repository to check generated copies.
Donor source hashes are recorded in `.fork/donor-chats.json`; the donor GPL-3.0 text is retained at `.fork/translation/COPYING`. Existing Telegram copyright and license notices remain intact.

The UI uses the native settings section, local preferences, validated choice IDs and the same translation preferences as the existing translator. `implemented` means the control has a runtime integration; it does not mean the following manual checks have passed.

Deleted/edit history, local bookmarks, history clearing and confirmed deletion of own group messages are connected; see [message-history.md](message-history.md). Automatic capture defaults to off. Message hiding remains deferred (P6-CHAT-001). Cloud speech recognition is deferred (P6-CHAT-002); the native Telegram provider remains the default. Local Whisper recognition is now connected; see [local-transcription.md](local-transcription.md). Its build/runtime acceptance is separate from the earlier Chats confirmation below. System sharing is Android-only; Desktop integration is queued as P6-CHAT-003. Recognition audio stays on-device in local mode; model downloads use pinned Hugging Face endpoints after confirmation.

## User confirmation and manual acceptance

On 2026-09-22 the user confirmed that the current changes work and authorized
committing them. Earlier Android/PC build confirmation and the subsequent
forwarding, presence and build-warning fixes are recorded in the workspace
validation report. The detailed scenarios below remain an extended checklist;
individual results for every scenario were not recorded.

- Enable `ShowOnlineStatus` in the chat list: online uses the theme green, known last-seen <15 minutes yellow, 15–30 orange, 30–60 red; no recent marker after one hour or for hidden/unknown timestamps. Setting off preserves native online. Check threshold transitions without scrolling (up to 30 seconds), account changes, return from settings, TTL, stories, folders and themes. The missing DialogCell integration was fixed on 2026-09-22; compilation and host JVM regressions pass. User confirmation is recorded above. See `../docs/PRESENCE_MARKERS_FIX.md` in the workspace.
- Open Unigram → Chats in Russian and English, light/dark themes, narrow window/large font. Verify long titles and descriptions, animated toggles, group ordering and disabled planned rows.
- Change choices and formatting order, reopen settings, restart the client and change accounts. Check that General and translation preferences remain intact; the shared Translate switch must agree with translator settings.
- Toggle chat/header controls, sticker size/time, backgrounds, reactions, previews, full profile description, recent/group/trending stickers and online indicators. Check incoming/outgoing messages, topics, channels, RTL and switching chats.
- Exercise each incoming/outgoing double-tap action and context menu with text, photo, GIF, video and albums. Repeat with protected, paid, view-once, deleted and unavailable media. Native restrictions must remain effective.
- Forward with a comment with the preference off/on, via share selection and compose draft. Cover albums, multiple destinations, scheduled/until-online delivery, rich messages, paid messages, slow mode, errors and retry. Separate sends are not an atomic transaction.
- Reply privately while the target has a draft or edit draft. Verify the reply references the original message and the destination draft stays usable.
- Copy a photo as a sticker and paste/send it; inspect the received message type. Copy a video/GIF frame; scan rotated, mirrored, non-ASCII, multiple and blank QR images. Close the viewer/window or change account while an operation is pending.
- Remove cached photo/document/video data and download it again. An explicitly saved/exported user file must survive. Active viewing/automatic downloading can refill the cache.
- Test moderation in the source and common groups with ban-only and delete-only rights, existing member restrictions, admins/owners, no rights, lost rights, duplicate pages, more than 100 results and partial API errors. Existing restrictions must not be removed.

## Validation boundaries

All compilation must use a verified OS-level process-tree memory limit of at most 4 GiB and one worker/job. Java heap limits alone do not meet this requirement.
The workspace report `../docs/CHAT_SETTINGS_VALIDATION.md` records actual results and outstanding checks. This file lists acceptance scenarios, not claims of having run them.

## Android differences

System sharing opens Android's application chooser. Camera/keyboard/gesture/haptic controls are specific to Android and are omitted from Desktop where there is no corresponding native feature. QR reading uses the existing ZXing dependency. The media clipboard copies bounded data; cache deletion is limited to canonical managed cache directories and uses the native deletion queue for encrypted data.
