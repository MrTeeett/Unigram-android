#!/usr/bin/env python3
import hashlib
from pathlib import Path
ROOT = Path(__file__).resolve().parents[2]
FILES = {'TMessagesProj/src/main/java/org/unigram/shared/contracts/UnigramSyncCrypto.java': '5780510284a34817b5eb2fd82a3b54a6c8a02bc145233369cce0f316dad74a28', 'TMessagesProj/src/main/java/org/unigram/shared/contracts/UnigramSyncClient.java': 'ea0fcb1063a866ea8750545662181705b4d421a7b23bab79124cf3c53c8290b8'}
for name, expected in FILES.items():
    data = (ROOT / name).read_bytes()
    if Path(name).suffix in (".java", ".c", ".h", ".json", ".txt", ".minisig") or Path(name).name == "LICENSE":
        data = data.replace(b"\r\n", b"\n")
    if hashlib.sha256(data).hexdigest() != expected:
        raise SystemExit("Sync client snapshot mismatch: " + name)
print("Sync client snapshots match")
ui = (ROOT / 'TMessagesProj/src/main/java/org/unigram/android/settings/UnigramServerSyncActivity.java').read_text(encoding='utf-8')
assert 'legacyConnection' not in ui and 'older Unigram version' not in ui
assert 'Factory.button(QR_REQUEST' in ui and 'Factory.button(SCAN' in ui
assert 'UnigramSyncPairingCode.action(code, connected())' in ui
assert 'UnigramServerSync.deviceRequest(' not in ui and 'UnigramServerSync.addDevice(' not in ui
print('Both QR enrollment directions exposed; obsolete manual device enrollment removed')
