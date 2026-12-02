"""Run the PWA 209 comparison in GitHub Actions. Usage: python3 tools/pwa-audit/run.py SHA [output-directory]"""
import argparse
import hashlib
import json
import re
import secrets
import subprocess
import tempfile
import time
from pathlib import Path

REPO = "haohaoyu-AI/haoduoyu-android"
ROOT = Path(__file__).resolve().parents[2]


def run(*args, cwd=ROOT):
    return subprocess.check_output(args, cwd=cwd, text=True).strip()


def api(path):
    return json.loads(run("gh", "api", f"repos/{REPO}/" + path))


def matching_runs(sha):
    path = "actions/workflows/android-ci.yml/runs"
    exact = api(f"{path}?head_sha={sha}")["workflow_runs"]
    if exact:
        return exact
    # Newly created runs can appear in the workflow feed before the SHA filter is indexed.
    return [item for item in api(path + "?per_page=100")["workflow_runs"] if item["head_sha"] == sha]


def candidate_artifact(sha):
    for _ in range(180):
        runs = matching_runs(sha)
        for item in runs:
            for artifact in api(f"actions/runs/{item['id']}/artifacts")["artifacts"]:
                if artifact["name"] == "cloud-preview" and not artifact["expired"]:
                    return item["id"]
        if runs and all(item["status"] == "completed" for item in runs):
            break
        time.sleep(10)
    raise SystemExit("找不到这个提交的有效 cloud-preview。请先在产品分支运行 Android CI。")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("sha")
    parser.add_argument("output", nargs="?", type=Path)
    parser.add_argument("--artifact-id", type=int)
    parser.add_argument("--sha256")
    args = parser.parse_args()
    if not re.fullmatch(r"[0-9a-fA-F]{7,40}", args.sha):
        parser.error("请输入 7 到 40 位十六进制 Git SHA")
    sha = api(f"commits/{args.sha}")["sha"]
    branch = f"codex/pwa-audit-run-{sha[:7]}-{secrets.token_hex(3)}"
    output = (args.output or Path(branch.split("/")[-1])).resolve()
    if output.exists() and any(output.iterdir()):
        parser.error("输出目录必须为空，以免混入上一版的图")
    if args.artifact_id:
        artifact = api(f"actions/artifacts/{args.artifact_id}")
        if artifact["name"] != "cloud-preview" or artifact["workflow_run"]["head_sha"] != sha or artifact["expired"]:
            raise SystemExit("指定产物与候选不匹配")
        source_run = artifact["workflow_run"]["id"]
    else:
        source_run = candidate_artifact(sha)
    with tempfile.TemporaryDirectory() as tmp:
        work = Path(tmp) / "audit"
        run("git", "clone", "--quiet", "--no-checkout", "--shared", str(ROOT), str(work))
        for key in ["user.name", "user.email"]:
            run("git", "config", key, run("git", "config", key), cwd=work)
        run("git", "remote", "set-url", "origin", run("git", "remote", "get-url", "origin"), cwd=work)
        run("git", "fetch", "--quiet", "origin", sha, cwd=work)
        run("git", "switch", "--quiet", "-c", branch, sha, cwd=work)
        for name in [".github/workflows/android-ci.yml", ".github/scripts/pwa_parity.py",
                     ".github/scripts/pwa_region_differences.py"]:
            (work / name).write_bytes((ROOT / name).read_bytes())
        apk_dir = Path(tmp) / "apk"
        run("gh", "run", "download", str(source_run), "-R", REPO, "-n", "cloud-preview", "-D", str(apk_dir))
        digest = hashlib.sha256((apk_dir / "app-cloudPreview.apk").read_bytes()).hexdigest()
        if args.sha256 and digest != args.sha256.lower():
            raise SystemExit("下载的 APK 与交接散列不符")
        # The product comparison job records the bytes it installed. Verify these
        # before scheduling any emulator installation on the independent runner.
        evidence = Path(tmp) / "product-evidence"
        subprocess.run(["gh", "run", "watch", str(source_run), "-R", REPO, "--interval", "30"])
        run("gh", "run", "download", str(source_run), "-R", REPO, "-n", "pwa-apk-parity", "-D", str(evidence))
        recorded = json.loads((evidence / "report.json").read_text()).get("apk_sha256")
        if digest != recorded:
            raise SystemExit(f"APK SHA-256 与产品取证报告不一致：{digest} / {recorded}")
        pin = {"commit": sha, "run": source_run, "sha256": digest}
        (work / ".github/pwa-parity/candidate.json").write_text(json.dumps(pin, indent=2) + "\n")
        run("git", "add", ".github", cwd=work)
        run("git", "commit", "--quiet", "--allow-empty", "-m", f"test: 独立复核 {sha[:7]} 的原始 APK", cwd=work)
        ref = run("git", "rev-parse", "HEAD", cwd=work)
        run("git", "push", "origin", f"HEAD:refs/heads/{branch}", cwd=work)
    for _ in range(60):
        runs = matching_runs(ref)
        if runs:
            break
        time.sleep(5)
    if not runs:
        raise SystemExit("未找到审查分支的 CI：" + branch)
    job = runs[0]
    print(job["html_url"], flush=True)
    status = subprocess.call(["gh", "run", "watch", str(job["id"]), "-R", REPO, "--interval", "30", "--exit-status"])
    run("gh", "run", "download", str(job["id"]), "-R", REPO, "-n", "pwa-apk-parity", "-D", str(output))
    (output / "candidate.json").write_text(json.dumps({**pin, "audit": job["html_url"]}, indent=2) + "\n")
    print(output, flush=True)
    raise SystemExit(status)


if __name__ == "__main__":
    main()
