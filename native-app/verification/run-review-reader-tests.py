"""Run the read-only review contract tests with isolated synthetic data and no Android SDK."""
from pathlib import Path
import hashlib
import json
import os
import subprocess
from datetime import datetime, timezone

root = Path(__file__).resolve().parents[2]
tools = root / "tools-portable"
jdk = tools / "jdk/jdk-17.0.20.1+1/bin"
output = root / "native-app/verification/review-reader-results"
classes = output / "classes"
classes.mkdir(parents=True, exist_ok=True)
source = root / "native-app/android/app/src/main/java/xyz/haoduoyu/personal"
test = root / "native-app/android/app/src/test/java/xyz/haoduoyu/personal"
inputs = [source / name for name in ["offline/ApiClient.java", "offline/JsonUtil.java", "modules/ModuleApi.java", "modules/ModuleData.java", "modules/ReviewReader.java"]]
inputs.append(test / "modules/ReviewReaderTest.java")
fixture = root / "native-app/verification/modules-read-contracts.synthetic.json"
jars = [tools / "domain-deps" / name for name in ["junit-4.13.2.jar", "hamcrest-core-1.3.jar", "json-20240303.jar"]]
tracked = inputs + jars + [fixture]
before = {str(p.relative_to(root)): hashlib.sha256(p.read_bytes()).hexdigest() for p in tracked}
cp = os.pathsep.join(map(str, jars))
compile_result = subprocess.run([str(jdk / "javac.exe"), "-encoding", "UTF-8", "--release", "8", "-cp", cp, "-d", str(classes), *map(str, inputs)], capture_output=True, text=True, encoding="utf-8")
result = compile_result
if compile_result.returncode == 0:
    result = subprocess.run([str(jdk / "java.exe"), "-Dfile.encoding=UTF-8", "-Dreview.contract=" + str(fixture), "-cp", str(classes) + os.pathsep + cp, "org.junit.runner.JUnitCore", "xyz.haoduoyu.personal.modules.ReviewReaderTest"], capture_output=True, text=True, encoding="utf-8")
text = result.stdout + result.stderr
(output / "test-output.txt").write_text(text, encoding="utf-8")
after = {str(p.relative_to(root)): hashlib.sha256(p.read_bytes()).hexdigest() for p in tracked}
(output / "run.json").write_text(json.dumps({"finished_utc": datetime.now(timezone.utc).isoformat(), "exit_code": result.returncode, "source_inputs_stable_during_run": before == after, "input_sha256": before, "production_network_or_data_used": False, "uses_android_sdk": False}, indent=2), encoding="utf-8")
print(text)
raise SystemExit(result.returncode if before == after else 2)
