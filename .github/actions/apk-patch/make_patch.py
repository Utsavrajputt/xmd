"""Makes patches from the last builds of an APK to the new one.

Each patch is a file <sha256 of the old APK>.kdp in its own artifact, kpatch.<name>.<first 16 of that sha>,
so the phone downloads only the one for the APK it already has.
KDP1 = "KDP1", new size (8), sha256 of the new APK (32), three lengths (4 each), then bsdiff's control,
diff and extra streams, recompressed with zlib because Android has no bzip2. Big-endian header.
"""
import bz2
import glob
import hashlib
import json
import os
import re
import shutil
import struct
import subprocess
import tempfile
import zipfile
import zlib

KEEP = 3  # patch from this many earlier builds


def offtin(b):
    """bsdiff's sign-magnitude little-endian int64."""
    v = int.from_bytes(b, "little")
    return -(v & ~(1 << 63)) if v >> 63 else v


def convert(bsdiff_patch, new_apk):
    """BSDIFF40 bytes -> KDP1 bytes."""
    if bsdiff_patch[:8] != b"BSDIFF40":
        raise ValueError("not a BSDIFF40 patch")
    ctrl_len, diff_len, new_size = (offtin(bsdiff_patch[i:i + 8]) for i in (8, 16, 24))
    a, b = 32 + ctrl_len, 32 + ctrl_len + diff_len
    streams = [zlib.compress(bz2.decompress(s), 9) for s in (bsdiff_patch[32:a], bsdiff_patch[a:b], bsdiff_patch[b:])]
    head = b"KDP1" + struct.pack(">q", new_size) + hashlib.sha256(new_apk).digest()
    head += struct.pack(">iii", *(len(s) for s in streams))
    return head + b"".join(streams)


def patch_artifact_name(name):
    """Must match ApkPatch.artifactName() in the app. No hyphens, so it is never listed as an APK."""
    return "kpatch." + name.replace("-", "_")


def gh(path):
    return subprocess.run(["gh", "api", path], check=True, capture_output=True).stdout


def read(path):
    with open(path, "rb") as f:
        return f.read()


def main():
    repo, name, out = os.environ["GITHUB_REPOSITORY"], os.environ["NAME"], os.environ["OUT"]
    shutil.rmtree(out, ignore_errors=True)  # an earlier patch step of this job
    path = os.environ["APK"]
    if os.path.isdir(path):
        path = os.path.join(path, "**", "*.apk")
    found = [f for f in glob.glob(path, recursive=True) if f.endswith(".apk")]
    if len(found) != 1:
        raise SystemExit(f"expected one APK, got {found}")
    new_apk = read(found[0])
    os.makedirs(out, exist_ok=True)

    base = re.sub(r"-[0-9a-f]{7,40}$", "", name)
    family = re.compile(re.escape(base) + r"(-[0-9a-f]{7,40})?$")
    listed = json.loads(gh(f"repos/{repo}/actions/artifacts?per_page=100"))["artifacts"]
    listed.sort(key=lambda a: a["created_at"], reverse=True)
    earlier, seen = [], {int(os.environ["GITHUB_RUN_ID"])}
    for a in listed:
        run = (a.get("workflow_run") or {}).get("id")
        if family.match(a["name"]) and not a["expired"] and run not in seen:
            seen.add(run)
            earlier.append(a)

    count = 0
    outputs = {}
    for a in earlier[:KEEP]:
        with tempfile.TemporaryDirectory() as tmp:
            zip_path, old_path, raw = (os.path.join(tmp, n) for n in ("a.zip", "old.apk", "p.bsdiff"))
            with open(zip_path, "wb") as f:
                f.write(gh(f"repos/{repo}/actions/artifacts/{a['id']}/zip"))
            with zipfile.ZipFile(zip_path) as z:
                old_apk = z.read(next(n for n in z.namelist() if n.endswith(".apk")))
            with open(old_path, "wb") as f:
                f.write(old_apk)
            subprocess.run(["bsdiff", old_path, found[0], raw], check=True)
            patch = convert(read(raw), new_apk)
        if len(patch) > len(new_apk) // 3:
            print(f"{a['name']}: patch too big ({len(patch)} bytes), skipped")
            continue
        # One artifact per earlier build, so the phone downloads only the patch it needs.
        count += 1
        sha = hashlib.sha256(old_apk).hexdigest()
        os.makedirs(os.path.join(out, str(count)))
        with open(os.path.join(out, str(count), sha + ".kdp"), "wb") as f:
            f.write(patch)
        outputs[f"name{count}"] = f"{patch_artifact_name(name)}.{sha[:16]}"
        print(f"{a['name']} -> {name}: {len(patch) / 1024:.0f} KB")

    with open(os.environ["GITHUB_OUTPUT"], "a") as f:
        f.write("".join(f"{k}={v}\n" for k, v in outputs.items()))


if __name__ == "__main__":
    main()
