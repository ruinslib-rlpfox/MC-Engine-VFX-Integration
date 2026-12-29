"""棱光材质桥：生成可拖入的轨道材质、资源包、GLB 和转换报告。"""
from __future__ import annotations
import argparse, hashlib, io, json, struct, subprocess, tempfile, zipfile
from pathlib import Path
from PIL import Image, ImageChops, ImageOps
from prism_surface import Surface, check, read_json, snapshot, unique


def encode(value):
    return json.dumps(value, ensure_ascii=False, allow_nan=False, indent=2).encode('utf-8')


def png(image):
    stream=io.BytesIO();image.save(stream,'PNG');return stream.getvalue()


def image(path):
    with Image.open(path) as source:
        check(source.format in ('PNG','JPEG','TGA','WEBP','BMP','TIFF') and max(source.size)<=4096,
              f'{path.name}：请提供边长不超过 4096 的常规贴图')
        return source.convert('RGBA')


def same_uv(s, names):
    check(all(s.uv[k]==s.uv[names[0]] for k in names),'合并通道需要相同的 UV 缩放与偏移：'+str(names))


def bake(s):
    maps={};uv={}
    for k in ('base','emission','normal'):
        if k in s.maps:
            im=image(s.maps[k]);uv[k]=s.uv[k]
            if k=='normal' and s.flip:
                r,g,b,a=im.split();im=Image.merge('RGBA',(r,ImageOps.invert(g),b,a));s.notes.append('法线绿通道已翻转为 glTF 朝向。')
            maps[k]=im
    if 'opacity' in s.maps:
        alpha=image(s.maps['opacity']).getchannel('R')
        if 'base' not in maps:
            maps['base']=Image.new('RGBA',alpha.size,'white');uv['base']=s.uv['base']=s.uv['opacity']
        same_uv(s,['base','opacity']);base=maps['base']
        alpha=alpha.resize(base.size,Image.Resampling.BILINEAR)
        base.putalpha(ImageChops.multiply(base.getchannel('A'),alpha))
    channels=[k for k in ('orm','unity','hdrp','ao','rough','metal') if k in s.maps]
    if channels:
        same_uv(s,channels);uv['orm']=s.uv[channels[0]]
        def chan(kind,key):return image(s.maps[kind]).getchannel(key)
        ao=rough=metal=None
        if 'orm' in channels:
            ao,rough,metal,_=image(s.maps['orm']).split()
        if 'unity' in channels or 'hdrp' in channels:
            hdrp='hdrp' in channels
            metal,green,_,smooth=image(s.maps['hdrp' if hdrp else 'unity']).split()
            if hdrp:
                def remap(band,label):
                    low,high=s.hdrpRange[label]
                    return band.point([round(low*255+i*(high-low)) for i in range(256)])
                ao=remap(green,'AO');metal=remap(metal,'Metallic');smooth=remap(smooth,'Smoothness')
            scale=1 if hdrp else s.smoothScale
            rough=smooth.point([round(255-i*scale) for i in range(256)])
            s.notes.append('Unity 光滑度 A 已反转为粗糙度 G；金属度 R 移至 B。')
            if hdrp:s.notes.append('HDRP G 遮蔽、R 金属度、A 光滑度已应用通道重映射；B 细节遮罩不转入。')
        if 'ao' in channels:ao=chan('ao','G' if s.unity else 'R')
        if 'rough' in channels:rough=chan('rough','R')
        if 'metal' in channels:metal=chan('metal','R')
        bands=[ao,rough,metal];size=max((x.size for x in bands if x is not None),key=lambda q:q[0]*q[1])
        if any(x is not None and x.size!=size for x in bands):s.notes.append('不同尺寸的表面通道已双线性缩放到最大通道的尺寸。')
        # 缺失通道用白色，中性值由 GLB 的 factor 给出，避免重复乘金属度和粗糙度。
        maps['orm']=Image.merge('RGB',tuple(x.resize(size,Image.Resampling.BILINEAR) if x is not None else Image.new('L',size,255) for x in bands))
        if rough is not None:s.rough=1
        if metal is not None:s.metal=1
    return maps,uv


