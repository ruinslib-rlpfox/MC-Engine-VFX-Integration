"""与 export_prism_unreal.py 放在同一目录，从 UE 编辑器执行此脚本。"""
from pathlib import Path
import runpy
import unreal

if __name__ == '__main__':
    api = runpy.run_path(str(Path(__file__).with_name('export_prism_unreal.py')))
    api['export_batch'](unreal)
