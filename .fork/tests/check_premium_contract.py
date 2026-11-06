#!/usr/bin/env python3
"""Check the shared Premium state codec snapshot without compiling."""
import hashlib
from pathlib import Path
ROOT = Path(__file__).resolve().parents[2]
FILES = {'TMessagesProj/src/main/java/org/unigram/shared/contracts/UnigramLocalPremium.java': '37a7fd776288dab2fdf1f313e62055851572c79611afab1a8255ce6d4dc654ce', 'TMessagesProj/src/main/java/org/unigram/shared/contracts/UnigramQuickReply.java': '6a82016b1a16dbc8622e9e81babb38de04762e3fc29a493c544ff9c05fcd4c30', 'TMessagesProj/src/main/java/org/unigram/shared/contracts/UnigramLocalFolders.java': 'b256698f885e283585560607c4f936f4c7ff7e648449d9ca029e6653c21ad2ef', 'TMessagesProj/src/main/java/org/unigram/shared/contracts/UnigramMessageTable.java': 'a62d600b50098e4868e30feb268e784c5c409f25d108bd6b90b327f29bc7e687'}
for name, expected in FILES.items():
    data = (ROOT / name).read_bytes()
    if Path(name).suffix in (".java", ".c", ".h", ".json", ".txt", ".minisig") or Path(name).name == "LICENSE":
        data = data.replace(b"\r\n", b"\n")
    if hashlib.sha256(data).hexdigest() != expected:
        raise SystemExit("Premium state snapshot mismatch: " + name)
print("Premium state snapshot matches")