def build_material(s, uv, links):
    used=set()
    def mapped(name):
        desc={'index':links[name]};sc,off=uv[name]
        if sc!=[1,1] or off!=[0,0]:
            used.add('KHR_texture_transform');desc['extensions']={'KHR_texture_transform':dict(scale=sc,offset=off)}
        return desc
    def unit(x):return min(1.,max(0.,x))
    if max(s.color[:3])>1:s.notes.append('模型底色限制在 0 到 1；粒子保留高亮颜色。')
    pbr=dict(baseColorFactor=[unit(x) for x in s.color[:3]]+[s.color[3]*s.opacity],metallicFactor=s.metal,roughnessFactor=s.rough)
    m=dict(name=s.name,pbrMetallicRoughness=pbr,alphaMode={'opaque':'OPAQUE','masked':'MASK','additive':'BLEND','translucent':'BLEND'}[s.blend],
           extras=dict(prismPacking='gltf',prismFlipNormalY=False))
    if s.transmission:
        # 玻璃透射由 KHR_materials_transmission 决定，不能再走透明裁切而把玻璃完全丢弃。
        m['alphaMode']='OPAQUE';pbr['baseColorFactor'][3]=1
    if m['alphaMode']=='MASK':m['alphaCutoff']=s.cutoff
    if 'base' in links:pbr['baseColorTexture']=mapped('base')
    if 'normal' in links:m['normalTexture']=dict(mapped('normal'),scale=s.normalScale)
    if 'orm' in links:
        pbr['metallicRoughnessTexture']=mapped('orm');m['occlusionTexture']=dict(mapped('orm'),strength=s.ao)
    if 'emission' in links:m['emissiveTexture']=mapped('emission')
    ext={};glow=[x*s.gain for x in s.emission[:3]]
    if 'emission' in links and not any(glow):s.notes.append('自发光贴图的发光颜色为黑色，模型上不会发光。')
    strength=max(1,max(glow));check(strength<=4096,'模型自发光强度超过 4096')
    m['emissiveFactor']=[x/strength for x in glow]
    if strength>1:ext['KHR_materials_emissive_strength']={'emissiveStrength':strength}
    if s.lighting=='unlit':ext['KHR_materials_unlit']={}
    if s.transmission:ext['KHR_materials_transmission']={'transmissionFactor':s.transmission}
    if s.ior!=1.5:ext['KHR_materials_ior']={'ior':s.ior}
    if s.coat:ext['KHR_materials_clearcoat']={'clearcoatFactor':s.coat,'clearcoatRoughnessFactor':s.coatRough}
    if ext:m['extensions']=ext;used.update(ext)
    return m,used


def read_glb(path):
    size=path.stat().st_size;check(28<=size<=512*1024**2,'GLB 大小无效或超过 512 MiB')
    with path.open('rb') as f:
        magic,version,total,n,typ=struct.unpack('<4sIII4s',f.read(20))
        check((magic,version,total,typ)==(b'glTF',2,size,b'JSON') and n<=16*1024**2 and n%4==0 and n<=size-28,'GLB 头部无效')
        root=json.loads(f.read(n),object_pairs_hook=unique)
        n,typ=struct.unpack('<I4s',f.read(8));check(typ==b'BIN\0' and n+f.tell()==size and n%4==0,'需要单个内嵌 BIN 数据块')
        check(len(root['buffers'])==1 and 'uri' not in root['buffers'][0] and 0<=n-root['buffers'][0]['byteLength']<=3,'缓冲区长度错误或使用了外部数据')
        return root,bytearray(f.read(n))


def pad(blob, fill=b'\0'):return blob+fill*((-len(blob))%4)


def attach(glb, out, slot, s, maps, uv):
    root,blob=read_glb(glb);mats=root.get('materials',[])
    check(0<=slot<len(mats),f'模型没有第 {slot} 号材质槽，编号从 0 开始')
    primitives=[p for mesh in root['meshes'] for p in mesh['primitives'] if p.get('material')==slot]
    check(primitives,'该材质槽未被网格使用，请选择其他编号')
    check(not maps or all('TEXCOORD_0' in p['attributes'] for p in primitives),'目标材质槽的网格缺少第一套 UV')
    links={};views=root.setdefault('bufferViews',[])
    for k,im in maps.items():
        images=root.setdefault('images',[]);textures=root.setdefault('textures',[]);data=png(im)
        links[k]=len(textures);textures.append(dict(source=len(images)))
        images.append(dict(bufferView=len(views),mimeType='image/png',name='Prism_'+k))
        views.append(dict(buffer=0,byteOffset=len(blob),byteLength=len(data)));blob.extend(pad(data))
    m,used=build_material(s,uv,links);old=mats[slot];name=old.get('name',str(slot))
    # 保留原槽名，旧版按名称绑定的外观配方不失效。只改选中的槽，不改任何网格、骨骼、动画索引。
    m['name']=name;m['doubleSided']=old.get('doubleSided',False);mats[slot]=m
    if used:root['extensionsUsed']=sorted(set(root.get('extensionsUsed',[]))|used)
    root['buffers'][0]['byteLength']=len(blob)
    desc=pad(json.dumps(root,ensure_ascii=False,separators=(',',':'),allow_nan=False).encode(),b' ')
    length=28+len(desc)+len(blob);check(len(desc)<=16*1024**2 and length<=512*1024**2,'输出 GLB 超出模组可读取上限')
    with out.open('xb') as f:
        f.write(struct.pack('<4sIII4s',b'glTF',2,length,len(desc),b'JSON'));f.write(desc);f.write(struct.pack('<I4s',len(blob),b'BIN\0'));f.write(blob)
    return name


