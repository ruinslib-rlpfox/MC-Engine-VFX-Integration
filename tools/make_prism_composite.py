"""生成棱光双引擎组合素材包清单。

用法：python make_prism_composite.py --unreal ue.glb --unity unity.glb --output PrismPack
生成目录内的 prismweave-pack.json；GLB 文件会复制为固定的相对文件名。
"""
from __future__ import annotations

import argparse
import json
import shutil
import struct
from pathlib import Path

MAX_BYTES = 32 * 1024 * 1024


def check_glb(path: Path) -> None:
    if not path.is_file() or path.stat().st_size < 28 or path.stat().st_size > MAX_BYTES:
        raise ValueError(f"GLB 文件大小不在 28 B～32 MiB：{path}")
    data = path.read_bytes()
    if len(data) < 20:
        raise ValueError(f"GLB 文件头不完整：{path}")
    magic, version, length, json_size, chunk = struct.unpack_from("<4sIII4s", data)
    if (magic, version, length, chunk) != (b"glTF", 2, len(data), b"JSON"):
        raise ValueError(f"不是完整的 GLB 2.0：{path}")
    if 28 + json_size > len(data):
        raise ValueError(f"GLB JSON 区段越界：{path}")


def make_composite(unreal: Path, unity: Path, output: Path, name: str) -> Path:
    check_glb(unreal)
    check_glb(unity)
    if unreal.resolve() == unity.resolve():
        raise ValueError("UE 和 Unity 不能指向同一个文件")
    output.mkdir(parents=True, exist_ok=True)
    ue_name = "unreal.glb"
    unity_name = "unity.glb"
    shutil.copyfile(unreal, output / ue_name)
    shutil.copyfile(unity, output / unity_name)
    manifest = output / "prismweave-pack.json"
    document = {
        "format": "prismweave.composite",
        "version": 1,
        "name": name.strip() or output.name,
        "engines": {"unreal": ue_name, "unity": unity_name},
    }
    draft = manifest.with_suffix(".tmp")
    draft.write_text(json.dumps(document, ensure_ascii=False, separators=(",", ":")), encoding="utf-8")
    draft.replace(manifest)
    return manifest


def main() -> None:
    parser = argparse.ArgumentParser(description="生成棱光双引擎组合素材包")
    parser.add_argument("--unreal", type=Path, required=True, help="UE 导出的 GLB")
    parser.add_argument("--unity", type=Path, required=True, help="Unity 导出的 GLB")
    parser.add_argument("--output", type=Path, required=True, help="组合包输出目录")
    parser.add_argument("--name", default="", help="组合包显示名称")
    args = parser.parse_args()
    print(make_composite(args.unreal, args.unity, args.output, args.name))


if __name__ == "__main__":
    main()
