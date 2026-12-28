"""按公开清单生成源码包；指定 --jar 时还会核对对应模组。只依赖 Python 3.10+ 标准库。"""
import argparse
from hashlib import sha256
from pathlib import Path
import re
from tempfile import TemporaryDirectory
from zipfile import ZipFile, ZipInfo, ZIP_DEFLATED

ROOT = Path(__file__).resolve().parents[1]
JAVA = 'src/main/java/'
PACKAGE = 'dev/rlpfox/prismweave/'
RES = 'src/main/resources/'
ASSETS = RES + 'assets/prismweave/'
LEGAL = ('LICENSE', 'THIRD_PARTY_NOTICES.md')

# 不枚举目录：新文件只有经过检查、列入清单后才会发布。
SOURCES = '''ActionCues AssetRegion BatchShelf BlockScene BoneRibbon ClipWriter CoatContact DomainBudget
EchoCadence EclipseDomain EffectPanel EffectScreen EmitterSettings EntityMotion EventRoute FabricContacts
FxCanvas FxCurve FxLayout FxMaterial FxNetwork FxPatch FxProjectIO FxSession FxStrip FxStudioScreen
FxTimeline FxTransport FxWorkbench PrismWeave GlbAsset GlbInput GlbPreview GpuEmitter HemFolds HemMesh
HemWrap HumanoidMap LayerContacts LookRecipe MaterialGraph MaterialNodes MeshLayout MeshParticle MeshPreview
MeshRenderer ModelLibrary ModelMotion ModelPickerScreen ModelShadow ModelThumbnail MoonBlocks MoonShadow
MotionDirector MotionFx NiagaraBridge NiagaraBytecode NiagaraClip NiagaraModules NiagaraVm ObjMesh
PanelInputScreen ParticleAllocation ParticleArrayPreview ParticleBlockLights ParticleCompaction ParticleDepth
ParticleDepthProbe ParticleEventPool ParticleEvents ParticleFineProbe ParticleLayer ParticleMemory ParticleMonitor
ParticlePhysics ParticlePresets ParticleRenderer ParticleResourceScheduler ParticleSimulation ParticleTake
ParticleTemporal PoseEcho PoseHistory PoseKeys PreviewAir PreviewControls PrismArchive PrismAssets PrismGpuTimer
PrismGraph PrismResourceManager PrismScreen PrismSettings ShadowPass SkeletalMeshes SkinAsset SkinPreview
SpaceWarp SpringChain StaticMeshes SweepContact TailCoat TemporalView TrailFlow UeMaterial
mixin/EntityCubeMixin mixin/EntityModelMixin mixin/WorldProjectionMixin'''.split()
ASSET_FILES = '''lang/en_us.json lang/zh_cn.json materials/functions/particle_fx.json materials/particle.json
materials/star_veil.json meshes/manta.skin.json meshes/tideblade.mtl meshes/tideblade.obj meshes/unity.glb
meshes/unreal.glb niagara/afterglow.json niagara/emitter.json
niagara/impact_echo.json niagara/manta.json niagara/preview.csv prism/effects/emitter.json
prism/effects/manta.json prism/effects/star_rain.json prism/particles/star_rain.json textures/fx/sea_glass.png'''.split()
SHADERS = '''animated_mesh.vsh bone_ribbon.fsh bone_ribbon.vsh entity_motion.fsh entity_motion.vsh
 glb_capture.fsh glb_cast.fsh glb_shadow.fsh glb_surface.fsh gpu_simulate.fsh gpu_sprite.vsh niagara.fsh
 niagara.vsh particle_candidate.fsh particle_candidate.vsh particle_demand.fsh particle_depth.fsh
 particle_history.fsh particle_light.fsh particle_light.vsh particle_list.fsh particle_list.vsh
 particle_resolve.fsh particle_shortlist.fsh particle_winners.fsh particle_work.vsh pose_echo.fsh
 prism.fsh space_warp.fsh static_mesh.fsh static_mesh.vsh'''.split()
