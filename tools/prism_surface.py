"""UE 实例 / Unity Standard、URP、HDRP / 编辑器快照 → 棱光线性材质。"""
from __future__ import annotations
import json, math, re
from pathlib import Path


def check(cond, message):
    if not cond:
        raise ValueError(message)


def number(value, label, low=0, high=1):
    check(type(value) in (float, int) and math.isfinite(value) and low <= value <= high,
          f'{label} 必须在 {low} 到 {high} 之间')
    return value


def vector(data, size, label, low=0, high=1):
    check(isinstance(data, list) and len(data) == size, f'{label} 需要 {size} 个分量')
    return [number(x, label, low, high) for x in data]


def unique(pairs):
    result = {}
    for name, value in pairs:
        check(name not in result, f'字段重复：{name}')
        result[name] = value
    return result


def read_json(path):
    check(path.stat().st_size <= 2**20, '材质参数文件最多 1 MiB')
    return json.loads(path.read_text('utf-8-sig'), object_pairs_hook=unique,
                      parse_constant=lambda x: check(False, '无效数字：'+x))


def normalize(s):
    return re.sub(r'[ _-]', '', s.lower())


def to_linear(x):
    return x / 12.92 if x <= .04045 else ((x + .055) / 1.055) ** 2.4


def safe_file(folder, name):
    check(isinstance(name, str) and name and not Path(name).is_absolute(), '贴图应为相对路径')
    p = (folder / name).resolve()
    check(p.is_relative_to(folder.resolve()) and p.is_file(), f'找不到目录内的贴图：{name}')
    check(p.stat().st_size <= 64*1024*1024, '单张源贴图不能超过 64 MiB')
    return p


def ue_snapshot(data, name, files):
    p = data.get('Properties', data)
    overrides = p.get('BasePropertyOverrides', {})
    blend = str(p.get('BlendMode', overrides.get('BlendMode', 'additive'))).lower().replace('eblendmode::', '').replace('blend_', '')
    out = dict(format='Prism.Surface/1', engine='UE', name=name, blend=blend,
               lighting=p.get('LightingMode', 'lit' if blend == 'opaque' else 'unlit'),
               colors='linear', scalars=[], vectors=[], textures=[])
    for kind, key in [('Scalar', 'scalars'), ('Vector', 'vectors'), ('Texture', 'textures')]:
        for item in p.get(kind+'ParameterValues', []):
            label = item.get('ParameterInfo', {}).get('Name', item.get('ParameterName'))
            value = item['ParameterValue']
            if key == 'vectors':
                value = [value['R'], value['G'], value['B'], value.get('A', 1)]
            elif key == 'textures':
                ref = value['ObjectPath'] if isinstance(value, dict) else value
                value = files.get(ref, files.get(label, ref))
            out[key].append(dict(name=label, value=value))
    for label in ('OpacityMaskClipValue','BlockLightRadius','BlockLightStrength'):
        if label in p or label in overrides:
            out['scalars'].append(dict(name=label, value=p.get(label, overrides.get(label))))
    check(not p.get('Graph'), '已有棱光节点图请直接拖入工作台，避免烘焙时丢失节点')
    return out


