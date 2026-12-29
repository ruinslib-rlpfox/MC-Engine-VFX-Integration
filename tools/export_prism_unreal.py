"""在 UE5 编辑器运行；选中单项网格或同骨架的多个动画序列，导出到 Saved/PrismWeave。"""
import json
import math
import re
import struct
import tempfile
from pathlib import Path


def require(ok, reason):
    if not ok:
        raise ValueError(reason)


def inspect_glb(path, animated=False):
    """检查导出器的实际输出，防止仅动作、外链或不支持的内容被报告为成功。"""
    require(28 <= path.stat().st_size <= 32 * 1024**2, '文件为空或超过 32 MiB')
    data = path.read_bytes()
    magic, version, length, size, tag = struct.unpack_from('<4sIII4s', data)
    require((magic, version, length, tag) == (b'glTF', 2, len(data), b'JSON') and
            size <= 4 * 1024**2 and 28 + size <= length, '需要完整的 GLB 2.0')
    doc = json.loads(data[20:20+size])
    count, kind = struct.unpack_from('<I4s', data, 20+size)
    require(kind == b'BIN\0' and 28+size+count == length and len(doc['buffers']) == 1 and
            'uri' not in doc['buffers'][0] and doc['buffers'][0]['byteLength'] <= count, '需要单个内嵌数据块')
    require(all('bufferView' in im and 'uri' not in im and im['mimeType'] in ('image/png', 'image/jpeg')
                for im in doc.get('images', [])), '请内嵌 PNG 或 JPEG')
    require(all(m.get('alphaMode') in (None, 'OPAQUE', 'MASK') for m in doc.get('materials', [])),
            '半透明混合暂不支持，请使用不透明或裁切材质')
    require(not any('sparse' in a for a in doc['accessors']), '请关闭稀疏数据')
    unsupported = set(doc.get('extensionsRequired', [])) - {'KHR_materials_sheen', 'KHR_materials_clearcoat', 'KHR_materials_specular',
        'KHR_materials_ior', 'KHR_materials_emissive_strength', 'KHR_materials_unlit', 'KHR_texture_transform'}
    require(not unsupported, '不支持的必需扩展：' + ', '.join(sorted(unsupported)))
    nodes = doc.get('nodes', [])
    parts = [p for n in nodes if 'mesh' in n for p in doc['meshes'][n['mesh']]['primitives']]
    require(0 < len(nodes) <= 512 and 0 < len(parts) <= 128, '没有可见网格，或超过 512 节点、128 分段；动画请设置预览网格')
    joints = sum(len(doc['skins'][i]['joints']) for i in {n['skin'] for n in nodes if 'skin' in n})
    joints += sum('mesh' in n and 'skin' not in n for n in nodes)
    require(joints <= 128, '关节与刚性节点合计超过 128')
    vertices = 0
    for part in parts:
        attrs = part['attributes']
        require(part.get('mode', 4) == 4 and 'targets' not in part and 'JOINTS_1' not in attrs,
                '请只导出三角网格，关闭变形目标，每顶点最多四个骨骼权重')
        vertices += doc['accessors'][part.get('indices', attrs['POSITION'])]['count']
    require(0 < vertices <= 300000 and vertices % 3 == 0, '网格为空、索引不完整或超过十万三角形')
    clips = doc.get('animations', [])
    require(not animated or (clips and doc.get('skins')), '动画没有一同导出骨架和动作，请检查预览网格及导出设置')
    rows = keys = 0
    for clip in clips:
        require(clip['channels'] and all(c['target']['path'] in ('translation', 'rotation', 'scale')
                for c in clip['channels']), '请关闭变形目标动画')
        keys += sum(doc['accessors'][clip['samplers'][c['sampler']]['input']]['count'] for c in clip['channels'])
        require(keys <= 1000000, '动画超过一百万关键帧')
        seconds = max(doc['accessors'][s['input']]['max'][0] for s in clip['samplers'])
        require(0 <= seconds <= 120, '单段动作需在 120 秒以内')
        rows += max(1, math.ceil(seconds * 30)) + 1
    require(rows <= 4095 and len(clips) <= 128, '动画过长，请拆分导出')
    return f'{vertices//3} 个三角形，{len(clips)} 段动作，{len(doc.get("materials", []))} 个材质'