TESTS = '''MaterialChecks.java ParticleChecks.java SkinChecks.java PipelineChecks.java FabricContactsChecks.java
SpringChainChecks.java Layers131Checks.java HemMeshChecks.java Physics132Checks.java Moon132Checks.java
Prism134Checks.java Fx139Checks.java FxTimelineChecks.java FxPatchChecks.java glb_samples.py make_fixture.py
test_dynamic_bridge.py test_fx_material.py test_clipboard.py test_prism_batch.py test_prism_composite.py
test_fx_patch_gpu.py test_release.py fx-sample/base.png fx-sample/bound.fx.json fx-sample/look.json
fx-sample/model.glb fx-sample/particle-pack.zip fx-sample/particle.fxmat.json fx-sample/report.json fx-sample/surface.json'''.split()
EXTRA_TOOLS = '''jar-files.txt package_source.py package_fx_kit.py manta.py tideblade.py
mint/look.json mint/report.json mint/surface.json gold/look.json gold/report.json gold/surface.json'''.split()

# 二进制文件即使同名被替换也需要重新审查。测试资源包仅含说明和 sea_glass 底图。
BINARY = {
    ASSETS+'meshes/unity.glb': '5a4925b2ef08b9408ff8610df16a28ff28da7a2e0b548ebe785ba6124a387dbc',
    ASSETS+'meshes/unreal.glb': '3700fd063ce03a545403cd8334f8532d7f05b48839f559872652e739b36be10d',
    ASSETS+'textures/fx/sea_glass.png': '5776bacad143ad8dc6f9dcf84099adefa876d2b7cfea773d32e03d361f4c51b9',
    'tests/fx-sample/base.png': '5776bacad143ad8dc6f9dcf84099adefa876d2b7cfea773d32e03d361f4c51b9',
    'tests/fx-sample/model.glb': '2c609536342a7b8f022e6e9105c039ffda58195c845564622de3fd5c9d73d24f',
    'tests/fx-sample/particle-pack.zip': '88e6904503ea54ea73710017e97bf7368e24247a3ec52025811dfa46abbc7eb7',
}


def read_public(name):
    parts = name.split('/')
    if any(p in ('', '.', '..') or (p.startswith('.') and name != '.gitignore') for p in parts) or re.search(r'[\\:*?\[\]]', name):
        raise ValueError(f'清单路径无效：{name}')
    path = ROOT / name
    if path.resolve(strict=True) != path or not path.is_file():
        raise ValueError(f'不能发布链接或非普通文件：{name}')
    data = path.read_bytes()
    if name in BINARY:
        if sha256(data).hexdigest() != BINARY[name]:
            raise ValueError(f'样例内容已变更，请先复查来源：{name}')
    else:
        text = data.decode('utf-8')
        if '\x00' in text or path.suffix in ('.glb', '.png', '.zip'):
            raise ValueError(f'未审核的二进制文件：{name}')
        if name == 'gradle.properties':
            # 保留版本和构建参数，去掉仅适用于本机的 JDK 路径。
            data = re.sub(rb'(?m)^org\.gradle\.java\.installations\.paths=.*\n?', b'', data)
    return data


def collect():
    imports = read_public('tools/jar-files.txt').decode('utf-8').splitlines()
    if not imports:
        raise ValueError('模组工具清单为空')
    names = [*LEGAL, 'README.md', 'docs/prismweave.svg', '.gitignore', 'build.gradle', 'gradle.properties', 'settings.gradle']
    names.extend(JAVA+PACKAGE+n+'.java' for n in SOURCES)
    names.extend(RES+n for n in ['pack.mcmeta', 'prismweave.mixins.json', 'META-INF/neoforge.mods.toml'])
    names.extend(ASSETS+n for n in ASSET_FILES)
    names.extend(ASSETS+'shaders/'+n for n in SHADERS)
    names.extend('tests/'+n for n in TESTS)
    names.extend('tools/'+n for n in imports+EXTRA_TOOLS)
    if len(set(n.casefold() for n in names)) != len(names):
        raise ValueError('清单有重复路径')
    return {n: read_public(n) for n in sorted(names)}


