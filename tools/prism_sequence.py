"""合并跨引擎发射器、转换后的材质和时间标记，不依赖游戏或引擎编辑器。"""
import argparse, json
from pathlib import Path
from prism_surface import check, read_json, safe_file


def combine(manifest):
    src=read_json(manifest)
    check(set(src)=={'length','loop','tracks'},'清单必须包含 length、loop、tracks')
    length=src['length'];tracks=src['tracks']
    check(type(length)==int and 1<=length<=7200 and type(src['loop'])==bool,'总时长需要 1 到 7200 帧，loop 是布尔值')
    check(isinstance(tracks,list) and 1<=len(tracks)<=16,'需要 1 到 16 条轨道')
    result=dict(format='Prism.FxSequence/1',fps=60,length=length,loop=src['loop'],tracks=[])
    def resolve(name):return read_json(safe_file(manifest.parent,name))
    for tr in tracks:
        check(set(tr)<={'name','emitter','material','start','duration','keys','mute','solo'},'清单存在未知轨道字段')
        emitter=resolve(tr['emitter']);material=None
        if emitter.get('format')=='Prism.FxSequence/1':
            check(len(emitter['tracks'])==1,'只允许引用单轨绑定文件')
            inner=emitter['tracks'][0];material=inner.get('material');emitter=inner['emitter']
        check(emitter.get('format') in ('Prism.UnityEmitter/1','Prism.Particles/1','Prism.FxDraft/1') or emitter.get('Format')=='Prism.Niagara/1','未识别的发射器')
        start=tr.get('start',0);duration=tr.get('duration',length-start)
        check(type(start)==int and type(duration)==int and start>=0 and duration>=1 and start+duration<=length,'片段越界')
        entry=dict(name=tr['name'],emitter=emitter,start=start,duration=duration,mute=tr.get('mute',False),solo=tr.get('solo',False),keys=[])
        check(isinstance(entry['name'],str) and 1<=len(entry['name'].strip())<=40,'轨道名无效')
        if 'material' in tr:material=resolve(tr['material'])
        if material is not None:
            check(material.get('format') in ('Prism.FxMaterial/1','Prism.UnityParticle/1') or 'Properties' in material,'需要已转换的粒子材质')
            entry['material']=material
        seen=set()
        for ch,points in tr.get('keys',{}).items():
            check(ch in ('X','Y','Z','RED','GREEN','BLUE','ALPHA','GAIN','SIZE'),'无法识别通道 '+ch)
            for f,v,mode in points:
                check(type(f)==int and 0<=f<duration and (ch,f) not in seen,'关键帧重复或越界')
                check(type(v) in (float,int) and mode in ('LINEAR','HOLD','SMOOTH'),'关键帧值或插值方式无效')
                seen.add((ch,f));entry['keys'].append(dict(frame=f,channel=ch,value=v,ease=mode))
        check(len(seen)<=256,'关键帧数量超出限制');result['tracks'].append(entry)
    return result


if __name__=='__main__':
    p=argparse.ArgumentParser(description=__doc__);p.add_argument('manifest',type=Path);p.add_argument('output',type=Path);args=p.parse_args()
    try:
        data=json.dumps(combine(args.manifest),ensure_ascii=False,allow_nan=False,indent=2).encode('utf-8')
        check(len(data)<=4*1024*1024,'工程超过 4 MiB')
        with args.output.open('xb') as f:f.write(data)
        print('已写入',args.output,'，请将该文件拖入特效工作台进行最终校验。')
    except (OSError,ValueError,TypeError,KeyError,AttributeError) as e:raise SystemExit('未合并：'+str(e))