def read_animation(path):
    inspect_glb(path, True)
    data = path.read_bytes()
    n = struct.unpack_from('<I', data, 12)[0]
    doc = json.loads(data[20:20+n])
    return doc, bytearray(data[28+n:28+n+doc['buffers'][0]['byteLength']])


def save_glb(path, doc, blob):
    doc['buffers'][0]['byteLength'] = len(blob)
    meta = json.dumps(doc, ensure_ascii=False, separators=(',', ':'), allow_nan=False).encode()
    meta += b' ' * (-len(meta) % 4)
    blob += bytes(-len(blob) % 4)
    length = 28 + len(meta) + len(blob)
    require(length <= 32 * 1024**2 and len(meta) <= 4 * 1024**2, '合并后文件过大，请减少动作或贴图')
    path.write_bytes(struct.pack('<4sIII4s', b'glTF', 2, length, len(meta), b'JSON') + meta +
                     struct.pack('<I4s', len(blob), b'BIN\0') + blob)


def skeleton(doc):
    # 动画依赖父链、局部静止变换和关节顺序，不能仅凭同名关节拼接。
    fields = ('name', 'children', 'translation', 'rotation', 'scale', 'matrix')
    joints = [s['joints'] for s in doc['skins']]
    relevant = {i for group in joints for i in group}
    parents = {c: i for i, n in enumerate(doc['nodes']) for c in n.get('children', [])}
    for i in tuple(relevant):
        while i in parents and parents[i] not in relevant:
            i = parents[i]
            relevant.add(i)
    return joints, {i: [doc['nodes'][i].get(k) for k in fields] for i in relevant}


def append_animation(base, blob, doc, src, label):
    layout = skeleton(base)
    require(layout == skeleton(doc), label + '：骨架层级、关节顺序或静止姿态不同，不能合并')
    views, accessors = {}, {}
    def copy_accessor(index):
        if index in accessors:
            return accessors[index]
        a = dict(doc['accessors'][index])
        require(a['componentType'] == 5126 and 'sparse' not in a, '动画需要完整浮点数据')
        v = a['bufferView']
        if v not in views:
            view = dict(doc['bufferViews'][v])
            off, size = view.get('byteOffset', 0), view['byteLength']
            require(view['buffer'] == 0 and off >= 0 and size > 0 and off + size <= len(src), '动画数据越界')
            blob.extend(bytes(-len(blob) % 4))
            require(len(blob) + size <= 32 * 1024**2, '动作包超过 32 MiB')
            view['byteOffset'] = len(blob)
            blob.extend(src[off:off+size])
            views[v] = len(base['bufferViews'])
            base['bufferViews'].append(view)
        a['bufferView'] = views[v]
        accessors[index] = len(base['accessors'])
        base['accessors'].append(a)
        return accessors[index]
    for i, clip in enumerate(doc['animations']):
        require(all(c['target']['node'] in layout[1] for c in clip['channels']), label + '：包含骨架之外的动画节点')
        for s in clip['samplers']:
            for k in ('input', 'output'):
                s[k] = copy_accessor(s[k])
        clip['name'] = label if len(doc['animations']) == 1 else f'{label}_{i+1}'
        base['animations'].append(clip)
        require(len(base['animations']) <= 128, '动作超过 128 段')


def export_selected(ue):
    selected = ue.EditorUtilityLibrary.get_selected_assets()
    folder = Path(ue.Paths.convert_relative_path_to_full(ue.Paths.project_saved_dir())) / 'PrismWeave'
    folder.mkdir(parents=True, exist_ok=True)
    export_group(ue, selected, folder / 'unreal.glb')