def resource_pack(stage, im, s):
    if im is None:return None
    cols,rows=s.sheet[:2];check(im.width%cols==0 and im.height%rows==0,'序列图宽高必须分别整除列数和行数')
    data=png(im);name='textures/fx/'+hashlib.sha256(data).hexdigest()[:24]+'.png'
    with zipfile.ZipFile(stage/'particle-pack.zip','x',zipfile.ZIP_DEFLATED) as z:
        z.writestr('pack.mcmeta',encode({'pack':{'min_format':82,'max_format':130,'description':'棱光粒子 · '+s.name}}))
        z.writestr('assets/prismweave/'+name,data)
    return 'prismweave:'+name


def glass_snapshot(source,folder,args):
    # 仅提取明确选定的一项和同目录已知函数，不把压缩包路径当作输出路径。
    if source.suffix.lower()=='.zip':
        with zipfile.ZipFile(source) as archive:
            name=args.asset
            check(name and Path(name).name==name and name.lower().endswith('.uasset'),'请用 --asset 指定 ZIP 内的材质文件名，不含目录')
            matches=[i for i in archive.infolist() if i.filename.split('/')[-1]==name]
            check(len(matches)==1,'包内没有唯一的 '+name+'，请单独指定 .uasset')
            selected=matches[0];prefix=selected.filename[:-len(name)]
            for label in (name,'MF_GreaterThan.uasset'):
                items=[i for i in archive.infolist() if i.filename==prefix+label]
                if not items:continue
                check(len(items)==1 and items[0].file_size<=128*1024**2,'包内文件重复或过大')
                (folder/label).write_bytes(archive.read(items[0]))
            source=folder/name
    else:
        sibling=source.with_name('MF_GreaterThan.uasset')
        if sibling.is_file() and sibling.stat().st_size<=128*1024**2:(folder/sibling.name).write_bytes(sibling.read_bytes())
    # 复用离线工作室的 UE 编辑器包解析和玻璃节点子集，不执行素材附带的代码。
    cmd=['node',str(Path(__file__).with_name('ue_glass_bridge.cjs')),str(source),str(folder),str(args.time),str(args.opacity),'yes' if args.substitute else 'no']
    proc=subprocess.run(cmd,capture_output=True,text=True,encoding='utf-8',timeout=45)
    check(proc.returncode==0,proc.stderr.strip() or '玻璃解析失败')
    if (folder/'emissive.json').is_file():return None
    desc=read_json(folder/'glass.json')
    for name in ('base','orm'):
        data=folder/(name+'.rgba')
        if data.exists():
            Image.frombytes('RGBA',(256,256),data.read_bytes()).save(folder/(name+'.png'));data.unlink()
    return desc


