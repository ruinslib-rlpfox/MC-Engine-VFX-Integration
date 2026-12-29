"""把 UE DataTable 导出的常量行转换成棱光受限 Niagara 模块，不读取二进制资产。"""
import argparse
import json
import math
from pathlib import Path


FIELDS = {
    'Seed', 'SpawnRate', 'Lifetime', 'SpriteSize', 'Radius', 'RadialSpeed',
    'VelocityX', 'VelocityY', 'VelocityZ', 'GravityX', 'GravityY', 'GravityZ',
    'Drag', 'EndScale', 'DegreesPerSecond',
    *(prefix + channel for prefix in ('Start', 'End') for channel in 'RGBA')
}


def unique(items):
    out = {}
    for key, val in items:
        if key in out:
            raise ValueError('重复字段：' + key)
        out[key] = val
    return out


def convert(row):
    if not isinstance(row, dict) or not isinstance(row.get('Name'), str) or not row['Name'].strip():
        raise ValueError('需要一个有 Name 的数据表行')
    keys = set(row) - {'Name'}
    if FIELDS != keys:
        raise ValueError(f'缺少 {sorted(FIELDS - keys)}；不支持 {sorted(keys - FIELDS)}')
    for key in sorted(keys):
        value = row[key]
        if type(value) not in (int, float) or not math.isfinite(value):
            raise ValueError(key + ' 只接受有限数字，不取曲线或随机区间均值')
    if int(row['Seed']) != row['Seed'] or not 0 <= row['Seed'] <= 16777215:
        raise ValueError('Seed 需要 0–16777215 的整数')
    if not .1 <= row['Lifetime'] <= 60 or row['SpawnRate'] < .01 or row['SpawnRate'] * row['Lifetime'] > 65536:
        raise ValueError('请核对寿命、速率与主槽上限')
    for name, low, high in [('SpriteSize', .01, 1000), ('Radius', 0, 10000), ('RadialSpeed', 0, 10000),
                            ('Drag', 0, 50), ('EndScale', 0, 16), ('DegreesPerSecond', -3600, 3600)]:
        if not low <= row[name] <= high:
            raise ValueError(f'{name} 超出 {low}–{high}')
    for prefix in ('Start', 'End'):
        for channel in 'RGBA':
            if not 0 <= row[prefix + channel] <= (1 if channel == 'A' else 64):
                raise ValueError(prefix + channel + ' 超出亮度或透明度范围')
    for key in keys:
        if key.startswith(('Velocity', 'Gravity')) and abs(row[key]) > 100000:
            raise ValueError(key + ' 超出向量范围')

    def module(name, **inputs):
        return {'Module': name, 'Inputs': inputs}

    def vector(name, axes='XYZ'):
        return [row[name + c] for c in axes]

    return {'Format': 'Prism.Niagara/1', 'Seed': int(row['Seed']), 'Modules': [
        module('SpawnRate', SpawnRate=row['SpawnRate']),
        module('InitializeParticle', Lifetime=row['Lifetime'], SpriteSize=row['SpriteSize']),
        module('ShapeLocation', Shape='Disc', Radius=row['Radius']),
        module('AddVelocity', Velocity=vector('Velocity'), RadialSpeed=row['RadialSpeed']),
        module('GravityForce', Gravity=vector('Gravity')),
        module('Drag', Drag=row['Drag']),
        module('SolveForcesAndVelocity'),
        module('Color', Start=vector('Start', 'RGBA'), End=vector('End', 'RGBA')),
        module('ScaleSpriteSize', EndScale=row['EndScale']),
        module('SpriteRotationRate', DegreesPerSecond=row['DegreesPerSecond'])
    ]}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('table', type=Path, help='UE 导出的 JSON 数组')
    parser.add_argument('output', type=Path, help='新的输出目录，不能已存在')
    args = parser.parse_args()
    try:
        if args.table.stat().st_size > 4 * 1024 * 1024:
            raise ValueError('表文件不得超过 4 MiB')
        rows = json.loads(args.table.read_text(encoding='utf-8-sig'), object_pairs_hook=unique)
        if not isinstance(rows, list) or not 1 <= len(rows) <= 512:
            raise ValueError('需要 1 到 512 行的 JSON 数组')
        results, names = [], set()
        for i, row in enumerate(rows, 1):
            try:
                data = convert(row)
                name = row['Name']
                if name.casefold() in names:
                    raise ValueError('行名重复 ' + name)
                names.add(name.casefold())
                results.append((name, data))
            except ValueError as exc:
                raise ValueError(f'第 {i} 行：{exc}') from exc
        args.output.mkdir(parents=True, exist_ok=False)
        report = []
        for i, (name, data) in enumerate(results, 1):
            path = args.output / f'ue_{i:03d}.json'
            path.write_text(json.dumps(data, ensure_ascii=False, indent=2, allow_nan=False) + '\n', encoding='utf-8')
            report.append({'row': name, 'file': path.name})
        (args.output / 'rows.txt').write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding='utf-8')
        print(f'已转换 {len(results)} 行。拖入单个 ue_*.json；重导前请用 rows.txt 核对行名。')
    except (OSError, ValueError, OverflowError, RecursionError) as exc:
        parser.error(str(exc))


if __name__ == '__main__':
    main()
