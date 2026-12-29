"""以实际示例 GLB 和模拟 UE 任务检查批次隔离、重名、失败与取消。"""
import json
from pathlib import Path
import runpy
from tempfile import TemporaryDirectory
from types import SimpleNamespace

api = runpy.run_path('tools/export_prism_unreal.py')
sample = Path('src/main/resources/assets/prismweave/meshes/unreal.glb').read_bytes()


class Mesh:
    def __init__(self, path): self.path = path
    def get_name(self): return '模型:样例'
    def get_path_name(self): return self.path


class Progress:
    stop = 99
    def __init__(self, *args): self.done = 0
    def __enter__(self): return self
    def __exit__(self, *args): pass
    def should_cancel(self): return self.done >= self.stop
    def make_dialog(self, enabled): pass
    def enter_progress_frame(self, *args): self.done += 1


def run(task):
    Path(task.filename).write_bytes(b'bad' if task.object.path == '/B' else sample)
    return True


with TemporaryDirectory() as folder:
    ue = SimpleNamespace(EditorUtilityLibrary=SimpleNamespace(get_selected_assets=lambda: [Mesh('/C'), Mesh('/B'), Mesh('/A')]),
        StaticMesh=Mesh, SkeletalMesh=Mesh, AnimSequence=type('Animation', (), {}),
        Paths=SimpleNamespace(project_saved_dir=lambda: folder, convert_relative_path_to_full=str),
        GLTFExportOptions=lambda: SimpleNamespace(set_editor_property=lambda *args: None),
        AssetExportTask=SimpleNamespace, Exporter=SimpleNamespace(run_asset_export_task=run),
        ScopedSlowTask=Progress, log=print, log_warning=print)
    def batch():
        manifest = api['export_batch'](ue)
        return manifest.parent, json.loads(manifest.read_text('utf-8'))
    first, report = batch()
    assert report['success'] == 2 and report['failed'] == 1 and not report['cancelled']
    assert [r['source'] for r in report['items']] == ['/A', '/B', '/C']
    assert len(list(first.glob('*.glb'))) == 2
    for row in report['items']:
        if row['ok']: assert (first / row['file']).read_bytes() == sample
        else: assert row['error'] and 'file' not in row
    Progress.stop = 1
    second, report = batch()
    assert second != first and report['cancelled'] and report['success'] == 1 and report['total'] == 3
    assert len(list(first.glob('*.glb'))) == 2
    print('批量导出模拟验证通过')
