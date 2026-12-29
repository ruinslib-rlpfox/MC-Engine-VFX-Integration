"""将一个 Niagara 发射器逐帧导出的 CSV/TSV 合为 F9 可直接读取的快照表。"""
import argparse
import csv
import io
import re
from pathlib import Path


def pack(folder, fps):
    if not 1 <= fps <= 240:
        raise ValueError('帧率应在 1–240 之间')
    files = {}
    for path in folder.iterdir():
        if path.suffix.lower() not in ('.csv', '.tsv'):
            continue
        match = re.search(r'(\d+)$', path.stem)
        if not match:
            continue
        frame = int(match[1])
        if frame in files:
            raise ValueError(f'帧号重复：{path.name}')
        files[frame] = path
    if not files:
        raise ValueError('找不到文件名以帧号结尾的 CSV 或 TSV')
    start = min(files)
    if max(files) - start > fps * 3600:
        raise ValueError('片段超过一小时')
    out = io.StringIO(newline='')
    out.write(f'#prism unreal {fps}\n')
    writer = csv.writer(out, lineterminator='\n')
    columns = None
    total = 0
    for index, number in enumerate(sorted(files)):
        path = files[number]
        if number != start + index:
            raise ValueError(f'缺少第 {start+index} 帧，空帧请保留表头')
        with path.open(encoding='utf-8-sig', newline='') as source:
            first = source.readline(4097)
            if not first or len(first) > 4096:
                raise ValueError(f'{path.name} 表头无效')
            source.seek(0)
            table = csv.reader(source, delimiter='\t' if '\t' in first else ',')
            names = [s.strip().lower().removeprefix('particles.') for s in next(table)]
            ids = ['uniqueid'] if 'uniqueid' in names else ['id.index', 'id.acquiretag']
            use = ids + ['position.x','position.y','position.z','spritesize.x','spritesize.y']
            if 'spriterotation' in names:
                use.append('spriterotation')
            use += ['color.r','color.g','color.b','color.a']
            for name in use:
                if names.count(name) != 1:
                    raise ValueError(f'{path.name} 缺少或重复列：{name}')
            if columns is None:
                columns = use
                writer.writerow(['Frame', *columns])
            elif columns != use:
                raise ValueError(f'{path.name} 的 ID 或旋转列与首帧不一致')
            pick = [names.index(name) for name in use]
            count = 0
            seen = set()
            for row in table:
                if not row:
                    continue
                if len(row) != len(names):
                    raise ValueError(f'{path.name} 第 {table.line_num} 行列数有误')
                values = [row[i].strip() for i in pick]
                if any(not re.fullmatch(r'[+-]?(?:\d+\.?\d*|\.\d+)(?:[Ee][+-]?\d+)?', s) for s in values):
                    raise ValueError(f'{path.name} 第 {table.line_num} 行需要数字')
                key = tuple(int(s) for s in values[:len(ids)])
                if key in seen:
                    raise ValueError(f'{path.name} 同帧 ID 重复：{key}')
                seen.add(key)
                count += 1
                writer.writerow([index, *values])
                if count > 8192 or total+count > 100000 or out.tell() > 16*1024*1024:
                    raise ValueError('粒子表过大，请减少单帧粒子或缩短片段')
            if count == 0:
                writer.writerow([index, 'empty'] + ['']*(len(columns)-1))
            total += max(count, 1)
            if total > 100000 or out.tell() > 16*1024*1024:
                raise ValueError('粒子表过大，请缩短片段')
    return out.getvalue()


if __name__ == '__main__':
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument('folder', type=Path, help='逐帧表格文件夹')
    cli.add_argument('--fps', type=int, required=True, help='每秒采样帧数')
    cli.add_argument('--out', type=Path, default=Path('preview.csv'))
    args = cli.parse_args()
    try:
        data = pack(args.folder, args.fps)
        with args.out.open('w', encoding='utf-8', newline='') as stream:
            stream.write(data)
        print('已写入', args.out)
    except (OSError, ValueError, csv.Error) as error:
        cli.error(str(error))