def unity_mat(path, files):
    # 仅解析保存属性；不加载工程、脚本或任意外部对象。GUID 要用显式贴图表解析。
    try:
        import yaml
    except ImportError:
        raise ValueError('读取 .mat 需要 PyYAML，也可在 Unity 导出 JSON')
    check(path.stat().st_size < 2**20, '.mat 参数文件最多 1 MiB')
    src = path.read_text('utf-8-sig')
    check('--- !u!21 ' in src and src.count('---') == 1, '需要单个文本序列化的 Unity 材质')
    src = '\n'.join(line for line in src.splitlines() if not line.startswith(('%', '---')))
    check(not any(isinstance(t, (yaml.tokens.AliasToken, yaml.tokens.AnchorToken, yaml.tokens.TagToken)) for t in yaml.scan(src)), '不支持 YAML 引用或标签')
    class Strict(yaml.SafeLoader):
        def construct_mapping(self, node, deep=False):
            return unique(self.construct_pairs(node, deep=deep))
    try:
        m = yaml.load(src, Loader=Strict)['Material']
    except yaml.YAMLError as e:
        raise ValueError('Unity 材质序列化格式错误') from e
    props = m['m_SavedProperties']; scalars=[]; vectors=[]; textures=[]
    for key in ('m_Floats', 'm_Ints', 'm_Colors', 'm_TexEnvs'):
        for entry in props.get(key, []):
            for label, v in entry.items():
                if key == 'm_Colors':
                    vectors.append(dict(name=label, value=[v[c] for c in 'rgba']))
                elif key == 'm_TexEnvs':
                    ref = v.get('m_Texture', {})
                    if not ref.get('fileID'): continue
                    file = files.get(ref.get('guid'), files.get(label))
                    check(file, f'请在贴图表指定 {label} 或 GUID {ref.get("guid")} 对应的图片')
                    textures.append(dict(name=label, value=file, scale=[v['m_Scale'][c] for c in 'xy'], offset=[v['m_Offset'][c] for c in 'xy']))
                else:
                    scalars.append(dict(name=label, value=v))
    return dict(format='Prism.Surface/1', name=m['m_Name'], engine='Unity', colors='srgb',
                lighting='lit', scalars=scalars, vectors=vectors, textures=textures,
                notes=['文本 .mat 未执行 Shader Graph；颜色按 sRGB 转换，建议在编辑器导出以保留有效开关。'])


def snapshot(path, files):
    if path.suffix.lower()=='.mat': return unity_mat(path, files)
    data=read_json(path)
    if isinstance(data,list) and len(data)==1: data=data[0]
    check(isinstance(data,dict),'材质文件应为对象')
    if data.get('format')=='Prism.Surface/1': return data
    if data.get('format')=='Prism.UnityParticle/1':
        return dict(format='Prism.Surface/1',name=path.stem,engine='Unity',lighting='unlit',blend=data['blend'],colors='linear',
                    vectors=[dict(name='_BaseColor',value=data['color'])],scalars=[dict(name=k,value=data[k]) for k in ('intensity','opacity','falloff')])
    if any(k in data for k in ('Properties','VectorParameterValues','ScalarParameterValues','TextureParameterValues')):
        return ue_snapshot(data,path.stem,files)
    raise ValueError('需要 UE 材质实例、Unity 材质或 Prism.Surface/1 快照')


