"""只读检查 ZIP 中的 UE 编辑器包，输出类型、可达节点和引用。不是可转换数量统计。"""
from pathlib import Path
from collections import Counter
from zipfile import ZipFile
import subprocess,json,argparse


def inspect(archive):
    js='''const UE=require('./studio/uasset'),rl=require('readline').createInterface({input:process.stdin});
    rl.on('line',line=>{try{
        const data=Buffer.from(line,'base64'),h=UE.parse(data,true);
        if(!['Material','MaterialFunction'].includes(h.kind))return console.log(JSON.stringify(h));
        const g=UE.parse(data);
        const active=g.nodes.filter(n=>n.active);
        const checkGraph=h.kind==='Material'&&g.roots.EmissiveColor?{roots:g.roots,nodes:active.map(({id,op,inputs,values:{Code,...values}})=>({id,op,inputs,values}))}:null;
        console.log(JSON.stringify({...h,checkGraph,outputs:Object.keys(g.roots),ops:active.map(n=>n.op),refs:g.missing,functions:active.filter(n=>n.fn).map(n=>n.fn)}));
    }catch(e){console.log(JSON.stringify({error:e.message}))}})'''
    import base64
    rows=[]
    with ZipFile(archive) as z,subprocess.Popen(['node','-e',js],cwd=Path(__file__).resolve().parent,stdin=subprocess.PIPE,stdout=subprocess.PIPE) as node:
        entries=[i for i in z.infolist() if i.filename.lower().endswith('.uasset')]
        if len(entries)>4096 or sum(e.file_size for e in entries)>2**31:raise ValueError('检查上限为 4096 项、解压后共 2 GiB')
        for i in entries:
            if i.file_size>128*1024**2:row=dict(error='超过 128 MiB')
            else:
                # 大素材只传包头，材质及函数需要读取对象数据。
                with z.open(i) as stream:chunk=stream.read(2**20)
                if len(chunk)<i.file_size and (b'MaterialExpression' in chunk or i.filename.rsplit('/',1)[-1].startswith(('M_','MF_'))):chunk=z.read(i)
                node.stdin.write(base64.b64encode(chunk)+b'\n');node.stdin.flush();row=json.loads(node.stdout.readline())
            row['entry']=i.filename;rows.append(row)
        node.stdin.close();node.wait(timeout=20)
    paths={r['path'] for r in rows if r.get('kind')=='MaterialFunction'}
    from prism_dynamic import native
    for r in rows:
        if 'refs' in r:r['unresolved']=[k for k in r['refs'] if '/Game/'+k[8:-7] not in paths]
        graph=r.pop('checkGraph',None)
        if graph:
            try:
                program,notes,unused=native(graph,{})
                r['emissiveTrial']=dict(instructions=len(program['Nodes']),notes=notes,unused=unused)
            except (ValueError,TypeError,KeyError,RecursionError,IndexError,OverflowError) as ex:r['emissiveError']=str(ex)
    mats=[r for r in rows if r.get('kind')=='Material']
    summary=dict(total=len(rows),kinds=dict(Counter(r.get('kind','未解析') for r in rows)),
        time=sum('Time' in r['ops'] for r in mats),custom=sum('Custom' in r['ops'] for r in mats),
        frequent=dict(Counter(k for r in mats for k in set(r['ops'])).most_common(30)))
    return dict(summary=summary,assets=rows)


if __name__=='__main__':
    p=argparse.ArgumentParser(description=__doc__);p.add_argument('archive',type=Path);p.add_argument('report',type=Path);args=p.parse_args()
    data=inspect(args.archive)
    with args.report.open('x',encoding='utf-8') as f:json.dump(data,f,ensure_ascii=False,indent=2)
    print(data['summary'])
