"""使用转换样本的实际图片，在临时目录验证两个来源和错误回滚。"""
import json, sys, tempfile, unittest, zipfile
from pathlib import Path
from PIL import Image
sys.path.insert(0,str(Path(__file__).resolve().parents[1]/'tools'))
import prism_material as bridge
from prism_sequence import combine


class BridgeChecks(unittest.TestCase):
    def setUp(self):
        self.temp=tempfile.TemporaryDirectory();self.addCleanup(self.temp.cleanup);self.root=Path(self.temp.name)
        self.source=Path('tests/fx-sample/base.png');self.glb=Path('tests/fx-sample/model.glb')
        self.input=self.root/'material.json';self.out=self.root/'converted'
        with Image.open(self.source) as im:
            im=im.convert('RGBA').crop((0,0,12,8));self.pixel=im.getpixel((0,0))
            im.putalpha(im.getchannel('R'));im.save(self.root/'map.png')
    def configure(self,engine='Unity',textures=(),scalars=(),extra=None):
        spec=dict(format='Prism.Surface/1',name='验证',engine=engine,lighting='lit',blend='masked',
                  textures=[dict(name=k,value='map.png') for k in textures],scalars=[dict(name=k,value=v) for k,v in scalars])
        if extra:spec.update(extra)
        self.input.write_bytes(bridge.encode(spec))
    def run_bridge(self,*args):
        return bridge.convert(bridge.parser().parse_args([str(self.input),str(self.out),*map(str,args)]))
    def read(self,name):return bridge.read_json(self.out/name)
    def test_ue_normal_orm_glb(self):
        self.configure('UE',['BaseColorTexture','Normal','ORM'],[('EmissiveIntensity',4),('ClearCoat',.25),('UTiling',2)],
                       dict(vectors=[dict(name='EmissiveColor',value=[1,.2,.3,1])]))
        self.run_bridge('--strict','--glb',self.glb,'--slot','1','--emitter','tools/unity_emitter.json')
        before,blob=bridge.read_glb(self.glb);after,merged=bridge.read_glb(self.out/'model.glb')
        self.assertEqual(blob,merged[:len(blob)])
        for key in ('accessors','nodes','meshes','animations','skins'):self.assertEqual(before[key],after[key])
        self.assertEqual(before['materials'][0],after['materials'][0]);m=after['materials'][1]
        self.assertEqual(m['alphaMode'],'MASK');self.assertEqual(m['extensions']['KHR_materials_emissive_strength']['emissiveStrength'],4)
        self.assertEqual(m['occlusionTexture'],dict(m['pbrMetallicRoughness']['metallicRoughnessTexture'],strength=1))
        with Image.open(self.out/'normal.png') as im:self.assertEqual(im.getpixel((0,0))[1],255-self.pixel[1])
        with Image.open(self.out/'orm.png') as im:self.assertEqual(im.getpixel((0,0)),self.pixel[:3])
        seq=self.read('bound.fx.json');self.assertEqual(seq['tracks'][0]['material']['engine'],'UE')
        self.assertEqual(seq['tracks'][0]['emitter']['format'],'Prism.UnityEmitter/1')
        with zipfile.ZipFile(self.out/'particle-pack.zip') as z:
            self.assertIsNone(z.testzip());self.assertIn('assets/'+self.read('report.json')['sprite'].replace(':','/'),z.namelist())
    def test_urp_smoothness_alpha_and_uv(self):
        self.configure(textures=['_BaseMap','_MetallicGlossMap','_OcclusionMap'],scalars=[('_Smoothness',.6),('SheetRows',2),('SheetColumns',3),('VScroll',.4),('VTiling',2),('VOffset',.2)])
        self.run_bridge('--strict');r,g,b,_=self.pixel
        with Image.open(self.out/'orm.png') as im:self.assertEqual(im.getpixel((0,0)),(g,round(255-r*.6),r))
        params={e['ParameterName']:e['ParameterValue'] for e in self.read('particle.fxmat.json')['material']['ScalarParameterValues']}
        self.assertAlmostEqual(params['VOffset'],-1.2);self.assertEqual(params['VScroll'],-.4);self.assertEqual(params['SheetFrames'],6)
    def test_hdrp(self):
        self.configure(textures=['_MaskMap'],scalars=[('_SmoothnessRemapMin',.5),('_AORemapMax',.5),('_MetallicRemapMin',.1)])
        self.run_bridge('--strict');r,g,b,_=self.pixel
        with Image.open(self.out/'orm.png') as im:self.assertEqual(im.getpixel((0,0)),(round(g*.5),255-round(127.5+r*.5),round(25.5+r*.9)))
    def test_unity_mat(self):
        self.input=self.root/'test.mat'
        self.input.write_text('''%YAML 1.1
%TAG !u! tag:unity3d.com,2011:
--- !u!21 &2100000
Material:
  m_Name: Example
  m_SavedProperties:
    m_TexEnvs:
    - _BaseMap:
        m_Texture: {fileID: 2800000, guid: aabbcc, type: 3}
        m_Scale: {x: 1, y: 1}
        m_Offset: {x: 0, y: 0}
    m_Floats:
    - _Metallic: 0.25
    - _Smoothness: 0.6
    - _Surface: 1
    m_Colors:
    - _BaseColor: {r: 0.5, g: 0, b: 1, a: 0.7}
''',encoding='utf8')
        with self.assertRaises(ValueError):self.run_bridge()
        files=self.root/'files.json';files.write_bytes(bridge.encode({'aabbcc':'map.png'}))
        report=self.run_bridge('--files',files);self.assertEqual(report['blend'],'translucent')
        pbr=self.read('surface.json')['material']['pbrMetallicRoughness'];self.assertAlmostEqual(pbr['roughnessFactor'],.4)
        self.assertAlmostEqual(pbr['baseColorFactor'][0],.21404114);self.assertEqual(pbr['baseColorFactor'][3],.7)
    def test_failure_preserves_input(self):
        for v in [dict(scalars=[dict(name='Metallic',value=2)]),dict(textures=[dict(name='BaseMap',value=str(self.source.resolve()))]),
                  dict(scalars=[dict(name='Unknown',value=1)]),dict(scalars=[dict(name='Opacity',value=1),dict(name='_opacity',value=.5)]),
                  dict(textures=[dict(name='BaseMap',value='map.png')],scalars=[dict(name='SheetColumns',value=5)])]:
            self.configure(extra=v);saved=self.input.read_bytes()
            with self.assertRaises(ValueError):self.run_bridge('--strict')
            self.assertFalse(self.out.exists());self.assertEqual(self.input.read_bytes(),saved)
        self.configure();self.run_bridge();old=self.read('report.json')
        with self.assertRaises(ValueError):self.run_bridge()
        self.assertEqual(old,self.read('report.json'))
    def test_crossfire(self):
        self.assertEqual(combine(Path('tools/crossfire.tracks.json')),bridge.read_json(Path('tools/crossfire.fx.json')))
        for name,out in [('unity','mint'),('unreal','gold')]:
            self.input=Path('tools/'+name+'_surface.json');self.out=self.root/out;self.run_bridge('--strict')
            self.assertEqual(self.read('particle.fxmat.json'),bridge.read_json(Path('tools',out,'particle.fxmat.json')))


if __name__=='__main__':unittest.main(verbosity=2)
