"""Fetch or reuse the exact public Maven AOSP JARs; never installs an Android SDK.

One download attempt per missing artifact, normal HTTPS certificate validation,
and published Maven checksums. Incomplete files are retained, never auto-retried.
"""
from __future__ import annotations

import hashlib
import json
from pathlib import Path
import re
import shutil
import ssl
import sys
import urllib.error
import urllib.parse
import urllib.request
import zipfile


ROOT = Path(__file__).resolve().parent
WORKSPACE = ROOT.parents[1]
DESTINATION = ROOT / 'robolectric-deps'
CACHE = WORKSPACE / 'tools-portable/jvm-verification-cache/caches/modules-2/files-2.1/org.robolectric/android-all-instrumented'
BASE = 'https://repo.maven.apache.org/maven2/org/robolectric/android-all-instrumented/'
VERSIONS = ('9-robolectric-4913185-2-i7', '15-robolectric-12650502-i7')


def emit(**record):
    print(json.dumps(record, ensure_ascii=False), flush=True)


class OfficialRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, request, fp, code, message, headers, new_url):
        destination = urllib.parse.urlsplit(new_url)
        if destination.scheme != 'https' or destination.hostname != 'repo.maven.apache.org':
            raise RuntimeError('Refusing redirect outside official Maven Central HTTPS')
        return super().redirect_request(request, fp, code, message, headers, new_url)


OPENER = urllib.request.build_opener(
    OfficialRedirect(), urllib.request.HTTPSHandler(context=ssl.create_default_context()))


def request(url):
    return OPENER.open(urllib.request.Request(url, headers={
        'User-Agent': 'HaoduoyuLocalVerification/1.0', 'Accept-Encoding': 'identity'}), timeout=60)


def digest_file(path, algorithm):
    digest = hashlib.new(algorithm)
    with path.open('rb') as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b''):
            digest.update(chunk)
    return digest.hexdigest()


def official_checksum(url):
    for algorithm, width in (('sha256', 64), ('sha512', 128)):
        checksum_url = url + '.' + algorithm
        try:
            with request(checksum_url) as response:
                raw = response.read(4097)
                if len(raw) > 4096:
                    raise RuntimeError('Unexpectedly large official checksum response')
                text = raw.decode('ascii').strip()
                match = re.fullmatch(r'([0-9a-fA-F]{' + str(width) + r'})(?:\s+\*?[^\r\n]+)?', text)
                if match is None:
                    raise RuntimeError('Malformed official checksum response at ' + checksum_url)
                value = match.group(1).lower()
                emit(stage='official_checksum', url=checksum_url, status=response.status,
                     algorithm=algorithm, digest=value)
                return algorithm, value, checksum_url
        except urllib.error.HTTPError as error:
            emit(stage='checksum_http_error', url=checksum_url, status=error.code)
            if error.code != 404:
                raise
    raise RuntimeError('Neither SHA256 nor SHA512 is published for ' + url)


def prepare(version):
    filename = 'android-all-instrumented-' + version + '.jar'
    url = BASE + version + '/' + filename
    target = DESTINATION / filename
    algorithm, expected, checksum_url = official_checksum(url)
    if target.exists():
        if digest_file(target, algorithm) != expected:
            raise RuntimeError('Existing destination checksum mismatch; preserved: ' + str(target))
        origin = {'type': 'existing_verified_destination', 'url': url}
    else:
        candidates = sorted((CACHE / version).glob('*/*.jar'))
        candidates.append(ROOT / 'jvm-tests/build/robolectric-framework' / filename)
        source = next((path for path in candidates
                       if path.is_file() and digest_file(path, algorithm) == expected), None)
        partial = target.with_suffix(target.suffix + '.part')
        if partial.exists():
            raise RuntimeError('Existing partial is preserved; no automatic retry: ' + str(partial))
        if source is not None:
            with source.open('rb') as stream, partial.open('xb') as output:
                shutil.copyfileobj(stream, output, length=1024 * 1024)
            origin = {'type': 'verified_existing_maven_artifact', 'path': str(source), 'url': url}
            emit(stage='reused_verified_cache', version=version, bytes=partial.stat().st_size)
        else:
            emit(stage='download_start', version=version, url=url, partial=str(partial))
            with request(url) as response, partial.open('xb') as output:
                declared = response.headers.get('Content-Length')
                expected_bytes = int(declared) if declared is not None else None
                emit(stage='download_response', url=url, status=response.status,
                     expected_bytes=expected_bytes)
                count = 0
                reported = 0
                while True:
                    chunk = response.read(1024 * 1024)
                    if not chunk:
                        break
                    count += len(chunk)
                    if count > 1024 * 1024 * 1024 or (expected_bytes is not None and count > expected_bytes):
                        raise RuntimeError('Download exceeds declared or bounded size')
                    output.write(chunk)
                    if count - reported >= 16 * 1024 * 1024:
                        emit(stage='download_progress', version=version, bytes=count,
                             expected_bytes=expected_bytes)
                        reported = count
                if expected_bytes is not None and count != expected_bytes:
                    raise RuntimeError('Download ended before the declared byte count')
            origin = {'type': 'official_https_download', 'url': url}
        if digest_file(partial, algorithm) != expected:
            raise RuntimeError('Official checksum mismatch; partial retained: ' + str(partial))
        partial.rename(target)
    with zipfile.ZipFile(target) as archive:
        entries = archive.namelist()
        if len(entries) != len(set(entries)) or 'android/app/Application.class' not in entries:
            raise RuntimeError('Unexpected framework ZIP directory')
    record = {'filename': filename, 'version': version, 'bytes': target.stat().st_size,
              'sha256': digest_file(target, 'sha256'),
              'official_checksum': {'algorithm': algorithm, 'digest': expected, 'url': checksum_url},
              'origin': origin, 'zip_entries': len(entries)}
    (DESTINATION / (filename + '.' + algorithm)).write_text(expected + '\n', encoding='ascii')
    (DESTINATION / (filename + '.receipt.json')).write_text(
        json.dumps(record, indent=2, ensure_ascii=False) + '\n', encoding='utf-8')
    emit(stage='artifact_verified', **record)
    return record


def main():
    DESTINATION.mkdir(parents=True, exist_ok=True)
    records = [prepare(version) for version in VERSIONS]
    (DESTINATION / 'framework-receipt.json').write_text(
        json.dumps({'artifacts': records, 'google_sdk_installed': False}, indent=2,
                   ensure_ascii=False) + '\n', encoding='utf-8')
    emit(stage='complete', artifacts=len(records), destination=str(DESTINATION))


if __name__ == '__main__':
    try:
        main()
    except Exception as error:
        emit(stage='failed', error_type=type(error).__name__, error=str(error),
             download_retried=False)
        sys.exit(1)
