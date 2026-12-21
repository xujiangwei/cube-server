"""Generate the current Java inference contracts."""
import argparse
import hashlib
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


def raw(value):
    return (json.dumps(value, ensure_ascii=False, indent=2) + "\n").encode()


def generate(python_root):
    files = {}
    files["canonical-vectors.json"] = raw({"value": {"temperature": 1.0, "tiny": 1e-7, "message": "</script>\u2028\u0085"},
        "canonical": '{"message":"<\\/script>\\u2028\\u0085","temperature":1,"tiny":0.0000001}'})
    # Match Git's LF checkout bytes before hashing the shared fixtures.
    for name in ("wire-vectors.json", "summary-vectors.json"):
        files[name] = (ROOT / "contracts/inference" / name).read_bytes().replace(b"\r\n", b"\n")
    files["manifest.json"] = raw({key: hashlib.sha256(value).hexdigest() for key, value in files.items()})
    for root in (ROOT / "contracts/inference", python_root / "harness/contracts/inference"):
        for key, value in files.items():
            path = root / key; path.parent.mkdir(parents=True, exist_ok=True); path.write_bytes(value)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(); parser.add_argument("--python-root", required=True, type=Path)
    generate(parser.parse_args().python_root)
