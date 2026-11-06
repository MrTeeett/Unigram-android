"""Check actual APK localization assets and string-ID bindings for fork settings."""
from pathlib import Path
import struct
import sys
import xml.etree.ElementTree as ET
import zipfile

ROOT = Path(__file__).resolve().parents[2]


def java_hash(value):
    result = 0
    for unit in struct.unpack('<' + 'H' * (len(value.encode('utf-16-le')) // 2), value.encode('utf-16-le')):
        result = (31 * result + unit) & 0xffffffff
    return result


def localization(data):
    count, = struct.unpack_from('<I', data)
    offset, values = 4, {}
    for _ in range(count):
        key, = struct.unpack_from('<I', data, offset)
        offset += 4
        size = data[offset]
        header = 1
        if size == 254:
            size = int.from_bytes(data[offset + 1:offset + 4], 'little')
            header = 4
        start = offset + header
        values[key] = data[start:start + size].decode('utf-8')
        offset += (header + size + 3) & ~3
    assert offset == len(data), 'Invalid localization asset length'
    return values


def check(apk):
    with zipfile.ZipFile(apk) as archive:
        bindings = archive.read('assets/string_resource_ids.bin')
        count, = struct.unpack_from('<I', bindings)
        assert len(bindings) == 4 + count * 8
        names = {struct.unpack_from('<II', bindings, 4 + i * 8)[1] for i in range(count)}
        for language, folder in [('en', 'values'), ('ru', 'values-ru')]:
            values = localization(archive.read(f'assets/localization_{language}.bin'))
            checked = 0
            for filename in ('unigram_translation.xml', 'unigram_transcription.xml', 'unigram_settings.xml'):
                for entry in ET.parse(ROOT / 'TMessagesProj/src/main/res' / folder / filename).getroot().findall('string'):
                    name = entry.attrib['name']
                    key = java_hash(name)
                    assert key in names, f'Missing resource-ID binding: {name}'
                    assert key in values, f'Missing {language} localization: {name}'
                    if ''.join(entry.itertext()).strip():
                        assert values[key], f'Empty {language} label: {name}'
                    checked += 1
            expected = {'TranslatorSettings': 'Переводчик', 'UnigramFeatures': 'Возможности Unigram'} if language == 'ru' else {'TranslatorSettings': 'Translator', 'UnigramFeatures': 'Unigram features'}
            for name, value in expected.items():
                assert values[java_hash(name)] == value, (language, name)
            print(f'PASS {language}: {checked} fork labels with runtime ID bindings')


if __name__ == '__main__':
    check(Path(sys.argv[1]))
