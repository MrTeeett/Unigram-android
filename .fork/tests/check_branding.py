"""Check launcher resources, adaptive layers and the theme-tinted ghost mask."""
from pathlib import Path
import struct
import xml.etree.ElementTree as E

ROOT = Path(__file__).resolve().parents[2]
RES = ROOT / 'TMessagesProj/src/main/res'
A = '{http://schemas.android.com/apk/res/android}'
custom = {'ic_launcher', 'unigram_peach_launcher', 'unigram_twilight_launcher'}
for stem in [*sorted(custom), 'telegram_launcher', *[f'icon_{i}_launcher' for i in range(2, 7)]]:
    for suffix in ('', '_round'):
        tree = E.parse(RES / f'mipmap-anydpi-v26/{stem}{suffix}.xml')
        if stem in custom:
            for name in ('foreground', 'background', 'monochrome'):
                reference = tree.find(name).get(A + 'drawable')
                assert reference.startswith('@drawable/unigram_')
                assert (RES / (reference[1:] + '.xml')).is_file()
        for density, side in [('mdpi', 48), ('hdpi', 72), ('xhdpi', 96), ('xxhdpi', 144), ('xxxhdpi', 192)]:
            data = (RES / f'mipmap-{density}/{stem}{suffix}.png').read_bytes()
            assert data[:8] == b'\x89PNG\r\n\x1a\n'
            assert struct.unpack_from('>II', data, 16) == (side, side)
paths = list(E.parse(RES / 'drawable/unigram_ghost.xml').iter('path'))
assert paths and all(p.get(A + 'fillColor') == '#ffffffff' for p in paths)
assert all(p.get(A + 'strokeColor') == '#ffffffff' for p in paths)
source = (ROOT / 'TMessagesProj/src/main/java/org/unigram/android/settings/UnigramGhostBadge.java').read_text()
assert 'R.drawable.unigram_ghost' in source and 'fragment.getThemedColor' in source
values = E.parse(RES / 'values/strings.xml')
assert values.find("string[@name='AppName']").text == 'Unigram'
assert values.find("string[@name='AppNameBeta']").text == 'Unigram Beta'
print('Unigram Android launcher layers, densities, names and ghost mask passed')

# These keys address existing data; branding must never rename them.
legacy_storage = {'TMessagesProj/src/main/java/org/unigram/android/settings/UnigramBotSync.java': ['nx_settings_v1',
                                                                                  'nx_settings_v2',
                                                                                  'nx_settings_v3',
                                                                                  'nx_nagram_translation'],
 'TMessagesProj/src/main/java/org/unigram/android/settings/UnigramServerSync.java': ['nx_nagram_translation'],
 'TMessagesProj/src/main/java/org/unigram/android/settings/UnigramSettingsTransfer.java': ['nx_nagram_translation'],
 'TMessagesProj/src/main/java/org/unigram/android/translation/donor/config/ConfigItem.java': ['nx_nagram_translation'],
 'TMessagesProj/src/main/java/org/unigram/android/settings/UnigramFolderIcons.java': ['nx-folder-icons-'],
 'TMessagesProj/src/main/java/org/unigram/android/settings/UnigramPushPreferences.java': ['nx-push'],
 'TMessagesProj/src/main/java/org/unigram/android/settings/UnigramSyncPairing.java': ['nx-sync-pairing-cleanup-v1'],
 'TMessagesProj/src/main/java/org/unigram/android/settings/UnigramSyncSetup.java': ['nx-sync-ssh-hosts'],
 'TMessagesProj/src/main/java/org/unigram/android/history/UnigramMessageHistory.java': ['nx-history-'],
 'TMessagesProj/src/main/java/org/unigram/android/proxy/UnigramXray.java': ['nx_xray']}
for name, keys in legacy_storage.items():
    source = (ROOT / name).read_text(encoding='utf-8')
    assert all('"' + key + '"' in source for key in keys), 'Changed durable data key: ' + name
print('Legacy settings, SSH pins, history and CloudStorage identifiers preserved')