def export_group(ue, selected, dest):
    folder = dest.parent
    animated = bool(selected) and all(isinstance(a, ue.AnimSequence) for a in selected)
    require((animated and len(selected) <= 128) or (len(selected) == 1 and isinstance(selected[0], (ue.StaticMesh, ue.SkeletalMesh))),
            '请选一个静态或骨骼网格，或同一骨架的 1 到 128 个动画序列')
    selected = sorted(selected, key=lambda a: a.get_name())
    if len(selected) > 1:
        require(len({a.get_name() for a in selected}) == len(selected), '动画序列名称重复')
        require(len({a.get_editor_property('skeleton').get_path_name() for a in selected}) == 1, '多段动画必须使用同一个骨架资源')
    options = ue.GLTFExportOptions()
    for name, value in [('export_uniform_scale', 0.01), ('export_skin_weights', True),
                        ('export_animation_sequences', True), ('export_vertex_colors', False),
                        ('export_materials', True), ('export_morph_targets', False),
                        ('export_mesh_quantization', False), ('adjust_normalmaps', True)]:
        try:
            options.set_editor_property(name, value)
        except Exception:
            ue.log_warning(f'当前导出器无法设置 {name}，沿用默认值')
    with tempfile.TemporaryDirectory(dir=folder) as tmp:
        candidate = Path(tmp) / 'unreal.glb'
        for i, asset in enumerate(selected):
            target = candidate if i == 0 else Path(tmp) / f'clip{i}.glb'
            task = ue.AssetExportTask()
            task.object = asset
            task.filename = str(target)
            task.options = options
            task.automated = True
            task.prompt = False
            task.replace_identical = True
            require(ue.Exporter.run_asset_export_task(task) and target.is_file(), '导出失败，请启用 glTF Exporter 并检查输出日志')
            if len(selected) > 1:
                if i == 0:
                    base, blob = read_animation(target)
                    if len(base['animations']) == 1:
                        base['animations'][0]['name'] = asset.get_name()
                else:
                    doc, src = read_animation(target)
                    append_animation(base, blob, doc, src, asset.get_name())
                    target.unlink()
        if len(selected) > 1:
            save_glb(candidate, base, blob)
        summary = inspect_glb(candidate, animated)
        candidate.replace(dest)
    ue.log(f'棱光：{len(selected)} 项资源 → {dest}（{summary}）')
    return summary


def export_batch(ue):
    selected = sorted(ue.EditorUtilityLibrary.get_selected_assets(), key=lambda a: a.get_path_name())
    require(selected, '请先在内容浏览器中选中要批量转换的资源')
    require(len(selected) <= 4096, '每批最多 4096 项，请分批导出')
    parent = Path(ue.Paths.convert_relative_path_to_full(ue.Paths.project_saved_dir())) / 'PrismWeave'
    parent.mkdir(parents=True, exist_ok=True)
    folder = Path(tempfile.mkdtemp(prefix='unreal-batch-', dir=parent))
    report = {'engine': 'unreal', 'total': len(selected), 'success': 0, 'failed': 0, 'cancelled': False, 'items': []}
    with ue.ScopedSlowTask(len(selected), '棱光批量导出') as progress:
        progress.make_dialog(True)
        for i, asset in enumerate(selected, 1):
            if progress.should_cancel():
                report['cancelled'] = True
                break
            progress.enter_progress_frame(1, asset.get_name())
            stem = re.sub(r'[^\w-]', '_', asset.get_name())[:48] or 'mesh'
            dest = folder / f'{i:04d}_{stem}.glb'
            row = {'source': asset.get_path_name()}
            try:
                require(isinstance(asset, (ue.StaticMesh, ue.SkeletalMesh, ue.AnimSequence)), '不是网格或动画序列')
                summary = export_group(ue, [asset], dest)
                row.update(ok=True, file=dest.name, bytes=dest.stat().st_size, summary=summary)
                report['success'] += 1
            except Exception as exc:
                row.update(ok=False, error=str(exc))
                report['failed'] += 1
                ue.log_warning(f'{asset.get_name()}：{exc}')
            report['items'].append(row)
    report.update(format='prismweave.models', version=1)
    data = json.dumps(report, ensure_ascii=False, separators=(',', ':')).encode('utf-8')
    require(len(data) <= 2097152, '清单超过 2 MiB，请分批导出；已生成的 GLB 仍可单独加载')
    manifest = folder / 'manifest.json'
    draft = folder / 'manifest.tmp'
    draft.write_bytes(data)
    draft.replace(manifest)
    ue.log(f"棱光：成功 {report['success']}，失败 {report['failed']}，清单 {manifest}")
    return manifest


if __name__ == '__main__':
    import unreal
    export_selected(unreal)
