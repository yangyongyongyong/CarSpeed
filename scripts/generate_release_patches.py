#!/usr/bin/env python3
"""
Fetch up to 3 recent prior GitHub Releases, generate CSPATCH1 incremental
patches against both universal and arm64 APKs, and emit update.json.
"""

import hashlib
import json
import os
import subprocess
import sys
import urllib.request
from pathlib import Path

from make_apk_patch import build_patch


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        while chunk := f.read(65536):
            h.update(chunk)
    return h.hexdigest()


def download(url: str, dest: Path) -> None:
    req = urllib.request.Request(url, headers={"User-Agent": "CarSpeed-Release-CI"})
    with urllib.request.urlopen(req, timeout=120) as resp, open(dest, "wb") as out:
        while chunk := resp.read(65536):
            out.write(chunk)


def main() -> int:
    if len(sys.argv) != 7:
        print(
            f"Usage: {sys.argv[0]} <repo> <release_tag> <version_name> <version_code> <out_dir> <work_dir>",
            file=sys.stderr,
        )
        return 2

    repo, release_tag, version_name, version_code_str, out_dir_s, work_dir_s = sys.argv[1:]
    version_code = int(version_code_str)
    out_dir = Path(out_dir_s)
    work_dir = Path(work_dir_s)
    work_dir.mkdir(parents=True, exist_ok=True)

    univ_apk = out_dir / f"CarSpeed-v{version_name}-{version_code}.apk"
    arm64_apk = out_dir / f"CarSpeed-v{version_name}-{version_code}-arm64.apk"

    univ_sha = sha256_file(univ_apk)
    arm64_sha = sha256_file(arm64_apk)
    base_url = f"https://github.com/{repo}/releases/download/{release_tag}"

    patches = []
    # Query recent releases via gh api (public or GH_TOKEN)
    try:
        raw = subprocess.check_output(
            ["gh", "api", f"repos/{repo}/releases?per_page=8"],
            text=True,
        )
        releases = json.loads(raw)
    except Exception as exc:
        print(f"Skipping incremental patch generation (gh api failed: {exc})", file=sys.stderr)
        releases = []

    prior_count = 0
    for rel in releases:
        if rel.get("draft") or rel.get("prerelease"):
            continue
        tag = rel.get("tag_name", "")
        if not tag or tag == release_tag:
            continue
        assets = rel.get("assets") or []
        old_targets = []
        for asset in assets:
            name = asset.get("name", "")
            url = asset.get("browser_download_url", "")
            if not name.endswith(".apk") or not url:
                continue
            arch = "arm64" if name.endswith("-arm64.apk") else "univ"
            # Parse versionCode from CarSpeed-vX.Y.Z-CODE(-arm64)?.apk
            stem = name[:-4]
            if stem.endswith("-arm64"):
                stem = stem[:-6]
            parts = stem.rsplit("-", 1)
            if len(parts) != 2 or not parts[1].isdigit():
                continue
            from_code = int(parts[1])
            if from_code >= version_code:
                continue
            old_targets.append((arch, from_code, name, url))

        if not old_targets:
            continue
        prior_count += 1
        if prior_count > 3:
            break

        for from_arch, from_code, old_name, old_url in old_targets:
            old_file = work_dir / old_name
            try:
                print(f"Downloading prior asset {old_name} ...")
                download(old_url, old_file)
                old_sha = sha256_file(old_file)
            except Exception as exc:
                print(f"Failed downloading {old_name}: {exc}", file=sys.stderr)
                continue

            targets_to_patch = [("arm64", arm64_apk)]
            if from_arch == "univ":
                targets_to_patch.append(("universal", univ_apk))

            for target_name, new_apk in targets_to_patch:
                patch_name = f"CarSpeed-patch-{from_code}-{from_arch}-to-{version_code}-{target_name}.cpatch"
                patch_path = out_dir / patch_name
                copied, patch_size = build_patch(old_file, new_apk, patch_path)
                new_size = new_apk.stat().st_size
                # Only publish patch if it saves significant bandwidth (< 65% of target APK)
                if patch_size >= new_size * 0.65:
                    print(f"Skipping {patch_name}: patch_size={patch_size} too large vs {new_size}")
                    patch_path.unlink(missing_ok=True)
                    continue
                patch_sha = sha256_file(patch_path)
                print(
                    f"Generated {patch_name}: {patch_size/1024/1024:.2f} MB "
                    f"(reused {copied*100.0/new_size:.1f}%)"
                )
                patches.append(
                    {
                        "fromVersionCode": from_code,
                        "fromSha256": f"sha256:{old_sha}",
                        "target": target_name,
                        "patchName": patch_name,
                        "patchUrl": f"{base_url}/{patch_name}",
                        "patchSha256": f"sha256:{patch_sha}",
                        "patchSize": patch_size,
                    }
                )

            old_file.unlink(missing_ok=True)

    manifest = {
        "versionName": version_name,
        "versionCode": version_code,
        "apkName": univ_apk.name,
        "apkUrl": f"{base_url}/{univ_apk.name}",
        "sha256": f"sha256:{univ_sha}",
        "size": univ_apk.stat().st_size,
        "arm64": {
            "apkName": arm64_apk.name,
            "apkUrl": f"{base_url}/{arm64_apk.name}",
            "sha256": f"sha256:{arm64_sha}",
            "size": arm64_apk.stat().st_size,
        },
        "patches": patches,
    }
    (out_dir / "update.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    print(f"Wrote update.json with {len(patches)} incremental patches.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
