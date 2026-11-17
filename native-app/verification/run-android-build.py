"""Build the workspace Android project and record its exact source inputs.

Never signs or installs an APK. Process-local tools, cache, Android user home
and temporary directory stay in the workspace. The receipt contains project
hashes and public tool metadata, never environment or signing settings.
"""
from datetime import datetime, timezone
from pathlib import Path
import argparse
import hashlib
import json
import os
import subprocess
import sys
import zipfile

VERIFICATION = Path(__file__).resolve().parent
WORKSPACE = VERIFICATION.parents[1]
TOOLS = WORKSPACE / "tools-portable"
PROJECT = WORKSPACE / "native-app/android"
JDK = TOOLS / "jdk/jdk-17.0.20.1+1"
SDK = TOOLS / "android-sdk"
GRADLE = TOOLS / "gradle/gradle-8.9/bin/gradle.bat"
RECEIPT = VERIFICATION / "android-build-result.json"


def utc_now():
    return datetime.now(timezone.utc).isoformat()


def sha256(path):
    digest = hashlib.sha256()
    with path.open("rb") as source:
        for chunk in iter(lambda: source.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def source_hashes():
    paths = list((PROJECT / "app/src/main").rglob("*"))
    paths += [PROJECT / name for name in (
        "app/build.gradle", "app/build.gradle.kts", "build.gradle",
        "build.gradle.kts", "settings.gradle", "settings.gradle.kts",
        "gradle.properties", "gradle/wrapper/gradle-wrapper.properties",
    )]
    return {item.relative_to(PROJECT).as_posix(): sha256(item)
            for item in sorted(set(paths)) if item.is_file()}


def properties(path):
    result = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        if line and not line.startswith("#") and "=" in line:
            key, value = line.split("=", 1)
            result[key.strip()] = value.strip()
    return result


def save(receipt):
    RECEIPT.write_text(json.dumps(receipt, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")


def sdk_package_versions():
    packages = (("cmdline-tools;13.0", "cmdline-tools/13.0"),
                ("platforms;android-35", "platforms/android-35"),
                ("build-tools;35.0.0", "build-tools/35.0.0"),
                ("platform-tools", "platform-tools"))
    return {name: properties(SDK / folder / "source.properties")
            for name, folder in packages if (SDK / folder / "source.properties").is_file()}


def main():
    for stream in (sys.stdout, sys.stderr):
        if hasattr(stream, "reconfigure"):
            stream.reconfigure(encoding="utf-8", errors="replace")
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--task", choices=("assembleRelease", "lintRelease", "tasks"), default="assembleRelease")
    parser.add_argument("--offline", action="store_true")
    args = parser.parse_args()
    before = source_hashes()
    receipt = {"started_utc": utc_now(), "finished_utc": None,
               "task": ":app:" + args.task, "offline": args.offline,
               "project": str(PROJECT), "exit_code": None,
               "source_inputs_before_sha256": before,
               "source_inputs_after_sha256": None,
               "source_inputs_stable_during_build": False,
               "signing_performed": False, "device_installation_performed": False}
    save(receipt)
    code = 1
    try:
        required = [JDK / "bin/javac.exe", JDK / "bin/java.exe", GRADLE,
                    SDK / "platforms/android-35/android.jar",
                    SDK / "build-tools/35.0.0/aapt2.exe", SDK / "licenses/android-sdk-license"]
        for item in required:
            if not item.is_file():
                raise FileNotFoundError("Required portable build input missing: " + str(item))
        cache = TOOLS / "android-build-cache"
        process_home, process_temp = cache / "home", cache / "tmp"
        android_home = TOOLS / "android-user-home/.android"
        for directory in (cache, process_home, process_temp, android_home):
            directory.mkdir(parents=True, exist_ok=True)
        env = os.environ.copy()
        env.update({"JAVA_HOME": str(JDK), "GRADLE_USER_HOME": str(cache),
                    "GRADLE_OPTS": f'-Duser.home="{process_home}" -Djava.io.tmpdir="{process_temp}"',
                    "ANDROID_HOME": str(SDK), "ANDROID_SDK_ROOT": str(SDK),
                    "ANDROID_USER_HOME": str(android_home), "TEMP": str(process_temp), "TMP": str(process_temp)})
        versions = {}
        for name, command in (("java", [str(JDK / "bin/java.exe"), "-version"]),
                              ("javac", [str(JDK / "bin/javac.exe"), "-version"]),
                              ("gradle", [str(GRADLE), "--version"])):
            result = subprocess.run(command, env=env, cwd=PROJECT, stdout=subprocess.PIPE,
                                    stderr=subprocess.STDOUT, text=True, encoding="utf-8", errors="replace")
            versions[name] = {"exit_code": result.returncode, "output": result.stdout.strip()}
            if result.returncode:
                raise RuntimeError(name + " version check failed")
        receipt["tool_versions"] = versions
        receipt["sdk_packages"] = sdk_package_versions()
        receipt["sdk_license_acceptance_sha256"] = sha256(SDK / "licenses/android-sdk-license")
        jvm_options = f'-Xmx1536m -Duser.home="{process_home}" -Djava.io.tmpdir="{process_temp}" -Dfile.encoding=UTF-8'
        command = [str(GRADLE), "--no-daemon", "--console=plain", "--max-workers=2",
                   "--project-dir", str(PROJECT), "--gradle-user-home", str(cache),
                   "-Dorg.gradle.internal.http.connectionTimeout=30000",
                   "-Dorg.gradle.internal.http.socketTimeout=60000",
                   "-Dorg.gradle.jvmargs=" + jvm_options, ":app:" + args.task]
        if args.offline:
            command.append("--offline")
        log_path = VERIFICATION / "android-build-output.txt"
        receipt["build_log"] = str(log_path)
        save(receipt)
        with log_path.open("w", encoding="utf-8") as log:
            process = subprocess.Popen(command, env=env, cwd=PROJECT, stdout=subprocess.PIPE,
                                       stderr=subprocess.STDOUT, text=True, encoding="utf-8", errors="replace")
            for line in process.stdout:
                log.write(line)
                log.flush()
                print(line, end="", flush=True)
            code = process.wait()
        receipt["exit_code"] = code
        apk = PROJECT / "app/build/outputs/apk/release/app-release-unsigned.apk"
        if args.task == "assembleRelease" and code == 0:
            if not apk.is_file():
                raise FileNotFoundError("Gradle succeeded without the expected unsigned APK")
            with zipfile.ZipFile(apk) as archive:
                bad_entry = archive.testzip()
                if bad_entry:
                    raise RuntimeError("APK ZIP CRC failed for: " + bad_entry)
                entries = archive.namelist()
            receipt["unsigned_apk"] = {"path": str(apk), "bytes": apk.stat().st_size,
                                       "sha256": sha256(apk), "zip_crc_valid": True,
                                       "contains_manifest": "AndroidManifest.xml" in entries,
                                       "dex_entries": [name for name in entries if name.endswith(".dex")]}
    except Exception as error:
        code = 1
        receipt["exit_code"] = code
        receipt["error"] = type(error).__name__ + ": " + str(error)
        print(receipt["error"], file=sys.stderr)
    finally:
        receipt["sdk_packages"] = sdk_package_versions()
        after = source_hashes()
        receipt["source_inputs_after_sha256"] = after
        receipt["source_inputs_stable_during_build"] = before == after
        receipt["finished_utc"] = utc_now()
        save(receipt)
    print("Build receipt: " + str(RECEIPT))
    return code if before == after else 2


if __name__ == "__main__":
    sys.exit(main())
