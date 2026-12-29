"""从源码目录打包离线助手和原创样例，不接收用户的素材目录。"""
import argparse
from pathlib import Path
from zipfile import ZipFile, ZIP_DEFLATED

ROOT = Path(__file__).resolve().parents[1]
TOOLS = '''PrismEmitterExporter.cs PrismMaterialExporter.cs export_prism_material.py export_prism_surface.py
prism_material.py prism_material_desk.py prism_surface.py prism_sequence.py ue_glass_bridge.cjs studio/uasset.js studio/glass.js
unreal_surface.json unity_surface.json unreal_emitter.json unity_emitter.json unreal_preview.json unity_preview.json
ue_table_to_emitter.py ue_emitter_table.json crossfire.fx.json crossfire.tracks.json 多轨特效与材质转换.md
节点与动态材质.md prism_dynamic.py convert_material_nodes.py inspect_ue_pack.py make_relay.py energy.t3d pulse.shadergraph
relay.fx.json make_showcase.py slash.fx.json lens.json tide/particle.fxmat.json tide/bound.fx.json tide/look.json look.schema.json'''.split()
TOOLS += [f'{sub}/{name}.json' for sub in ('gold','mint') for name in ('surface','particle.fxmat','report','look')]


def default_path():
    if __package__:
        from .package_source import release_stem, release_version
    else:
        from package_source import release_stem, release_version
    version = release_version((ROOT/'gradle.properties').read_bytes())
    return ROOT/'dist'/(release_stem(version)+'-tools.zip')


def package(path=None):
    if path is None:
        path = default_path()
    path.parent.mkdir(exist_ok=True, parents=True)
    with ZipFile(path, 'x', ZIP_DEFLATED) as z:
        for name in ['LICENSE','THIRD_PARTY_NOTICES.md']:
            z.write(ROOT/name, name)
        for name in TOOLS:
            z.write(ROOT/'tools'/name, name)
        z.writestr('先读我.txt', '''棱光  /  时间轴与双引擎材质工具包
先把工具包完整解压，不要放进 mods。安装模组后进世界按 J，打开独立特效下的特效工作台。
工程 → 联动示例；按 Tab 看景，按 N 切换节点和时间轴。无需 Python 或其他编辑器。
工程 → 动态素材 可直接查看弦月剑光和潮汐玻璃。
先看《节点与动态材质.md》，基础功能见《多轨特效与材质转换.md》。
自己转材质：安装带 Tk 的 Python 3.10+，执行 python -m pip install Pillow PyYAML，打开 prism_material_desk.py。
只读 UE 的编辑器玻璃 .uasset 时还需要 Node.js 18+。转换后的示例不需要安装 Node.js。
''')
    with ZipFile(path) as z:
        if z.testzip() or len(z.namelist()) != len(set(z.namelist())):
            raise ValueError('工具包损坏或含重复文件')
        print('已验证工具包', path, '共', len(z.namelist()), '项')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('output', type=Path, nargs='?', help='默认按模组版本生成到 dist 目录')
    package(parser.parse_args().output)