def dynamic(args,src,stage,asset=None):
    from prism_dynamic import unity,unreal,glass_look,native
    check(not args.glb and not args.files,'动态节点图请单独转换；模型可另选动态玻璃配方，单图采样使用 --texture')
    is_unity=src.suffix.lower()=='.shadergraph';engine='Unity' if is_unity else 'UE'
    if asset:
        src=Path(asset['name']);overrides={}
        for pair in args.switch:
            key,_,val=pair.partition('=');check(key and val in ('0','1') and key not in overrides,'开关格式为 名称=0 或 名称=1，不能重复')
            overrides[key]=val=='1'
        graph,notes,unused=native(asset,overrides,args.strict)
    elif is_unity:graph,notes,unused=unity(src,args.strict)
    else:graph,notes,unused=unreal(src,args.emissive,args.opacity_node,args.strict)
    material=dict(LightingMode='unlit',BlendMode='translucent' if 'Opacity' in graph['Outputs'] else 'additive',Graph=graph)
    if asset and 'Opacity' not in graph['Outputs']:
        material['ScalarParameterValues']=[dict(ParameterName='Falloff',ParameterValue=1.2)]
    texture=None
    if any(n['Op']=='TextureSample' for n in graph['Nodes']):
        check(args.texture,'图中有采样节点，需用 --texture 指定一张主颜色贴图')
        from types import SimpleNamespace
        texture=resource_pack(stage,image(args.texture),SimpleNamespace(name=src.stem,sheet=[1,1]))
        material['TextureParameterValues']=[dict(ParameterName='ParticleTexture',ParameterValue=texture)]
    else:check(not args.texture,'此节点图不含主贴图采样')
    if args.live_glass:
        glass=dict(transmission=.93,ior=1.48,thickness=.18,tint=[.46,.86,1])
        (stage/'look.json').write_bytes(encode(glass_look('unity' if is_unity else 'unreal',args.slot,glass)))
        notes.append('模型另附动态玻璃预设，不是原节点图的模型版本。')
    notes.append('图输出与当前粒子颜色和透明度相乘。时间使用片段秒数。')
    fx=dict(format='Prism.FxMaterial/1',engine=engine,name=src.stem,material=material,notes=notes)
    (stage/'particle.fxmat.json').write_bytes(encode(fx))
    if args.emitter:bind(args,stage,fx)
    report=dict(engine=engine,name=src.stem,sprite=texture,notes=notes,unused=unused,operations=[node['Op'] for node in graph['Nodes']],outputs=sorted(p.name for p in stage.iterdir()))
    (stage/'report.json').write_bytes(encode(report));return report


def bind(args,stage,fx):
    emitter=read_json(args.emitter)
    check(emitter.get('format') in ('Prism.UnityEmitter/1','Prism.Particles/1','Prism.FxDraft/1') or emitter.get('Format')=='Prism.Niagara/1','不支持的发射器格式')
    track=dict(name=fx['name'][:40],emitter=emitter,start=0,duration=360,mute=False,solo=False,keys=[],material=fx)
    (stage/'bound.fx.json').write_bytes(encode(dict(format='Prism.FxSequence/1',fps=60,length=360,loop=True,tracks=[track])))


