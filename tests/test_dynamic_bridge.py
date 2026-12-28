"""运行：python tests/test_dynamic_bridge.py。全部样例可在干净源码目录内重建。"""
import unittest, tempfile, json, sys
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parents[1]/'tools'))
from prism_material import convert,parser
from prism_dynamic import documents,unity,unreal
from make_relay import build

from make_showcase import generate
from make_fixture import generate as fixture

root=Path('tools')


class Bridge(unittest.TestCase):
    def setUp(self):
        tmp=tempfile.TemporaryDirectory();self.addCleanup(tmp.cleanup);self.dir=Path(tmp.name)
    def scene(self,change):
        values=documents(root/'pulse.shadergraph');change(values);path=self.dir/'edit.shadergraph'
        path.write_text('\n\n'.join(json.dumps(v) for v in values.values()));return path
    def test_relay(self):
        self.assertEqual(build(root),json.loads((root/'relay.fx.json').read_text()))
    def test_strict(self):
        with self.assertRaisesRegex(ValueError,'严格模式'):unreal(root/'energy.t3d',None,None,True)
        graph,notes,unused=unity(root/'pulse.shadergraph',True)
        self.assertTrue({'SinRadians','Abs','Add'}<={n['Op'] for n in graph['Nodes']});self.assertEqual(unused,[])
    def test_cycle(self):
        def change(o):o['pulse']['m_Edges'][0]['m_OutputSlot']={'m_Node':{'m_Id':'gain'},'m_SlotId':2}
        with self.assertRaisesRegex(ValueError,'循环'):unity(self.scene(change))
    def test_custom(self):
        path=self.scene(lambda o:o['abs'].update(m_Type='UnityEditor.ShaderGraph.CustomFunctionNode'))
        with self.assertRaisesRegex(ValueError,'CustomFunctionNode'):unity(path)
    def test_noise(self):
        def change(o):
            o['gain']['m_Type']='UnityEditor.ShaderGraph.SimpleNoiseNode'
            o['pulse']['m_Edges']=o['pulse']['m_Edges'][-1:];o['s5']['m_Value']=4.0
        path=self.scene(change);graph,notes,unused=unity(path)
        self.assertEqual(set(unused),{'clock','abs'});self.assertIn('Noise',[n['Op'] for n in graph['Nodes']]);self.assertTrue(notes)
        with self.assertRaisesRegex(ValueError,'严格模式'):unity(path,True)
    def test_texture(self):
        from zipfile import ZipFile
        from PIL import Image
        def change(o):
            o['gain']['m_Type']='UnityEditor.ShaderGraph.SampleTexture2DNode'
            o['pulse']['m_Edges']=o['pulse']['m_Edges'][-1:]
            for s,name in zip(o['gain']['m_Slots'],['Texture','UV','RGBA']):o[s['m_Id']]['m_DisplayName']=name
        path=self.scene(change);dest=self.dir/'image';im=self.dir/'sample.png';Image.new('RGBA',(8,8),(200,75,150,180)).save(im)
        args=parser().parse_args([str(path),str(dest)])
        with self.assertRaisesRegex(ValueError,'--texture'):convert(args)
        args.texture=im;report=convert(args);self.assertIn('TextureSample',report['operations'])
        m=json.loads((dest/'particle.fxmat.json').read_bytes())['material'];name=m['TextureParameterValues'][0]['ParameterValue']
        with ZipFile(dest/'particle-pack.zip') as z:self.assertIn('assets/'+name.replace(':','/'),z.namelist())
    def test_output(self):
        path=self.scene(lambda o:o['out'].update(m_SerializedDescriptor='SurfaceDescription.Alpha'))
        self.assertEqual(set(unity(path)[0]['Outputs']),{'Opacity'})
    def test_missing_edge(self):
        def change(o):o['pulse']['m_Edges'][0]['m_OutputSlot']['m_Node']['m_Id']='missing'
        with self.assertRaisesRegex(ValueError,'悬空'):unity(self.scene(change))
    def test_showcase(self):
        dest=self.dir/'showcase';generate(dest)
        for item in ['slash.fx.json','tide/look.json','tide/bound.fx.json','tide/particle.fxmat.json']:
            self.assertEqual((dest/item).read_bytes(),(root/item).read_bytes())
        for name,op in [('slash.fx.json','RotateUV'),('tide/bound.fx.json','Diamond')]:
            fx=json.loads((dest/name).read_bytes())['tracks'][0]['material']
            self.assertEqual(fx['engine'],'棱光')
            nodes=fx['material']['Graph']['Nodes'];self.assertLessEqual(len(nodes),32)
            self.assertTrue({'Time',op} <= {n['Op'] for n in nodes})
    def test_fixture(self):
        from zipfile import ZipFile
        from PIL import Image
        from prism_material import read_glb
        from io import BytesIO
        dest=self.dir/'sample';fixture(dest)
        saved=Path('tests/fx-sample')
        with Image.open('src/main/resources/assets/prismweave/textures/fx/sea_glass.png') as source:
            pixels=source.convert('RGBA').tobytes()
        for folder in [saved,dest]:
            doc,blob=read_glb(folder/'model.glb');self.assertEqual(len(doc['images']),1)
            view=doc['bufferViews'][doc['images'][0]['bufferView']];start=view['byteOffset']
            data=(folder/'base.png').read_bytes();self.assertEqual(blob[start:start+view['byteLength']],data)
            with Image.open(BytesIO(data)) as im:self.assertEqual(im.convert('RGBA').tobytes(),pixels)
            sprite=json.loads((folder/'report.json').read_bytes())['sprite']
            with ZipFile(folder/'particle-pack.zip') as pack:
                entry='assets/'+sprite.replace(':','/')
                self.assertEqual(sorted(pack.namelist()),[entry,'pack.mcmeta'])
                self.assertEqual(pack.read(entry),data)


if __name__=='__main__':unittest.main(verbosity=2)
