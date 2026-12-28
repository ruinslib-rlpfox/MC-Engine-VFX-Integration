"""棱光材质转换助手。使用标准 Python 自带的 Tk 桌面窗口，处理任务在后台线程执行。"""
import sys
from datetime import datetime
from pathlib import Path
from queue import Queue, Empty
from threading import Thread


def slots(path):
    import json,struct
    with path.open('rb') as stream:
        header=stream.read(20)
        if len(header)!=20:raise ValueError('GLB 文件不完整')
        magic,ver,total,n,kind=struct.unpack('<4sIII4s',header)
        if (magic,ver,kind)!=(b'glTF',2,b'JSON') or n>16*1024**2 or total!=path.stat().st_size:raise ValueError('需要内嵌数据的 GLB 2.0 模型')
        root=json.loads(stream.read(n))
    used={p['material'] for mesh in root.get('meshes',[]) for p in mesh.get('primitives',[]) if 'material' in p}
    return [f'{i} · '+(m.get('name') or '未命名') for i,m in enumerate(root.get('materials',[])) if i in used]


def run():
    import tkinter as tk
    from tkinter import filedialog,ttk,messagebox
    window=tk.Tk();window.title('棱光  /  双引擎材质转换');window.minsize(680,505)
    try:import prism_material as bridge
    except ImportError:
        messagebox.showerror('缺少图片组件','请先执行 python -m pip install Pillow PyYAML 后重新打开。');window.destroy();return
    pane=ttk.Frame(window,padding=18);pane.pack(fill='both',expand=True);pane.columnconfigure(1,weight=1)
    ttk.Label(pane,text='棱光    /    UE 与 Unity 材质转换',font=('',16,'bold')).grid(row=0,column=0,columnspan=3,sticky='w')
    ttk.Label(pane,text='先选材质。可选配模型、发射器或贴图表。结果保存在新子目录，不改动原件。').grid(row=1,column=0,columnspan=3,sticky='w',pady=(6,14))
    fields={};mail=Queue();running=False
    def choose(name,ext):
        if name=='output':path=filedialog.askdirectory()
        else:path=filedialog.askopenfilename(filetypes=[('可用文件',ext)])
        if path:fields[name].set(path)
    for row,(key,title,ext) in enumerate([('source','材质或节点','*.json *.mat *.uasset *.zip *.shadergraph *.txt *.t3d'),('glb','目标模型','*.glb'),('emitter','粒子参数','*.json'),('files','贴图表','*.json'),('output','输出位置','')],2):
        fields[key]=tk.StringVar();ttk.Label(pane,text=title).grid(row=row,column=0,sticky='w',padx=(0,12))
        ttk.Entry(pane,textvariable=fields[key],width=52).grid(row=row,column=1,sticky='ew',pady=3)
        ttk.Button(pane,text='浏览',command=lambda k=key,x=ext:choose(k,x)).grid(row=row,column=2,padx=(10,0))
    def default_folder(*a):
        if not fields['output'].get() and fields['source'].get():fields['output'].set(str(Path(fields['source'].get()).parent))
    fields['source'].trace_add('write',default_folder)
    ttk.Label(pane,text='替换材质槽').grid(row=7,column=0,sticky='w');slot=ttk.Combobox(pane,state='readonly');slot.grid(row=7,column=1,sticky='ew',pady=4)
    def scan(*a):
        slot.set('');slot['values']=[];path=Path(fields['glb'].get())
        if not path.is_file():return
        try:
            items=slots(path);slot['values']=items
            if items:slot.current(0)
        except Exception as ex:slot.set('读取失败：'+str(ex))
    fields['glb'].trace_add('write',scan)
    approx=tk.BooleanVar();strict=tk.BooleanVar();live=tk.BooleanVar()
    asset=tk.StringVar();emissive=tk.StringVar();opacity=tk.StringVar();texture=tk.StringVar();fields['texture']=texture
    extra=ttk.LabelFrame(pane,text='节点图与玻璃选项',padding=6);extra.grid(row=10,column=0,columnspan=3,sticky='ew');extra.columnconfigure(1,weight=1)
    for i,(label,var) in enumerate([('ZIP 内文件名',asset),('UE 发光节点',emissive),('UE 透明节点',opacity),('Unity 采样图',texture)]):
        ttk.Label(extra,text=label).grid(row=i,column=0,sticky='w');ttk.Entry(extra,textvariable=var).grid(row=i,column=1,sticky='ew')
    ttk.Button(extra,text='浏览',command=lambda:choose('texture','*.png *.jpg *.tga')).grid(row=3,column=2)
    ttk.Checkbutton(extra,text='生成模型动态玻璃配方',variable=live).grid(row=0,column=2,sticky='w')
    ttk.Checkbutton(pane,text='缺少 UE 玻璃函数时允许近似，不执行外部代码',variable=approx).grid(row=8,column=0,columnspan=3,sticky='w',pady=(8,0))
    ttk.Checkbutton(pane,text='严格模式：发现未映射参数就停止',variable=strict).grid(row=9,column=0,columnspan=3,sticky='w')
    result=tk.Text(pane,height=8,width=60,wrap='word',background='#112437',foreground='#b9e8e2',padx=10,pady=10)
    result.grid(row=11,column=0,columnspan=3,sticky='nsew');pane.rowconfigure(11,weight=1)
    def report(text):
        result.config(state='normal');result.delete('1.0','end');result.insert('1.0',text);result.config(state='disabled')
    def work(args):
        try:
            r=bridge.convert(args);mail.put('已生成：'+str(args.output)+'\n'+('先把 particle-pack.zip 放入 resourcepacks 并启用。\n' if r['sprite'] else '')+'拖入工作台：'+('bound.fx.json' if args.emitter else 'particle.fxmat.json')+'\n'+'\n'.join(r['notes']))
        except Exception as ex:mail.put('转换未完成：'+str(ex))
    def poll():
        nonlocal running
        try:report(mail.get_nowait());running=False;start.config(state='normal')
        except Empty:window.after(120,poll)
    def convert():
        nonlocal running
        try:
            paths={k:Path(v.get().strip()) for k,v in fields.items() if v.get().strip()}
            if not {'source','output'}<=paths.keys():raise ValueError('请先选择材质文件和输出位置')
            args=[str(paths['source']),str(paths['output']/('Prism_'+datetime.now().strftime('%Y%m%d_%H%M%S')))]
            if live.get():args.append('--live-glass')
            for key,var in [('asset',asset),('emissive',emissive),('opacity-node',opacity)]:
                if var.get().strip():args.extend(['--'+key,var.get().strip()])
            for key in ('glb','files','emitter','texture'):
                if key in paths:args.extend(['--'+key,str(paths[key])])
            if 'glb' in paths:
                if slot.current()<0:raise ValueError('未能选中有效的模型材质槽')
                args.extend(['--slot',slot.get().split()[0]])
            if approx.get():args.append('--substitute')
            if strict.get():args.append('--strict')
            config=bridge.parser().parse_args(args)
        except Exception as ex:report('无法开始：'+str(ex));return
        start.config(state='disabled');running=True;report('正在读取参数并转换图片，请稍候。');Thread(target=work,args=(config,)).start();poll()
    start=ttk.Button(pane,text='转换为棱光材质',command=convert);start.grid(row=12,column=0,columnspan=3,sticky='ew',pady=10)
    report('可以先选择工具包里的 unity_surface.json 或 unreal_surface.json 试一遍。\n普通贴图转换需要 Pillow，读取 .mat 还需 PyYAML，直接处理玻璃 .uasset 需要 Node.js。')
    if len(sys.argv)==2:fields['source'].set(str(Path(sys.argv[1]).resolve()))
    window.protocol('WM_DELETE_WINDOW',lambda:messagebox.showinfo('请稍候','请在转换结束后关闭。') if running else window.destroy())
    window.mainloop()


if __name__=='__main__':run()
