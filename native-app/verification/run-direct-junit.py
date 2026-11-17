"""Run the unchanged native JUnit classes in separate bounded cloud JVMs.

First run the Gradle writeVerificationClasspath task. This runner uses that
exact compiled classpath and the same Robolectric properties, without keeping
a Gradle daemon resident during tests. It never builds or installs an APK.
"""
from datetime import datetime, timezone
from pathlib import Path
import argparse
import hashlib
import json
import re
import subprocess

VERIFY = Path(__file__).resolve().parent
PROJECT = VERIFY / "jvm-tests"
ROOT = VERIFY.parents[1]


def hashes():
    files = list((ROOT / "native-app/android/app/src").rglob("*"))
    files += list(PROJECT.glob("*.gradle"))
    files += list((PROJECT / "src").rglob("*"))
    files += [ROOT / "native-app/android/app/build.gradle"]
    return {str(p.relative_to(ROOT)): hashlib.sha256(p.read_bytes()).hexdigest()
            for p in sorted(set(files)) if p.is_file()}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--java-home", type=Path, required=True)
    parser.add_argument("--group", default="all")
    parser.add_argument("--class-name", action="append")
    parser.add_argument("--name", required=True)
    parser.add_argument("--heap-mib", type=int, default=384)
    parser.add_argument("--metaspace-mib", type=int, default=192)
    parser.add_argument("--tier1", action="store_true", help="Use bounded C1 compilation for archived JDK framework stability, without an environment banner")
    args = parser.parse_args()
    if not 128 <= args.heap_mib <= 1024 or not 128 <= args.metaspace_mib <= 512:
        raise SystemExit("Invalid bounded JVM memory budget")
    if not re.fullmatch(r"[a-zA-Z0-9_-]+", args.name):
        raise SystemExit("Invalid result name")
    java = args.java_home.resolve() / "bin/java"
    classpath = (PROJECT / "build/verification-classpath.txt").read_text().strip()
    plan = json.loads((PROJECT / "build/verification-test-plan.json").read_text())
    if args.class_name:
        classes = args.class_name
    elif args.group == "all":
        classes = sorted(set(c for group in plan.values() for c in group))
    else:
        classes = plan[args.group]
    allowed = set(c for group in plan.values() for c in group)
    if any(c not in allowed for c in classes):
        raise SystemExit("Class must be in the preserved verification plan")
    result_dir = VERIFY / "results" / args.name
    result_dir.mkdir(parents=True, exist_ok=True)
    properties = {"file.encoding": "UTF-8", "review.contract": str(VERIFY / "modules-read-contracts.synthetic.json"),
                  "user.home": str(PROJECT / "build/isolated-home"),
                  "java.io.tmpdir": str(PROJECT / "build/isolated-tmp"),
                  "robolectric.offline": "true", "robolectric.dependency.dir": str(VERIFY / "robolectric-deps")}
    for key in ("user.home", "java.io.tmpdir"):
        Path(properties[key]).mkdir(parents=True, exist_ok=True)
    opens = ["java.base/java.lang", "java.base/java.util", "java.base/java.io", "java.base/java.net",
             "java.base/java.security", "java.base/java.text", "java.base/jdk.internal.access",
             "java.desktop/java.awt.font", "jdk.compiler/com.sun.tools.javac.api"]
    base = [str(java), f"-Xmx{args.heap_mib}m", f"-XX:MaxMetaspaceSize={args.metaspace_mib}m", "-XX:ActiveProcessorCount=2", "-XX:+UseSerialGC",
            *(["-XX:TieredStopAtLevel=1"] if args.tier1 else []),
            *["--add-opens=" + x + "=ALL-UNNAMED" for x in opens],
            *["-D" + k + "=" + v for k, v in properties.items()], "-cp", classpath, "org.junit.runner.JUnitCore"]
    before = hashes()
    compiled_sources = json.loads((PROJECT / "build/verification-source-sha256.json").read_text())
    if before != compiled_sources:
        raise SystemExit("Sources changed since compilation. Re-run writeVerificationClasspath before JUnit.")
    receipt = {"started_utc": datetime.now(timezone.utc).isoformat(), "finished_utc": None,
               "mode": "one JVM per unchanged JUnit class", "source_sha256": before,
               "jvm_heap_mib": args.heap_mib, "jvm_metaspace_mib": args.metaspace_mib,
               "jvm_compilation": "C1 tier 1" if args.tier1 else "JDK default tiered",
               "suites": [], "production_data_used": False, "device_installation_performed": False,
               "java_version": subprocess.run([str(java), "-version"], stdout=subprocess.PIPE,
                                               stderr=subprocess.STDOUT, text=True, check=True).stdout.strip()}
    def save():
        (result_dir / "result.json").write_text(json.dumps(receipt, ensure_ascii=False, indent=2) + "\n")
    save()
    for name in classes:
        output = result_dir / (name + ".log")
        timeout = False
        with output.open("w", encoding="utf-8") as log:
            try:
                code = subprocess.run(base + [name], cwd=PROJECT, stdout=log, stderr=subprocess.STDOUT, timeout=300).returncode
            except subprocess.TimeoutExpired:
                timeout, code = True, 124
        text = output.read_text(encoding="utf-8", errors="replace")
        passed = re.search(r"^OK \((\d+) tests?\)\s*$", text, re.M)
        failed = re.search(r"^Tests run: (\d+),\s+Failures: (\d+)", text, re.M)
        suite = {"class": name, "exit_code": code, "timed_out": timeout,
                 "tests": int(passed.group(1)) if passed else int(failed.group(1)) if failed else 0,
                 "failures": int(failed.group(2)) if failed else 0,
                 "complete_pass": code == 0 and passed is not None, "log": output.name}
        receipt["suites"].append(suite)
        save()
        print(json.dumps(suite), flush=True)
    receipt.update(finished_utc=datetime.now(timezone.utc).isoformat(),
                   source_inputs_stable_during_run=before == hashes(),
                   tests=sum(s["tests"] for s in receipt["suites"]),
                   failures=sum(s["failures"] for s in receipt["suites"]))
    receipt["complete_pass"] = receipt["source_inputs_stable_during_run"] and all(s["complete_pass"] for s in receipt["suites"])
    save()
    print(json.dumps({k: v for k, v in receipt.items() if k not in ("source_sha256", "suites")}), flush=True)
    raise SystemExit(0 if receipt["complete_pass"] else 1)


if __name__ == "__main__":
    main()
