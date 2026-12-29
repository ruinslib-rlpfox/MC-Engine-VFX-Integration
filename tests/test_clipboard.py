"""从工程根目录运行 python3 -m unittest discover -s tests -p test_clipboard.py。"""
import unittest
from tools.convert_material_nodes import expressions, convert

TEXT = '''Begin Object Class=/Script/UnrealEd.MaterialGraphNode Name="MaterialGraphNode_0"
 Begin Object Class=/Script/Engine.MaterialExpressionMultiply Name="MaterialExpressionMultiply_0"
 End Object
 Begin Object Name="MaterialExpressionMultiply_0"
  A=(Expression="/Script/Engine.MaterialExpressionParticleColor'MaterialGraphNode_1.MaterialExpressionParticleColor_2'",Mask=1,MaskR=1,MaskG=1,MaskB=1)
  B=(Expression=MaterialExpressionScalarParameter'"MaterialExpressionScalarParameter_4"')
 End Object
End Object
Begin Object Name="MaterialExpressionParticleColor_2"
End Object
Begin Object Name="MaterialExpressionScalarParameter_4"
 ParameterName="Gain"
 DefaultValue=1.500000
End Object
'''
ROOT = 'MaterialExpressionMultiply_0'


class Clipboard(unittest.TestCase):
    def test_links(self):
        graph = convert(expressions(TEXT),ROOT)
        self.assertEqual(graph['Outputs']['EmissiveColor'],ROOT)
        a,b,c = graph['Nodes']
        self.assertEqual(c['Inputs'],[a['Id'],b['Id']])
        self.assertEqual(b['Default'],1.5)
        self.assertEqual(a['Op'],'ParticleColor')

    def test_mask(self):
        graph = convert(expressions(TEXT.replace('MaskG=1,MaskB=1','MaskB=0')),opacity=ROOT)
        self.assertEqual(graph['Nodes'][1]['Op'],'R')

    def test_function(self):
        text = '''Begin Object Name="MaterialExpressionFunctionInput_0"
 InputName="Strength"
 InputType=FunctionInput_Scalar
 PreviewValue=(X=0.7,Y=0,Z=0,W=0)
 bUsePreviewValueAsDefault=True
End Object
Begin Object Name="MaterialExpressionFunctionOutput_0"
 OutputName="Gain"
 A=(Expression=MaterialExpressionFunctionInput_0)
End Object'''
        graph = convert(expressions(text),function=True)
        self.assertEqual(graph['Nodes'][0]['Default'],0.7)
        self.assertEqual(graph['Outputs']['Gain'],graph['Nodes'][1]['Id'])
        self.assertEqual(graph['Nodes'][1]['Input'],graph['Nodes'][0]['Id'])

    def test_auto_import(self):
        from pathlib import Path
        from tempfile import TemporaryDirectory
        from tools.convert_material_nodes import FunctionImporter
        body = '''Begin Object Name="MaterialExpressionFunctionInput_0"
 InputName="Gain"
 Id=1234
End Object
Begin Object Name="MaterialExpressionFunctionOutput_0"
 OutputName="Raw"
 Id=abcd
 A=(Expression=MaterialExpressionFunctionInput_0)
End Object
Begin Object Name="MaterialExpressionFunctionOutput_1"
 OutputName="Inverse"
 Id=5678
 A=(Expression=MaterialExpressionOneMinus_0)
End Object
Begin Object Name="MaterialExpressionOneMinus_0"
 Input=(Expression=MaterialExpressionFunctionInput_0)
End Object'''
        call = '''Begin Object Name="MaterialExpressionMaterialFunctionCall_0"
 MaterialFunction="/Script/Engine.MaterialFunction'/Game/MF_X.MF_X'"
 FunctionInputs(0)=(ExpressionInputId=1234,Input=(Expression=MaterialExpressionConstant_0))
 FunctionOutputs(1)=(ExpressionOutputId=abcd)
End Object
Begin Object Name="MaterialExpressionConstant_0"
 R=0.4
End Object
Begin Object Name="MaterialExpressionAdd_0"
 A=(Expression=MaterialExpressionMaterialFunctionCall_0,OutputIndex=1)
 B=(Expression=MaterialExpressionMaterialFunctionCall_0)
End Object'''
        wrap = call + '''
Begin Object Name="MaterialExpressionFunctionOutput_0"
 A=(Expression=MaterialExpressionAdd_0)
End Object'''
        with TemporaryDirectory() as folder:
            root = Path(folder) / 'Game'
            root.mkdir()
            (root/'MF_X.txt').write_text(body,encoding='utf8')
            (root/'MF_Wrap.txt').write_text(wrap,encoding='utf8')
            loader = FunctionImporter(folder)
            loader.load('/Game/MF_Wrap.MF_Wrap')
            self.assertEqual(len(loader.definitions),2)
            graph = loader.definitions['/Game/MF_Wrap']
            calls = [n for n in graph['Nodes'] if n['Op']=='FunctionCall']
            self.assertEqual([c['Output'] for c in calls],['Raw','Raw'])
            self.assertEqual(calls[0]['Inputs'],{'Gain':'MaterialExpressionConstant_0'})
            direct = convert(expressions(call.replace('ExpressionOutputId=abcd','ExpressionOutputId=5678')),
                             'MaterialExpressionMaterialFunctionCall_0:1', importer=loader)
            self.assertEqual(direct['Nodes'][-1]['Output'],'Inverse')
            self.assertEqual(direct['Outputs']['EmissiveColor'],direct['Nodes'][-1]['Id'])
            with self.assertRaises(ValueError): loader.load('/Game/../MF_X')
            with self.assertRaises(ValueError): loader.load('/Game/Missing')
            with self.assertRaises(ValueError):
                convert(expressions(call.replace('1234','1111')),'MaterialExpressionAdd_0',importer=loader)
            (root/'MF_X.txt').write_text(wrap,encoding='utf8')
            with self.assertRaisesRegex(ValueError,'递归'):
                FunctionImporter(folder).load('/Game/MF_X')

    def test_bad_refs(self):
        with self.assertRaises(ValueError):
            convert(expressions(TEXT.replace('MaterialExpressionParticleColor_2',ROOT,1)),ROOT)
        with self.assertRaises(ValueError):
            convert(expressions(TEXT.replace('MaterialExpressionParticleColor_2','MaterialExpressionTime_5',1)),ROOT)
        with self.assertRaises(ValueError):
            expressions(TEXT[:-20])
