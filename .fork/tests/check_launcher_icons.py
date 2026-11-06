"""Prevent app-icon previews from diverging from the actual launcher artwork."""
from pathlib import Path
import json
import re
import subprocess
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
RES = ROOT / 'TMessagesProj/src/main/res'
CONTROLLER = ROOT / 'TMessagesProj/src/main/java/org/telegram/ui/LauncherIconController.java'
A = '{http://schemas.android.com/apk/res/android}'
CUSTOM = {'DefaultIcon': 'ic_launcher', 'UnigramPeachIcon': 'unigram_peach_launcher',
          'UnigramTwilightIcon': 'unigram_twilight_launcher'}
UPSTREAM = json.loads((ROOT / '.fork/upstream.json').read_text())['integrated']['commit']


def original(path):
    return subprocess.check_output(['git', 'show', UPSTREAM + ':' + path], cwd=ROOT)


def entries(source):
    return re.findall(r'^\s*\w+\("(\w+)", R\.(\w+)\.(\w+), R\.(\w+)\.(\w+), '
                      r'R\.string\.(\w+)(?:, true)?\)[,;]', source, re.M)


def check(source):
    icons = entries(source)
    upstream_icons = {entry[0]: entry for entry in entries(original(CONTROLLER.relative_to(ROOT).as_posix()).decode())}
    application = ET.parse(ROOT / 'TMessagesProj/src/main/AndroidManifest.xml').find('application')
    aliases = {alias.get(A + 'name').rsplit('.', 1)[-1]: alias
               for alias in application.findall('activity-alias')
               if any(category.get(A + 'name') == 'android.intent.category.LAUNCHER'
                      for category in alias.iter('category'))}
    assert len(icons) == len(aliases) == 9
    assert {entry[0] for entry in icons} == set(aliases)
    labels = {folder: {entry.get('name'): entry.text
                       for entry in ET.parse(RES / folder / 'unigram_settings.xml').findall('string')}
              for folder in ('values', 'values-ru')}
    for key, background_type, background, foreground_type, foreground, title in icons:
        alias = aliases[key]
        if key == 'DefaultIcon':
            assert alias.get(A + 'enabled') == 'true'
            launcher = alias.get(A + 'icon', '@mipmap/ic_launcher')
        else:
            assert alias.get(A + 'enabled') == 'false'
            launcher = alias.get(A + 'icon')
        stem = launcher.split('/')[-1]
        assert alias.get(A + 'roundIcon', launcher + '_round') == '@mipmap/' + stem + '_round'
        if key in CUSTOM:
            assert stem == CUSTOM[key]
            assert not re.search(r'"' + key + r'"[^\n]*, true\)', source), key
            assert re.fullmatch(r'unigram_icon_[123]_foreground', foreground), key
            for suffix in ('', '_round'):
                adaptive = ET.parse(RES / 'mipmap-anydpi-v26' / (stem + suffix + '.xml'))
                assert adaptive.find('background').get(A + 'drawable') == f'@{background_type}/{background}', key
                assert adaptive.find('foreground').get(A + 'drawable') == f'@{foreground_type}/{foreground}', key
        else:
            prior = upstream_icons['DefaultIcon' if key == 'TelegramIcon' else key]
            assert (background_type, background, foreground_type, foreground) == prior[1:5], key
            old_stem = 'ic_launcher' if key == 'TelegramIcon' else stem
            for folder in ['mipmap-anydpi-v26', *['mipmap-' + d for d in ('mdpi', 'hdpi', 'xhdpi', 'xxhdpi', 'xxxhdpi')]]:
                extension = '.xml' if folder.endswith('v26') else '.png'
                for suffix in ('', '_round'):
                    current = RES / folder / (stem + suffix + extension)
                    path = RES / folder / (old_stem + suffix + extension)
                    actual, expected = current.read_bytes(), original(path.relative_to(ROOT).as_posix())
                    if extension == '.xml':
                        actual, expected = actual.replace(b'\r\n', b'\n'), expected.replace(b'\r\n', b'\n')
                    assert actual == expected, str(current)
        if key in CUSTOM or key == 'TelegramIcon':
            for folder, values in labels.items():
                assert values.get(title), f'Missing {folder} caption: {title}'
    assert {labels['values-ru'][icon[5]] for icon in icons if icon[0] in CUSTOM} == {'Небо', 'Персик', 'Сумерки'}
    assert sum(', true)' in line for line in source.splitlines() if re.match(r'\s*\w+\("', line)) == 3
    print('Three unfilled Unigram styles and all six original Telegram icons match launcher aliases; captions and Premium behavior preserved')


if __name__ == '__main__':
    check(CONTROLLER.read_text(encoding='utf-8'))
