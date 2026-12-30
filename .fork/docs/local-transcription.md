# Local speech transcription

## Telegram TinyASR

In Unigram Settings → Chats → Transcription service, choose **Telegram TinyASR (offline)**.
Open **Transcription models** to manage speech languages in Telegram's speech settings.
Download the required languages while connected. Language availability depends on the
Telegram account and the client’s speech catalog. Audio must also be on the device.

The explicit TinyASR option runs the Telegram recognizer locally. If a language,
model or message is unavailable, the client does not retry through cloud transcription.
The provider selection and downloaded files stay on this device. Choose **Local (offline)**
for the separate Whisper and GGUF model list. Changing services keeps downloaded files.

To verify, download a language and a voice message, disconnect, open the transcript,
cancel an in-progress request and retry. Repeat with a round video and a missing
language. Check that the missing language prompts for setup or fails locally.

## Russian model additions — 2026-10-14

Both clients now offer Parakeet TDT 0.6B v3 (Q4_K_M and Q8_0), Nemotron 3.5
ASR 0.6B (Q4_K_M), Whisper Small (GGUF Q8_0), and Whisper Large v3 Turbo
(GGUF Q8_0). All five support Russian, require a 64-bit client, and accept
up to five minutes of audio. All existing model identifiers and files remain supported.
Open Unigram Settings → Chats → Transcription service → Local (offline), then
download/select a model in Transcription models.

The main 64-bit choices are Parakeet Q8 (first, explicitly recommended),
Parakeet Q4 (smaller download), Whisper Turbo GGUF Q8 (accuracy) and the original
Whisper Turbo Q5 (beam/Flash Attention compatibility). Tiny, Base, Small,
Nemotron and Whisper Small GGUF are excluded from this main list. Previously
selected, installed or partially downloaded models remain in Other models;
selection and model files are never migrated or deleted automatically.
Both clients consume this architecture-specific policy from the shared catalog.

The additional engine is transcribe.cpp 0.4.0, pinned to
`f1dcd15858c4bbba87ca97862b4e448b2cf15b8f`. It is built from static dependencies
inside a separate `unigram_gguf` shared library that exports only the three adapter
functions. Its GGML symbols remain private to avoid collisions with the existing
Whisper/GGML runtime. The canonical C adapter and CMake helper live in
`nx-shared/native/transcription`; the shared catalog generator mirrors them
into both clients. Each model has its own immutable URL, byte size and SHA-256.
Model license texts and attribution are in `.fork/transcription/model-licenses`.

The GGUF runtime inherits the parent CMake configuration, including the
optimized native configuration selected by Android Release variants. Debug
keeps its inference optimizations. Library outputs are separated by
configuration, including import libraries on Windows. From the workspace root,
`make android BUILD_TYPE=Release` selects the Release APK and its native modules;
`BUILD_TYPE=Debug` selects Debug. Existing prebuilt Android archives are reused.

These five additions and the existing Whisper models run on CPU only. The thread and unload settings apply to both engines.
Parakeet/Nemotron use their own decoders; Whisper beam-search and Flash Attention
controls apply to the existing Whisper models. For GGUF Whisper, Fast disables
temperature retries; Balanced and Thorough currently use the engine's same
default greedy decoder. The model screen identifies which engine supports these controls.
Inference cancellation reaches the CPU compute backend as well as the public
session callback; both callbacks are cleared before returning, including errors.
Model initialization can still delay cancellation until allocation/loading ends.

Android uses the same MediaCodec decoder and JNI entry points; Desktop uses the
same FFmpeg decoder and serial worker. Existing model caching, account/media
restrictions, offline behavior and proxy/download policy continue to apply.
32-bit builds use a stub for the unavailable additional engine; the main
choices are Whisper Base (recommended) and Small.

