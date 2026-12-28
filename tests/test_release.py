"""从工程根目录运行 python -m unittest discover -s tests -p test_release.py。"""
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
from zipfile import ZipFile

from tools import package_source as release
from tools import package_fx_kit as kit


class Release(unittest.TestCase):
    def test_clean_copy(self):
        with TemporaryDirectory() as tmp:
            folder = Path(tmp).resolve()
            first = release.package(folder)
            with ZipFile(first) as z:
                z.extractall(folder)
            root = folder / first.stem
            for name in release.LEGAL:
                self.assertEqual((root/name).read_bytes(), (release.ROOT/name).read_bytes())
            self.assertNotIn('installations.paths', (root/'gradle.properties').read_text())
            for name in kit.TOOLS:
                self.assertTrue((root/'tools'/name).is_file(), name)
            for name in ['old.jar', 'tools/forgotten.json', 'tests/fx-sample/local.glb',
                         release.ASSETS+'meshes/private.glb', release.JAVA+release.PACKAGE+'Local.java']:
                (root/name).write_bytes(b'not public')
            with patch.object(release, 'ROOT', root):
                second = release.package(folder/'copy')
                self.assertEqual(first.read_bytes(), second.read_bytes())
                (root/'tests/fx-sample/model.glb').write_bytes(b'replaced')
                with self.assertRaisesRegex(ValueError, '样例内容已变更'):
                    release.package(folder/'copy')
                self.assertEqual(first.read_bytes(), second.read_bytes())

    def test_release_identity(self):
        files = release.collect()
        version = release.release_version(files['gradle.properties'])
        self.assertEqual(kit.default_path().name, f'PrismWeave-{version}-tools.zip')
        with TemporaryDirectory() as tmp:
            with self.assertRaisesRegex(ValueError, '发布文件名'):
                release.package(Path(tmp), Path(tmp)/'other.jar')
        import json
        import re
        mixins = json.loads(files[release.RES+'prismweave.mixins.json'])
        self.assertEqual(mixins['package'], 'dev.rlpfox.prismweave.mixin')
        for cls in mixins['client']:
            self.assertIn(release.JAVA+release.PACKAGE+'mixin/'+cls+'.java', files)
        controls = files[release.JAVA+release.PACKAGE+'PreviewControls.java'].decode()
        keys = {'key.prismweave.'+k for k in re.findall(r'\("(\w+)", InputConstants\.KEY_', controls)}
        self.assertIn('key.prismweave.menu', keys)
        for language in ('en_us', 'zh_cn'):
            labels = json.loads(files[release.ASSETS+'lang/'+language+'.json'])
            self.assertEqual(set(labels), keys | {'key.category.prismweave.prism'})
        for link in re.findall(r'\]\(([^)]+)\)', files['README.md'].decode()):
            if not link.startswith(('https://', '#')):
                self.assertIn(link.split('#')[0], files)

    def test_invalid_paths(self):
        for name in ['../LICENSE', 'tools/../LICENSE', 'tools/*', '/LICENSE', 'tools/.local/file', 'X:\\data']:
            with self.subTest(name=name), self.assertRaises(ValueError):
                release.read_public(name)

    def test_extra_entry(self):
        with TemporaryDirectory() as tmp:
            path = Path(tmp)/'extra.zip'
            with ZipFile(path, 'w') as z:
                z.writestr('LICENSE', b'legal')
                z.writestr('extra', b'not public')
            with ZipFile(path) as z, self.assertRaisesRegex(ValueError, '清单不符'):
                release.check_entries(z, {'LICENSE': b'legal'})


if __name__ == '__main__':
    unittest.main()
