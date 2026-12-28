"""棱光原创材质。将结果写到全新的目录，既不读取外部素材，也不覆盖现有工程。"""
import argparse
from math import tau
from pathlib import Path
from types import SimpleNamespace
from prism_dynamic import Graph, glass_look
from prism_material import bind, encode


def effect(g, name, rgb, mask, note):
    op = g.op
    color = op('Multiply', rgb, op('ParticleColor'))
    opacity = op('Multiply', mask, op('A', op('ParticleColor')))
    if len(g.nodes) > 32:
        raise ValueError(f'{name} 共 {len(g.nodes)} 条指令，超过上限 32')
    graph = dict(Nodes=g.nodes, Outputs=dict(EmissiveColor=color, Opacity=opacity))
    return dict(format='Prism.FxMaterial/1', engine='棱光', name=name, notes=[note],
                material=dict(LightingMode='unlit', BlendMode='translucent', Graph=graph))


def crescent():
    g = Graph()
    op, c = g.op, g.literal
    # 三秒转一圈。用抛物线而非圆环，剑锋两端随横向距离收尖。
    angle = op('Multiply', op('Time'), c(tau/3))
    p = op('Subtract', op('RotateUV', op('TextureCoordinate'), c(.5), angle), c(.5))
    x, y = op('R', p), op('G', p)
    bend = op('Multiply', op('Multiply', x, x), c(1.9))
    distance = op('Abs', op('Subtract', op('Add', y, c(.205)), bend))
    taper = op('SmoothStep', c(.44), c(0), op('Abs', x))
    blade = op('SmoothStep', op('Multiply', c(.079), taper), c(0), distance)
    mask = op('Multiply', blade, taper)
    tint = op('LinearInterpolate', c([.03,.33,1.8]), c([1.3,2.4,2.8]), blade)
    return effect(g, '弦月剑光', tint, mask, '抛物线剑锋，三秒一周。')


def tide():
    g = Graph()
    op, c = g.op, g.literal
    # 用噪声扰动菱形等距线，形成掠过切面的多层反光。
    d = op('Diamond', c(1))
    t = op('Time')
    noise = op('Noise', op('TextureCoordinate'), c(4))
    rings = op('Add', op('Multiply', d, c(4)), op('Multiply', noise, c(.34)))
    wave = op('Sine', op('Subtract', rings, op('Multiply', t, c(.5))))
    glint = op('SmoothStep', c(.34), c(1), wave)
    color = op('LinearInterpolate', c([.035,.38,.62]), c([1.05,.61,1.8]), glint)
    alpha = op('Add', c(.27), op('Multiply', glint, c(.66)))
    mask = op('Multiply', alpha, op('SmoothStep', c(0), c(.065), d))
    return effect(g, '潮汐玻璃', color, mask, '菱形切面映出流动的青紫波纹，不采样场景背景。')


def generate(dest):
    dest.mkdir(parents=True, exist_ok=False)
    args = SimpleNamespace(emitter=Path(__file__).with_name('lens.json'))
    bind(args, dest, crescent())
    (dest/'bound.fx.json').rename(dest/'slash.fx.json')
    glass = dest/'tide'
    glass.mkdir()
    fx = tide()
    bind(args, glass, fx)
    (glass/'particle.fxmat.json').write_bytes(encode(fx))
    recipe = glass_look('unreal', 0, dict(transmission=.87, ior=1.42, thickness=.13, tint=[.32,.76,.94]))
    (glass/'look.json').write_bytes(encode(recipe))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('output', type=Path)
    generate(parser.parse_args().output)
