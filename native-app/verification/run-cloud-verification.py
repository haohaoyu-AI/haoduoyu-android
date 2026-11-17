"""Run the preserved native JVM checks on Linux, with isolated tools and receipts.

Does not install tools, sign APKs, install a phone, or contact production.
Dependencies are the project's pinned public Maven packages. App tests use
their synthetic transports and verified local Robolectric frameworks.
"""
from datetime import datetime, timezone
from pathlib import Path
import argparse
import hashlib
import json
import os
import subprocess
import time
import urllib.parse
import xml.etree.ElementTree as ET

VERIFY = Path(__file__).resolve().parent
ROOT = VERIFY.parents[1]


def hashes():
    paths = list((ROOT / "native-app/android/app/src").rglob("*"))
    paths += list((VERIFY / "jvm-tests").glob("*.gradle"))
    paths += [ROOT / "native-app/android/app/build.gradle"]
    return {str(p.relative_to(ROOT)): hashlib.sha256(p.read_bytes()).hexdigest()
            for p in sorted(set(paths)) if p.is_file()}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--java-home", type=Path, required=True)
    parser.add_argument("--gradle-home", type=Path, required=True)
    parser.add_argument("--cache", type=Path, required=True)
    parser.add_argument("--name", required=True)
    parser.add_argument("--task", choices=["test", "domainRegressionTest", "nativeRegression", "nativeUiTest", "moduleTest", "preview3NativeTest"], required=True)
    parser.add_argument("--tests")
    parser.add_argument("--offline", action="store_true")
    parser.add_argument("--test-heap", default="640m")
    args = parser.parse_args()
    if not args.name.replace("-", "").replace("_", "").isalnum():
        raise SystemExit("Use a simple receipt name")
    java_home, gradle_home, cache = [p.resolve() for p in (args.java_home, args.gradle_home, args.cache)]
    if not (java_home / "bin/javac").is_file() or not (gradle_home / "bin/gradle").is_file():
        raise SystemExit("Verified JDK and Gradle installations are required")
    result_dir = VERIFY / "results" / args.name
    result_dir.mkdir(parents=True, exist_ok=True)
    env = os.environ.copy()
    env.update(JAVA_HOME=str(java_home), GRADLE_USER_HOME=str(cache))
    env["PATH"] = str(java_home / "bin") + os.pathsep + env["PATH"]
    properties = []
    trust_store = Path("/etc/ssl/certs/java/cacerts")
    if trust_store.is_file():
        properties.append("-Djavax.net.ssl.trustStore=" + str(trust_store))
    proxy = urllib.parse.urlsplit(env.get("HTTPS_PROXY", env.get("https_proxy", "")))
    if proxy.hostname:
        if proxy.username or proxy.password:
            raise SystemExit("Authenticated proxy requires an approved secure configuration")
        for protocol in ("http", "https"):
            properties += [f"-D{protocol}.proxyHost={proxy.hostname}", f"-D{protocol}.proxyPort={proxy.port or 80}"]
    project = VERIFY / "jvm-tests"
    command = ["bash", str(gradle_home / "bin/gradle"), "--no-daemon", "--console=plain",
               "--max-workers=1", "--no-watch-fs", "--rerun-tasks", "-p", str(project),
               "-Dorg.gradle.jvmargs=-Xms64m -Xmx256m -XX:MaxMetaspaceSize=256m -XX:ActiveProcessorCount=2",
               "-PverificationMaxHeap=" + args.test_heap, *properties, args.task]
    if args.tests:
        command += ["--tests", args.tests]
    if args.offline:
        command.append("--offline")
    started = time.time()
    before = hashes()
    timed_out = False
    with (result_dir / "output.txt").open("w", encoding="utf-8") as log:
        try:
            result = subprocess.run(command, env=env, stdout=log, stderr=subprocess.STDOUT, timeout=1200)
            code = result.returncode
        except subprocess.TimeoutExpired:
            timed_out, code = True, 124
    after = hashes()
    suites = []
    for p in (project / "build/test-results").glob("*/TEST-*.xml"):
        if p.stat().st_mtime < started - 2:
            continue
        suite = ET.parse(p).getroot()
        suites.append({"task": p.parent.name, **{k: suite.attrib.get(k) for k in ("name", "tests", "failures", "errors", "skipped")}})
        (result_dir / (p.parent.name + "-" + p.name)).write_bytes(p.read_bytes())
    receipt = {"started_utc": datetime.fromtimestamp(started, timezone.utc).isoformat(),
               "finished_utc": datetime.now(timezone.utc).isoformat(), "exit_code": code,
               "timed_out": timed_out, "task": args.task, "tests_filter": args.tests,
               "source_inputs_stable_during_run": before == after, "source_sha256": before,
               "source_after_sha256": after, "suites": suites,
               "tests": sum(int(s["tests"] or 0) for s in suites),
               "failures": sum(int(s["failures"] or 0) + int(s["errors"] or 0) for s in suites),
               "skipped": sum(int(s["skipped"] or 0) for s in suites),
               "production_data_used": False, "device_installation_performed": False,
               "java_version": subprocess.run([str(java_home / "bin/java"), "-version"], stdout=subprocess.PIPE,
                                               stderr=subprocess.STDOUT, text=True, check=True).stdout.strip()}
    (result_dir / "result.json").write_text(json.dumps(receipt, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({k: v for k, v in receipt.items() if k not in ("source_sha256", "source_after_sha256", "suites")}, ensure_ascii=False))
    raise SystemExit(code if before == after else 2)


if __name__ == "__main__":
    main()
