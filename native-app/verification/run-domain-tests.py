"""Compile and run real pure-Java domain tests without an Android SDK.

The only source inputs are the actual application classes and existing tests.
All compilation output remains in verification/domain-results.
"""
from pathlib import Path
import argparse
from datetime import datetime, timezone
import hashlib
import json
import os
import shutil
import subprocess
import sys

WORKSPACE = Path(__file__).resolve().parents[2]
TOOLS = WORKSPACE / "tools-portable"
JDK = TOOLS / "jdk" / "jdk-17.0.20.1+1"


def main():
    for stream in (sys.stdout, sys.stderr):
        if hasattr(stream, "reconfigure"):
            stream.reconfigure(encoding="utf-8", errors="replace")
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--android-root", type=Path, default=Path(__file__).resolve().parents[1] / "android")
    parser.add_argument("--output-name", default="domain-results")
    parser.add_argument("--review-metrics-only", action="store_true", help="Run the pure browser-metrics port against the synthetic handler/browser Golden")
    parser.add_argument("--preview3-all", action="store_true", help="Run core plus label, template and month-history domains")
    parser.add_argument("--preview4-all", action="store_true", help="Run the preview3 domains plus read-only todo month aggregation")
    parser.add_argument("--java-home", type=Path, help="Use this JDK, otherwise JAVA_HOME, the preserved portable JDK, or PATH")
    parser.add_argument("--dependencies-dir", type=Path, default=TOOLS / "domain-deps", help="Directory containing the pinned JUnit, Hamcrest and JSON JARs")
    options = parser.parse_args()
    java_home = options.java_home or (Path(os.environ["JAVA_HOME"]) if os.environ.get("JAVA_HOME") else None)
    if java_home is None and JDK.is_dir():
        java_home = JDK
    suffix = ".exe" if os.name == "nt" else ""
    javac = str(java_home / "bin" / ("javac" + suffix)) if java_home else shutil.which("javac")
    java = str(java_home / "bin" / ("java" + suffix)) if java_home else shutil.which("java")
    if not javac or not java:
        raise SystemExit("A JDK is required; set --java-home or JAVA_HOME")
    if not options.output_name.replace("-", "").replace("_", "").isalnum():
        raise SystemExit("Output name must be a simple folder name")
    output = Path(__file__).resolve().parent / options.output_name
    classes = output / "classes"
    classes.mkdir(parents=True, exist_ok=True)
    packages = Path("xyz/haoduoyu/personal")
    source = options.android_root / "app/src/main/java" / packages
    test = options.android_root / "app/src/test/java" / packages
    app_names = ["UrlPolicy.java", "offline/ApiClient.java", "offline/JsonUtil.java", "offline/NoteLabelsProtocol.java", "offline/LocalRepository.java", "offline/SyncEngine.java", "offline/LocalDraftExport.java", "offline/DraftExportFile.java"]
    test_names = ["UrlPolicyTest.java", "offline/LocalRepositoryTest.java", "offline/SyncEngineTest.java",
                  "offline/LocalDraftExportTest.java", "offline/DraftExportFileTest.java", "offline/NativeCoreRepositoryTest.java", "offline/FutureCoreTest.java", "offline/NoteLabelsCoreTest.java", "offline/NoteLabelsProtocolTest.java"]
    if options.preview3_all or options.preview4_all:
        app_names += ["offline/LabelRepository.java", "offline/LabelSyncEngine.java", "offline/TodoFeatures.java", "modules/ModuleApi.java", "modules/ModuleData.java", "modules/NotesHistoryReader.java"]
        test_names += ["offline/LabelRepositoryTest.java", "offline/LabelSyncEngineTest.java", "offline/TodoFeaturesTest.java", "modules/NotesHistoryReaderTest.java"]
    if options.preview4_all:
        app_names += ["modules/TodoMonthReader.java"]
        test_names += ["modules/TodoMonthReaderTest.java"]
    if options.review_metrics_only:
        app_names = ["modules/ReviewMetrics.java"]
        test_names = ["modules/ReviewMetricsTest.java"]
    inputs = [source / name for name in app_names] + [test / name for name in test_names]
    jars = [options.dependencies_dir / name for name in ["junit-4.13.2.jar", "hamcrest-core-1.3.jar", "json-20240303.jar"]]
    for item in [Path(javac), Path(java), *jars, *inputs]:
        if not item.is_file():
            raise SystemExit(f"Required input is missing: {item}")
    fixtures = list((options.android_root / "app/src/test/resources").glob("*.json"))
    review_contract = Path(__file__).resolve().parent / "modules-read-contracts.synthetic.json"
    if options.review_metrics_only:
        fixtures = [review_contract]
    tracked_inputs = inputs + jars + fixtures
    before = {str(item): hashlib.sha256(item.read_bytes()).hexdigest() for item in tracked_inputs}
    classpath = os.pathsep.join(map(str, jars))
    compile_command = [javac, "-encoding", "UTF-8", "--release", "8", "-cp", classpath, "-d", str(classes), *map(str, inputs)]
    subprocess.run(compile_command, check=True)
    resources = options.android_root / "app/src/test/resources"
    runtime_cp = os.pathsep.join([str(classes), str(resources), classpath])
    test_classes = ["xyz.haoduoyu.personal." + name[:-5].replace("/", ".") for name in test_names]
    command = [java, "-Dfile.encoding=UTF-8", f"-Dreview.contract={review_contract}", "-cp", runtime_cp, "org.junit.runner.JUnitCore", *test_classes]
    result = subprocess.run(command, text=True, encoding="utf-8", errors="replace", stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    (output / "test-output.txt").write_text(result.stdout, encoding="utf-8")
    after = {str(item): hashlib.sha256(item.read_bytes()).hexdigest() for item in tracked_inputs}
    stable = before == after
    (output / "run.json").write_text(json.dumps({
        "finished_utc": datetime.now(timezone.utc).isoformat(), "android_root": str(options.android_root.resolve()),
        "jdk_home": str(java_home) if java_home else None,
        "java_executable": java,
        "java_version": subprocess.run([java, "-version"], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, check=True).stdout.strip(),
        "test_classes": test_classes, "exit_code": result.returncode,
        "source_inputs_stable_during_run": stable, "input_sha256": before,
        "uses_android_sdk": False, "production_network_or_data_used": False,
    }, indent=2) + "\n", encoding="utf-8")
    print(result.stdout, end="")
    if not stable:
        print("Source inputs changed during the test run; rerun after edits settle.", file=sys.stderr)
    sys.exit(result.returncode if stable else 2)


if __name__ == "__main__":
    main()