class Surface:
    def __init__(self, raw, base, files):
        self.base=base; self.name=raw['name']; self.engine=raw['engine']; self.notes=list(raw.get('notes',[]))
        check(isinstance(self.name,str) and self.name.strip() and len(self.name)<=128,'材质名称无效')
        check(self.engine in ('UE','Unity'),'引擎必须是 UE 或 Unity')
        check(raw.get('format')=='Prism.Surface/1','需要 Prism.Surface/1')
        check(all(isinstance(x,str) and len(x)<=256 for x in self.notes),'备注过长')
        self.unity=self.engine=='Unity'; self.srgb=raw.get('colors','linear')=='srgb'
        check(raw.get('colors','linear') in ('linear','srgb'),'颜色空间应为 srgb 或 linear')
        self.lighting=raw.get('lighting','lit').lower();check(self.lighting in ('lit','unlit'),'光照模式需要 lit 或 unlit')
        self.used={}; self.maps={};self.uv={}
        def table(kind):
            items=raw.get(kind,[]);check(isinstance(items,list) and len(items)<=256,kind+' 项数无效')
            return unique((normalize(entry['name']),entry) for entry in items)
        s,v,m=[table(x) for x in ('scalars','vectors','textures')]
        def take(table, names):
            for name in names.split():
                k=normalize(name)
                if k in table:
                    item=table.pop(k);self.used[item['name']]=names.split()[0];return item
        def val(names, default, lo=0, hi=1):
            entry=take(s,names);return number(entry['value'] if entry else default,names,lo,hi)
        def color(names, default):
            entry=take(v,names)
            if not entry:return default
            a=vector(entry['value'],4,names,0,64);number(a[3],names+' alpha')
            if self.srgb:a[:3]=[to_linear(x) for x in a[:3]]
            return a
        self.color=color('BaseColor Color TintColor Tint AlbedoColor',[1,1,1,1]);self.opacity=val('Opacity Alpha',1)
        self.emission=color('EmissiveColor EmissionColor GlowColor',[0,0,0,1]);self.gain=val('EmissiveIntensity EmissiveStrength Intensity EmissionStrength',1,0,256)
        self.falloff=val('Falloff',4,.01,64);self.fade=val('DepthFadeDistance',0,0,10000)
        if self.unity:self.fade=val('SoftParticlesFarFadeDistance',self.fade*.01,0,100)*100
        self.cutoff=val('OpacityMaskClipValue Cutoff AlphaCutoff',.5);self.metal=val('Metallic Metalness',0)
        self.smooth=val('Smoothness Glossiness',.5);self.rough=val('Roughness',1-self.smooth)
        self.smoothScale=val('GlossMapScale SmoothnessScale',self.smooth if 'smoothness' in [normalize(k) for k in self.used] else 1)
        self.hdrpRange={key:(val(key+'RemapMin',0),val(key+'RemapMax',1)) for key in ('Metallic','Smoothness','AO')}
        self.normalScale=val('NormalStrength BumpScale NormalScale',1,-64,64)
        self.ao=val('OcclusionStrength AOStrength',1);self.ior=val('IOR RefractionIndex',1.5,1,2.5)
        self.transmission=val('Transmission',0);self.coat=val('ClearCoat ClearCoatMask',0)
        self.coatRough=val('ClearCoatRoughness',1-val('ClearCoatSmoothness',1))
        self.lightRadius=val('BlockLightRadius',0,0,6);self.lightStrength=val('BlockLightStrength',1,0,4)
        self.tiling=[val('UTiling',1,.01,128),val('VTiling',1,.01,128)]
        self.offset=[val('UOffset',0,-128,128),val('VOffset',0,-128,128)]
        self.scroll=[val('UScroll',0,-64,64),val('VScroll',0,-64,64)]
        cols,rows=val('SheetColumns',1,1,64),val('SheetRows',1,1,64)
        self.sheet=[cols,rows,val('SheetFrames',cols*rows,1,cols*rows),val('SheetFPS',0,0,240)]
        check(all(x==int(x) for x in self.sheet[:3]),'序列图行、列、帧数必须是整数')
        self.flip=raw.get('normalY','up' if self.unity else 'down')=='down'
        check(raw.get('normalY','up') in ('up','down'),'normalY 必须为 up 或 down')
        blend=raw.get('blend')
        if not blend:
            mode=val('Mode',0,0,6);surface=val('Surface SurfaceType',0);clip=val('AlphaClip AlphaCutoffEnable',0)
            blend='masked' if clip or mode==1 else 'additive' if val('Blend',0,0,3)==2 or mode==4 else 'translucent' if surface or mode>=2 else 'opaque'
        self.blend={'alpha':'translucent','cutout':'masked','transparent':'translucent'}.get(blend,blend)
        check(self.blend in ('opaque','translucent','masked','additive'),'无法识别混合方式：'+str(blend))
        for semantic,aliases in dict(base='BaseMap BaseColorMap BaseColorTexture Albedo AlbedoTexture MainTex ParticleTexture Texture BaseColor Diffuse',
                emission='EmissiveTexture EmissionMap EmissiveColorMap Emissive',normal='NormalTexture NormalMap BumpMap Normal',
                orm='ORM ORMTexture OcclusionRoughnessMetallic',hdrp='MaskMap',unity='MetallicGlossMap',
                ao='OcclusionMap AmbientOcclusion AO AOTexture',rough='RoughnessMap RoughnessTexture Roughness',metal='MetallicMap MetallicTexture Metallic',
                opacity='OpacityTexture OpacityMap OpacityMask').items():
            entry=take(m,aliases)
            if not entry:continue
            ref=entry['value'];path=safe_file(base,files.get(entry['name'],files.get(ref,ref)))
            self.maps[semantic]=path
            sc=vector(entry.get('scale',self.tiling),2,'缩放',.01,128);off=vector(entry.get('offset',self.offset),2,'偏移',-128,128)
            if self.unity:
                # Unity UV 原点在左下，运行时和 glTF 均为左上。
                off[1]=1-sc[1]-off[1];number(off[1],'转换后的偏移',-128,128)
            self.uv[semantic]=(sc,off)
        if self.unity:self.scroll[1]*=-1
        check(sum(k in self.maps for k in ('orm','hdrp','unity'))<=1,'不能同时指定多种通道打包方式')
        self.ignored=[e['name'] for table in (s,v,m) for e in table.values()]
        if self.ignored:self.notes.append('未映射参数见报告：'+', '.join(self.ignored)[:160])
        if self.blend=='opaque':self.notes.append('不透明材质在粒子上按遮罩近似；模型保留不透明。')
        if self.blend=='additive':self.notes.append('模型没有加色混合，改用自发光和透明度近似。')
        if self.blend in ('translucent','additive') and not self.transmission:self.notes.append('模型预览对普通透明面使用裁切近似；粒子保留原混合。')
        if any(k in self.maps for k in ('normal','orm','hdrp','unity','rough','metal','ao')):self.notes.append('法线和物理表面通道仅用于模型，不应用到粒子。')
        if self.sheet[0]*self.sheet[1]>1 or any(self.scroll):self.notes.append('序列图和滚动只用于粒子；模型使用静态 UV。')
        self.notes.append('使用参数和贴图转换，不执行源引擎的着色器。')

    def particle(self, texture, kind):
        color=self.color[:];emission=self.emission[:];gain=self.gain
        if self.lighting=='unlit' and max(emission[:3])>0:
            color[:3]=emission[:3];color[3]*=emission[3]
        elif self.lighting=='lit' and 'emission' in self.maps:
            self.notes.append('粒子仅有一个纹理槽，受光模式用常量自发光；模型可使用独立自发光贴图。')
        if self.lighting=='lit' and max(emission[:3])>0:self.notes.append('受光粒子的常量自发光不乘粒子颜色。')
        def rgba(a):return dict(zip('RGBA',vector(a,4,'粒子颜色',0,64)))
        vectors={'BaseColor' if self.lighting=='lit' else 'TintColor':rgba(color)}
        if self.lighting=='lit':vectors['EmissiveColor']=rgba(emission)
        scalars=dict(Opacity=self.opacity,EmissiveIntensity=gain,Falloff=self.falloff,DepthFadeDistance=self.fade)
        blend='masked' if self.blend=='opaque' else self.blend
        if blend=='masked':scalars['OpacityMaskClipValue']=self.cutoff
        if texture:
            scale,offset=self.uv[kind]
            scalars.update(UTiling=scale[0],VTiling=scale[1],UOffset=offset[0],VOffset=offset[1],UScroll=self.scroll[0],VScroll=self.scroll[1])
            scalars.update(zip(('SheetColumns','SheetRows','SheetFrames','SheetFPS'),self.sheet))
        else:check(not any(self.scroll) and self.sheet[0]*self.sheet[1]==1,'没有可用于序列图或滚动的主贴图')
        def params(d):return [{'ParameterName':k,'ParameterValue':v} for k,v in d.items()]
        material=dict(LightingMode=self.lighting,BlendMode=blend,ScalarParameterValues=params(scalars),VectorParameterValues=params(vectors),
                      BlockLightRadius=self.lightRadius,BlockLightStrength=self.lightStrength)
        if texture:material['TextureParameterValues']=params({'ParticleTexture':texture})
        return dict(format='Prism.FxMaterial/1',engine=self.engine,name=self.name,material=material,notes=self.notes[:32])
