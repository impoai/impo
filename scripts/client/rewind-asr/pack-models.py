#!/usr/bin/env python3
"""Build the shared language index from a clean, pinned upstream checkout."""
import gzip, hashlib, json, pathlib, re, struct, subprocess, sys

root = pathlib.Path(sys.argv[1]).resolve()
out = pathlib.Path(sys.argv[2])
revision = "388ffb2eb7d3ba39d9c6b39272f2d6a47b1dc454"
assert subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=root).decode().strip() == revision
subprocess.run(["git", "diff", "--quiet", "HEAD", "--", "models"], cwd=root, check=True)
out.mkdir(exist_ok=True, parents=True)


def put(path):
    with gzip.open(path, "rb") as stream:
        data = stream.read(80 * 1024 * 1024)
        assert 0 < len(data) < 80 * 1024 * 1024
    digest = hashlib.sha256(data).hexdigest()
    (out / (digest + ".bin")).write_bytes(data)
    return {"sha256": digest, "size": len(data)}


def languages(path):
    # The file header maps "lang.K" to the precise identifiers accepted by the decoder.
    with gzip.open(path, "rb") as stream:
        def integer():
            return struct.unpack("<I", stream.read(4))[0]

        def string():
            n = struct.unpack("<H", stream.read(2))[0]
            return stream.read(n).decode("utf-8")

        assert stream.read(4) in [b"TZF3", b"TZF4", b"TZF5", b"TZF6", b"TZF7"]
        for _ in range(integer()):
            string()
            integer()
        texts = {string(): string() for _ in range(integer())}
        keys = [val for name, val in texts.items() if re.fullmatch(r"lang\.\d+", name)]
        assert keys and all(re.fullmatch("[A-Za-z_-]{2,24}", k) or k == "no-Bokmål" for k in keys), path
        return keys


directory = root / "models"
vad = put(directory / "silero_vad.onnx.gz")
packs = []
for path in sorted(directory.glob("*.tzf.gz")):
    assert subprocess.check_output(["git", "ls-files", "--", str(path)], cwd=root).strip()
    codes = languages(path)
    pack = {"languages": codes, **put(path)}
    print(path.name, pack["size"], *codes)
    packs.append(pack)
assert len(packs) == 38
# Each public locale maps to one exact decoder token. Keep script variants
# (particularly traditional and simplified Chinese) distinct.
languages = {code:code for p in packs for code in p["languages"] if re.fullmatch("[a-z]{2,3}", code)}
languages.update({
    "zh-Hans": "zh-Hans", "zh-Hant": "zh-Hant", "sr-Latn": "sr_latn",
    "nb": "no-Bokmål", "nn": "no-Nynorsk", "uz-Latn": "uz-Latn",
    "uz-Cyrl": "uz-Cyrl", "ku": "ku-Kurmanji", "ckb": "ku-Sorani"
})
assert set(languages.values()) <= {code for p in packs for code in p["languages"]}
catalog = {"revision": revision, "vad": vad, "packs": packs, "languages": dict(sorted(languages.items()))}
(out / "TinyModels.json").write_text(json.dumps(catalog, indent=2) + "\n")