def convert(args):
    src=args.source.resolve();dest=args.output.resolve()
    check(not dest.exists(),'请指定一个不存在的输出目录，已有文件不会覆盖')
    check(0<=args.slot<=65535,'材质槽编号需要在 0–65535 之间')
    files=read_json(args.files) if args.files else {};check(isinstance(files,dict),'贴图表应为对象')
    dest.parent.mkdir(parents=True,exist_ok=True)
    with tempfile.TemporaryDirectory(dir=dest.parent,prefix='.prism-') as tmp:
        folder=Path(tmp);stage=folder/'result';stage.mkdir();base=src.parent
        if src.suffix.lower() in ('.shadergraph','.txt','.t3d'):
            report=dynamic(args,src,stage);stage.rename(dest);return report
        if src.suffix.lower() in ('.uasset','.zip'):
            raw=glass_snapshot(src,folder,args);base=folder
            if raw is None:
                report=dynamic(args,src,stage,read_json(folder/'emissive.json'));stage.rename(dest);return report
        else:raw=snapshot(src,files)
        s=Surface(raw,base,files);maps,uv=bake(s)
        if args.strict:check(not s.ignored,'严格模式不允许未映射参数：'+str(s.ignored))
        if args.glb:
            target=attach(args.glb,stage/'model.glb',args.slot,s,maps,uv)
        else:target=None
        for key,im in maps.items():(stage/(key+'.png')).write_bytes(png(im))
        surface,used=build_material(s,uv,{k:i for i,k in enumerate(maps)})
        (stage/'surface.json').write_bytes(encode(dict(format='Prism.GltfSlot/1',images=[k+'.png' for k in maps],extensionsUsed=sorted(used),material=surface)))
        kind='emission' if s.lighting=='unlit' and 'emission' in maps and max(s.emission[:3])>0 else 'base'
        if kind=='emission' and 'base' in maps:
            same_uv(s,['emission','base']);sprite=maps[kind].copy();sprite.putalpha(maps['base'].getchannel('A').resize(sprite.size,Image.Resampling.BILINEAR))
        else:sprite=maps.get(kind)
        ref=resource_pack(stage,sprite,s);s.notes=list(dict.fromkeys(s.notes));fx=s.particle(ref,kind)
        if (folder/'dynamic.json').exists():
            from prism_dynamic import glass_graph
            check(not args.strict,'严格模式下不替代玻璃材质函数')
            program=glass_graph(read_json(folder/'dynamic.json'))
            ref=None;(stage/'particle-pack.zip').unlink(missing_ok=True)
            s.notes.append('粒子改用实时 UV 和时间图，GLB 底图仍为取样帧。缺失函数使用近似算法。')
            fx=dict(format='Prism.FxMaterial/1',engine='UE',name=s.name,material=dict(LightingMode='unlit',BlendMode='translucent',Graph=program),notes=[x for x in s.notes if x.startswith(('粒子改用','MF_','已同意替代','动态玻璃'))])
        (stage/'particle.fxmat.json').write_bytes(encode(fx))
        if args.emitter:bind(args,stage,fx)
        finish={}
        if 'orm' not in maps:finish.update(metallic=s.metal,roughness=s.rough)
        if s.transmission:
            tint=raw.get('glassTint',[min(1,x) for x in s.color[:3]])
            finish['glass']=dict(transmission=s.transmission,ior=s.ior,thickness=.16,tint=tint)
        if getattr(args,'live_glass',False):
            from prism_dynamic import glass_look
            check('glass' in finish,'动态玻璃配方需要透射率大于零的玻璃材质')
            look=glass_look('unity' if s.unity else 'unreal',args.slot,finish['glass'])
            (stage/'look.json').write_bytes(encode(look));s.notes.append('模型使用动态玻璃预设：噪声驱动粗糙度和透射率，并叠加菲涅尔边光。')
        elif finish:
            look={'format':'prismweave.look','version':4,'layers':[{'side':'unity' if s.unity else 'unreal','material':args.slot,'finish':finish}]}
            (stage/'look.json').write_bytes(encode(look))
        report=dict(engine=s.engine,name=s.name,slot=args.slot,slotName=target,sourceColors=raw.get('colors','linear'),
                    blend=s.blend,lighting=s.lighting,mapped=s.used,ignored=s.ignored,images={k:list(im.size) for k,im in maps.items()},
                    sprite=ref,notes=s.notes,outputs=sorted(p.name for p in stage.iterdir()))
        (stage/'report.json').write_bytes(encode(report));stage.rename(dest)
    return report


def parser():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('source',type=Path,help='UE 实例 JSON、玻璃 .uasset、Unity .mat 或编辑器快照')
    p.add_argument('output',type=Path,help='新的输出目录')
    p.add_argument('--files',type=Path,help='贴图对应表 JSON，值相对材质文件所在目录')
    p.add_argument('--glb',type=Path,help='将材质写入模型副本');p.add_argument('--slot',type=int,default=0,help='材质槽，从 0 开始')
    p.add_argument('--emitter',type=Path,help='同时生成绑定此材质的单轨工程')
    p.add_argument('--strict',action='store_true',help='遇到未映射参数立即停止')
    p.add_argument('--time',type=float,default=0,help='UE 动态玻璃取样秒数');p.add_argument('--opacity',type=float,default=.15,help='缺失的玻璃透明参数估值')
    p.add_argument('--asset',help='从 ZIP 中选择材质文件名')
    p.add_argument('--switch',action='append',default=[],help='UE 自发光静态开关，如 Animated=1，可重复')
    p.add_argument('--live-glass',action='store_true',help='附带模型动态透射和粗糙度配方')
    p.add_argument('--emissive',help='UE 节点文本中的发光输出节点名')
    p.add_argument('--opacity-node',help='UE 节点文本中的透明度输出节点名')
    p.add_argument('--texture',type=Path,help='Shader Graph 单张采样图')
    p.add_argument('--substitute',action='store_true',help='明确允许玻璃节点缺失的外部函数使用近似算法')
    return p


if __name__=='__main__':
    try:
        args=parser().parse_args();result=convert(args)
        print('已输出到',args.output,'\n',*result['notes'],sep='\n')
    except (ValueError,OverflowError,KeyError,TypeError,AttributeError,OSError,RecursionError,subprocess.SubprocessError,Image.DecompressionBombError) as e:
        raise SystemExit('转换未完成：'+str(e))