def check_entries(archive, expected):
    names = [item.filename for item in archive.infolist() if not item.is_dir()]
    if len(set(names)) != len(names) or archive.testzip():
        raise ValueError('压缩包存在重复或损坏的文件')
    diff = set(names) ^ set(expected)
    if diff:
        raise ValueError(f'压缩包与清单不符：{sorted(diff)}')
    for name, data in expected.items():
        if data is not None and archive.read(name) != data:
            raise ValueError(f'压缩包内容不一致：{name}')


def verify_jar(path, files, version):
    expected = {n[len(RES):]: data for n, data in files.items() if n.startswith(RES)}
    expected.update({'META-INF/'+n: files[n] for n in LEGAL})
    for name in files['tools/jar-files.txt'].decode('utf-8').splitlines():
        expected['prismweave-import/'+name] = files['tools/'+name]
    toml = 'META-INF/neoforge.mods.toml'
    expected[toml] = expected['META-INF/MANIFEST.MF'] = None
    classes = {PACKAGE+n for n in SOURCES}
    with ZipFile(path) as jar:
        for name in jar.namelist():
            if name.endswith('.class') and name[:-6].split('$')[0] in classes:
                expected[name] = None
        for cls in classes:
            expected[cls+'.class'] = None
        check_entries(jar, expected)
        meta = jar.read(toml).decode('utf-8').splitlines()
        required = {'license="MIT"', f'version="{version}"', 'modId="prismweave"',
                    'config="prismweave.mixins.json"', 'authors="RLPFox"', 'displayName="棱光 PrismWeave"'}
        missing = required.difference(meta)
        if missing:
            raise ValueError(f'模组信息与发行配置不符：{sorted(missing)}')
    print(f'模组核对通过：{path}，{len(expected)} 个文件')


def release_version(properties):
    props = properties.decode('utf-8').splitlines()
    version, = [p.split('=', 1)[1] for p in props if p.startswith('mod_version=')]
    if not re.fullmatch(r'[a-zA-Z0-9._-]+', version) or 'mod_license=MIT' not in props or 'mod_id=prismweave' not in props:
        raise ValueError('请核对模组标识、版本号和 MIT 许可设置')
    return version


def release_stem(version):
    return f'PrismWeave-{version}'


def package(output, jar=None):
    files = collect()
    version = release_version(files['gradle.properties'])
    stem = release_stem(version)
    if jar is not None:
        if jar is True:
            jar = ROOT/'build'/'libs'/(stem+'.jar')
        if Path(jar).name != stem+'.jar':
            raise ValueError(f'发布文件名应为 {stem}.jar')
        verify_jar(jar, files, version)
    prefix = stem+'-source'
    output.mkdir(parents=True, exist_ok=True)
    dest = output / (prefix+'.zip')
    entries = {prefix+'/'+n: data for n, data in files.items()}
    with TemporaryDirectory(dir=output) as tmp:
        stage = Path(tmp) / dest.name
        with ZipFile(stage, 'x') as archive:
            for name, data in entries.items():
                # 固定顺序和日期，不带本机文件时间、权限或账户信息。
                info = ZipInfo(name)
                info.create_system = 3
                info.external_attr = 0o100644 << 16
                archive.writestr(info, data, compress_type=ZIP_DEFLATED)
        with ZipFile(stage) as archive:
            check_entries(archive, entries)
        stage.replace(dest)
    print(f'源码核对通过：{dest}，{len(entries)} 个文件')
    return dest


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--jar', type=Path, nargs='?', const=True, help='核对模组；省略路径时按当前版本查找 build/libs 中的 JAR')
    parser.add_argument('--output', type=Path, default=ROOT/'dist', help='源码包输出目录')
    args = parser.parse_args()
    package(args.output, args.jar)