Measured results and complete transcripts:
[2026-10-14 benchmark report](https://github.com/MrTeeett/Progect-NX-Shared/blob/main/docs/local-transcription-benchmarks-2026-10-14.md).

The notes below describe the original port and its regression checklist.


Source implementation added on 2026-09-24. The user will build both clients;
no compilation or client runtime checks were run during this port.

Open Unigram Settings → Chats → Transcription service → Local Whisper (offline).
Open Transcription models, explicitly download and select a model, then tap
the native transcription button on a voice or round video message. Missing
message media is downloaded through Telegram's native downloader and transcribed
automatically after completion, with the button pending throughout both stages.
Errors leave the same button available for retry. Cancellation detaches the
transcription operation immediately; shared media downloads remain available
to playback and other views. Model installation remains an explicit settings action.
Tap again to cancel. The language accepts `auto` or a Whisper code (`ru`, `en`).
Telegram remains the default provider. Local errors never trigger a cloud request.

The transcription settings include **Unload model from memory**: immediately
(the default), or after 1, 5, 15 or 30 idle minutes. A nonzero interval reuses one
native context for consecutive messages. The deadline runs from the last completed
transcription and responds to settings changes without restarting idle time.
The inference executor also performs all delayed releases, so a timer cannot
free a context in use. Errors, cancellation, model/provider changes, model
deletion, logout and Android memory pressure release the context; active work
finishes or observes cancellation before release. Downloaded model files remain.

Android uses a dedicated unigram_whisper JNI library, MediaCodec decoding and existing MessagesStorage voice transcription fields. Models are stored under noBackupFilesDir/transcription/models. SOCKS5 without authentication is supported; configured unsupported proxies fail without a direct fallback.

The donor snapshot is NagramX-Privacy-dev, compared against
c67c50df153a6a07ac42190f4c32a8fc23268b8c; exact source hashes and revision match
flags are in `.fork/donor-transcription.json`. The donor runtime base is
whisper.cpp v1.9.3 (371b5a7561823ab2bb32142d2751e35e7534727b), including its
RAII allocation-failure patch. GPL-3.0 donor text is retained at
`.fork/translation/COPYING`; runtime MIT notices are in the vendored tree.

The recorded Unigram patch `.fork/transcription/whisper-cancellation.patch` adds
per-call GGML abort callbacks, including language detection, and cancellation
checks during mel preparation. Callbacks are cleared on every return/exception
so a cached context never keeps the previous JNI call's cancellation object.
The patch also preserves caller ownership on KV-cache allocation failure.
Donor source and patch hashes are recorded separately; the runtime manifest
covers patched files. Native model initialization can still delay cancellation.

Whisper and GGML are compiled with `-O3` in Debug too. Previously only the JNI
wrapper had this flag; the actual inference kernels were unoptimized. The
override is scoped to the dependency function and preserves Debug symbols,
the selected ABI, portable CPU features and flags of other native libraries.
The user confirmed fast desktop inference even with Large v3 Turbo after the
AVX2/thread optimization; no independent timing benchmark was run by the agent.

The shared catalog is `../nx-shared/catalogs/local-transcription.v1.json`.
Models use an immutable Hugging Face revision, exact byte sizes and SHA-256.
Downloads support pause/resume/delete, HTTPS host allowlists, five redirects
and checksum verification before installation. Network authorization uses the
existing ModelDownload policy with explicit user consent and a pinned manifest;
`integrityVerified` denotes the pinned catalog at request time, while downloaded
bytes are verified separately before installation. Pure policy evaluation does
not opt users into logging allowed requests in Connection Ledger.

By default one inference per process uses 1–4 CPU threads. Manual limits are configurable. Encoded input is capped at
128 MiB; Tiny/Base permit 30 minutes on 64-bit or 10 on 32-bit, Small 15/5,
and Large v3 Turbo 5 minutes on 64-bit only. Recognition uses CPU only; inference never starts external processes. These are input limits, not a hard application RAM guarantee.
Model hashing/loading may delay cancellation; inference/decode check cancellation.
The model screen shows a progress bar, downloaded/total bytes, percentage,
transfer speed and estimated remaining time (h:mm:ss). Speed is the average
for the current transfer, excluding previously downloaded bytes on resume.
Estimation starts after one second; after five seconds without data, the screen
shows a waiting state instead of an outdated ETA. Connecting, pausing and
checksum verification have separate statuses. Paused downloads retain their
byte count and progress. Native transcription pending indicators are shown.
TTL/view-once and other ineligible messages retain their native restrictions.

## Static checks

```sh
python3 -B .fork/tests/check_local_transcription.py
python3 -B ../nx-shared/tools/unigram_transcription.py --check
python3 -B ../nx-shared/tools/unigram_chats.py --check
```

These check source registration, vendor hashes, generated catalogs and hook
budgets only. They do not prove that the decoder, JNI or Qt code compiles or runs.
Compilation requires the verified OS-level process-tree memory budget and
parallelism specified by the current AGENTS.md/user instructions. Build and
device checks for the additions above are recorded in the benchmark report.

## Manual acceptance after the user builds

- Confirm the Debug compile commands for Whisper and GGML C/C++ sources include
  `-O3`, then time the same short recording with Tiny, first with a cold model
  and again before its idle timeout. Verify cancellation still works.
- Install Base, pause/resume, change model, delete installed and partial files;
  cover insufficient space, corrupt hashes, interrupted downloads and proxy failure.
- Transcribe Russian/English voice and round video with auto/fixed language;
  repeat offline, without Premium, and after reopening a chat with cached audio.
- Cancel, retry an error, start another message/account, log out or close the
  window while pending; late results must not reach another account/message.
- Disable media auto-download and transcribe an undownloaded voice/round video
  with one tap. Repeat with an existing download, a failed/cancelled download,
  and immediate cancel/retry; stale callbacks must not affect the new operation.
- Exercise empty/corrupt/oversized/long audio, unsupported 32-bit models and TTL
  messages. Ensure local failure never initiates Telegram/cloud transcription.
- Verify immediate/one-minute unloading, reuse before expiry, a fresh interval
  after another message, and changing the interval while idle or busy. Check
  model replacement/deletion, logout and Android memory-pressure callbacks.

Full workspace handoff: `../docs/LOCAL_TRANSCRIPTION_PORT.md` from the repository root.
External cloud recognizers remain deferred as P6-CHAT-002.

## Inference settings

Unigram Settings → Chats → Voice transcription exposes these controls for local Whisper:

- Recognition uses **CPU only**. The former device selector is hidden, and stored
  device preferences are ignored.
- **CPU threads**: the slider offers Auto and 1–16, capped by available logical
  processors. Dragging changes the pending value; Save applies it once and Cancel
  leaves the saved value unchanged. Auto retains the previous per-platform limit
  (desktop 6, Android 4, leaving one logical processor free when possible).
  This bounds recognition workers, not all application threads or RAM.
- **Recognition mode**: Fast uses greedy decoding without temperature retries;
  Balanced retains greedy decoding with Whisper's existing retry defaults;
  Thorough uses beam search with five candidates and best-of-five retries.
  Thorough may improve difficult passages but can be substantially slower.
- **Save memory (Flash Attention)**: off by default; changes the actual attention
  kernels on CPU. Speed and memory savings depend on hardware/model.

Values are captured once per transcription; changes do not mutate a running
operation. Cached contexts are reused only when model and attention mode match. Model/idle settings and cancellation retain their existing behavior.
Changing CPU threads or decoding quality does not require reloading weights.

## CPU build and validation

The application wrappers force CPU on and GPU backends off. There is no Vulkan
build selector. The frozen vendor tree and historical Vulkan patch are retained
for provenance; they do not enable GPU recognition in Unigram.

Regression acceptance: compare Auto and manual thread limits, Save and Cancel,
change attention with a warm model, cancel and quit during recognition, and
check that a previously stored GPU preference still runs on CPU. Host checks
cover controller state and source contracts; inference, thermals and drawing
still require testing on the target device.

## User-reported acceptance (2026-09-24)

The user confirmed that the implementation and added recognition settings work
and requested committing the changes. Earlier desktop feedback confirmed fast
recognition with the largest offered model after CPU optimization. This records
user testing; the agent performed source/catalog checks without running builds.
The detailed hardware checks above remain a manual regression checklist.

После исправлений от 6 октября 2026 загрузка только для распознавания не создаёт
plaintext-копию медиа: Desktop получает данные в память, Android использует
отдельную зашифрованную загрузку и MediaDataSource. Временные файлы Android
удаляются при завершении/отмене. Ранее явно скачанные пользователем файлы
продолжают использоваться. Подробности и границы проверки:
[защита профиля](device-profile.md).
