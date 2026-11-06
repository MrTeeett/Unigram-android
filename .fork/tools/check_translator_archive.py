#!/usr/bin/env python3
"""Verify the pinned translator archive and its Android class dependencies."""
import argparse
import hashlib
import io
import struct
import zipfile

AAR_SHA256 = '08cdf350bd21b6cc063a8fb0141eed6cdf06c06772c5080ca38114dce07a8f27'
JAR_SHA256 = '9e320d75f545614afc882ad21fde6f01bb6f00ee7aa1d0afc014b110fe1db4b4'

def references(data):
    assert data[:4] == b'\xca\xfe\xba\xbe'
    position = 10
    count = struct.unpack_from('>H', data, 8)[0]
    strings, classes = {}, []
    index = 1
    sizes = {3:4, 4:4, 5:8, 6:8, 8:2, 9:4, 10:4, 11:4, 12:4, 15:3, 16:2, 17:4, 18:4, 19:2, 20:2}
    while index < count:
        tag = data[position]
        position += 1
        if tag == 1:
            length = struct.unpack_from('>H', data, position)[0]
            position += 2
            strings[index] = data[position:position+length].decode('utf-8', errors='replace')
            position += length
        elif tag == 7:
            classes.append(struct.unpack_from('>H', data, position)[0])
            position += 2
        else:
            position += sizes[tag]
            if tag in (5, 6): index += 1
        index += 1
    return {strings[index] for index in classes}

def check(path):
    raw = path.read_bytes()
    assert hashlib.sha256(raw).hexdigest() == AAR_SHA256, 'AAR digest changed'
    with zipfile.ZipFile(io.BytesIO(raw)) as archive:
        assert set(archive.namelist()) == {'R.txt', 'AndroidManifest.xml', 'classes.jar', 'proguard.txt', 'META-INF/com/android/build/gradle/aar-metadata.properties'}
        assert not archive.read('R.txt').strip(), 'Archive now has resources'
        jar = archive.read('classes.jar')
    assert hashlib.sha256(jar).hexdigest() == JAR_SHA256, 'JAR digest changed'
    android = set()
    with zipfile.ZipFile(io.BytesIO(jar)) as classes:
        for name in classes.namelist():
            if name.endswith('.class'):
                android.update(ref for ref in references(classes.read(name)) if ref.startswith('android/'))
    assert android == {'android/text/TextUtils', 'android/util/Base64'}, android
    print('Pinned archive verified; Android references: TextUtils and Base64')

if __name__ == '__main__':
    from pathlib import Path
    parser = argparse.ArgumentParser()
    parser.add_argument('archive', type=Path)
    check(parser.parse_args().archive)
