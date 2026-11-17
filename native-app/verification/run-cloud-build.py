"""Build and lint an unsigned Android candidate with an existing cloud SDK.

The supplied SDK must already be authorized. This script does not install SDK
tools, accept licenses, use signing credentials, install on a phone, or make
production requests. Gradle resolves the pinned public build dependencies.
"""
from datetime import datetime, timezone
from pathlib import Path
import argparse
import hashlib
import json
import os
import subprocess
import urllib.parse
import zipfile

VERIFY = Path(__file__).resolve().parent
PROJECT = VERIFY.parent / "android"


def hashes():
    paths = list((PROJECT / "app/src/main").rglob("*"))
    paths += [PROJECT / p for p in ("app/build.gradle", "build.gradle", "settings.gradle", "gradle.properties")]
    return {str(p.relative_to(PROJECT)): hashlib.sha256(p.read_bytes()).hexdigest()
            for p in sorted(set(paths)) if p.is_file()}


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--java-home", type=Path, required=True)
    p.add_argument("--gradle-home", type=Path, required=True)
    p.add_argument("--sdk", type=Path, required=True)
    p.add_argument("--cache", type=Path, required=True)
    p.add_argument("--name", default="cloud-unsigned-build")
    p.add_argument("--offline", action="store_true")
    p.add_argument("--mode", choices=("assemble", "lint"), default="assemble")
    p.add_argument("--heap-mib", type=int, default=384)
    p.add_argument("--metaspace-mib", type=int, default=192)
    args = p.parse_args()
    if not 128 <= args.heap_mib <= 1024 or not 128 <= args.metaspace_mib <= 512:
        raise SystemExit("Invalid bounded JVM memory budget")
    if not args.name.replace("-", "").replace("_", "").isalnum():
        raise SystemExit("Invalid receipt name")
    java_home, gradle_home, sdk, cache = [a.resolve() for a in (args.java_home, args.gradle_home, args.sdk, args.cache)]
    for f in (java_home / "bin/javac", gradle_home / "bin/gradle", sdk / "platforms/android-35/android.jar", sdk / "build-tools/35.0.0/aapt2"):
        if not f.is_file():
            raise SystemExit("Missing approved build input: " + str(f))
    result_dir = VERIFY / "results" / args.name
    result_dir.mkdir(parents=True, exist_ok=True)
    env = os.environ.copy()
    env.update(JAVA_HOME=str(java_home), GRADLE_USER_HOME=str(cache), ANDROID_HOME=str(sdk), ANDROID_SDK_ROOT=str(sdk),
               ANDROID_USER_HOME=str(cache / "android-user-home"))
    env["PATH"] = str(java_home / "bin") + os.pathsep + env["PATH"]
    Path(env["ANDROID_USER_HOME"]).mkdir(parents=True, exist_ok=True)
    options = []
    if Path("/etc/ssl/certs/java/cacerts").is_file():
        options.append("-Djavax.net.ssl.trustStore=/etc/ssl/certs/java/cacerts")
    proxy = urllib.parse.urlsplit(env.get("HTTPS_PROXY", env.get("https_proxy", "")))
    if proxy.hostname:
        if proxy.username or proxy.password:
            raise SystemExit("Authenticated proxy requires an approved secure configuration")
        for protocol in ("http", "https"):
            options += [f"-D{protocol}.proxyHost={proxy.hostname}", f"-D{protocol}.proxyPort={proxy.port or 80}"]
    command = ["bash", str(gradle_home / "bin/gradle"), "--no-daemon", "--console=plain", "--max-workers=1",
               "--no-watch-fs", "-p", str(PROJECT),
               f"-Dorg.gradle.jvmargs=-Xms64m -Xmx{args.heap_mib}m -XX:MaxMetaspaceSize={args.metaspace_mib}m -XX:ActiveProcessorCount=2 -XX:+UseSerialGC",
               "-Pandroid.experimental.runLintInProcess=true",
               *options, ":app:lintRelease" if args.mode == "lint" else ":app:assembleRelease"]
    if args.offline:
        command.append("--offline")
    before = hashes()
    receipt = {"started_utc": datetime.now(timezone.utc).isoformat(), "source_sha256": before,
               "signing_performed": False, "device_installation_performed": False, "production_data_used": False, "mode": args.mode,
               "lint_separate_run_required": args.mode == "assemble", "jvm_heap_mib": args.heap_mib, "jvm_metaspace_mib": args.metaspace_mib}
    def save():
        (result_dir / "result.json").write_text(json.dumps(receipt, ensure_ascii=False, indent=2) + "\n")
    save()
    with (result_dir / "output.txt").open("w", encoding="utf-8") as log:
        try:
            code = subprocess.run(command, env=env, stdout=log, stderr=subprocess.STDOUT, timeout=1200).returncode
        except subprocess.TimeoutExpired:
            code = 124
            receipt["timed_out"] = True
    receipt.update(exit_code=code, finished_utc=datetime.now(timezone.utc).isoformat(),
                   source_inputs_stable_during_build=before == hashes())
    apk = PROJECT / "app/build/outputs/apk/release/app-release-unsigned.apk"
    if code == 0 and args.mode == "assemble":
        if not apk.is_file():
            raise RuntimeError("Build succeeded but the expected unsigned APK is absent")
        with zipfile.ZipFile(apk) as z:
            if z.testzip() is not None:
                raise RuntimeError("APK ZIP integrity check failed")
            if "AndroidManifest.xml" not in z.namelist() or "classes.dex" not in z.namelist():
                raise RuntimeError("APK is missing its manifest or compiled bytecode")
        receipt["unsigned_apk"] = {"path": str(apk), "bytes": apk.stat().st_size,
                                   "sha256": hashlib.sha256(apk.read_bytes()).hexdigest(), "zip_crc_valid": True}
        badging = subprocess.run([str(sdk / "build-tools/35.0.0/aapt"), "dump", "badging", str(apk)],
                                 stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, check=True)
        receipt["apk_badging"] = badging.stdout
        aligned = subprocess.run([str(sdk / "build-tools/35.0.0/zipalign"), "-c", "4", str(apk)],
                                 stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
        receipt["zip_alignment_exit"] = aligned.returncode
        if aligned.returncode:
            code = aligned.returncode
    receipt["exit_code"] = code
    save()
    print(json.dumps({k: v for k, v in receipt.items() if k not in ("source_sha256", "apk_badging")}, ensure_ascii=False))
    raise SystemExit(code if receipt["source_inputs_stable_during_build"] else 2)


if __name__ == "__main__":
    main()
