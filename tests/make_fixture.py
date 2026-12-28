"""用项目自带的星潮鳐和海玻璃底图重建材质测试，不读用户素材。"""
import argparse
import shutil
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT/'tools'))
import prism_material as bridge


def generate(dest):
    assets = ROOT/'src/main/resources/assets/prismweave'
    with tempfile.TemporaryDirectory() as tmp:
        work = Path(tmp)
        shutil.copyfile(assets/'textures/fx/sea_glass.png', work/'sea.png')
        source = work/'lagoon.json'
        source.write_bytes(bridge.encode(dict(
            format='Prism.Surface/1', engine='UE', name='Lagoon', blend='translucent', lighting='unlit',
            textures=[dict(name='BaseColorTexture', value='sea.png')],
            scalars=[dict(name=k, value=v) for k, v in [('Transmission', .82), ('IOR', 1.42), ('Roughness', .21)]],
        )))
        args = [source, dest, '--strict', '--glb', assets/'meshes/unreal.glb', '--emitter', ROOT/'tools/lens.json']
        bridge.convert(bridge.parser().parse_args(list(map(str, args))))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('output', type=Path)
    generate(parser.parse_args().output)
