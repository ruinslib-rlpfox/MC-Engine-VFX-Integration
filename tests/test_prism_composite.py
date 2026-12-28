"""检查双引擎组合素材包生成器的清单、复制和坏文件保护。"""
import json
import runpy
from pathlib import Path
from tempfile import TemporaryDirectory

api = runpy.run_path("tools/make_prism_composite.py")
sample = Path("src/main/resources/assets/prismweave/meshes/unreal.glb").read_bytes()

with TemporaryDirectory() as folder:
    root = Path(folder)
    ue = root / "ue.glb"
    unity = root / "unity.glb"
    ue.write_bytes(sample)
    unity.write_bytes(sample)
    manifest = api["make_composite"](ue, unity, root / "pack", "双引擎测试")
    assert manifest.name == "prismweave-pack.json"
    document = json.loads(manifest.read_text("utf-8"))
    assert document["format"] == "prismweave.composite"
    assert document["version"] == 1
    assert document["engines"] == {"unreal": "unreal.glb", "unity": "unity.glb"}
    assert (manifest.parent / "unreal.glb").read_bytes() == sample
    assert (manifest.parent / "unity.glb").read_bytes() == sample

    bad = root / "bad.glb"
    bad.write_bytes(b"not glb")
    try:
        api["make_composite"](bad, unity, root / "bad-pack", "")
    except ValueError as error:
        assert "GLB" in str(error)
    else:
        raise AssertionError("坏 GLB 没有被拒绝")

print("双引擎组合包生成验证通过")
