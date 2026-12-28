"""在 UE 编辑器启用 Python 和 Editor Scripting 后运行，导出选中的材质实例及源图。"""
import json
from pathlib import Path
from uuid import uuid4
import unreal as ue


def texture_file(texture, folder, index):
    if not isinstance(texture,ue.Texture2D):
        raise ValueError('仅支持二维贴图：'+texture.get_path_name())
    dest=folder/('texture_%03d.tga'%index)
    task=ue.AssetExportTask()
    task.object=texture;task.filename=str(dest);task.automated=True;task.prompt=False;task.replace_identical=False
    task.exporter=ue.TextureExporterTGA()
    if not ue.Exporter.run_asset_export_task(task) or not dest.is_file():
        raise ValueError('无法导出源图，请检查源数据：'+texture.get_path_name())
    return dest.name


def export(instance, folder):
    lib=ue.MaterialEditingLibrary
    chain=[];parent=instance
    while isinstance(parent,ue.MaterialInstanceConstant):
        if len(chain)>=32:raise ValueError('父级嵌套过深')
        chain.append(parent.get_editor_property('base_property_overrides'))
        parent=parent.get_editor_property('parent')
    if not isinstance(parent,ue.Material):raise ValueError('需要可读取的父材质')
    def effective(key):
        for item in chain:
            if item.get_editor_property('override_'+key):return item.get_editor_property(key)
        return parent.get_editor_property(key)
    mode=effective('blend_mode')
    blend={ue.BlendMode.BLEND_OPAQUE:'opaque',ue.BlendMode.BLEND_MASKED:'masked',
           ue.BlendMode.BLEND_TRANSLUCENT:'translucent',ue.BlendMode.BLEND_ADDITIVE:'additive'}.get(mode)
    if not blend:raise ValueError('不支持的混合方式：'+str(mode))
    shading=effective('shading_model')
    out=dict(format='Prism.Surface/1',name=instance.get_name(),engine='UE',colors='linear',normalY='down',
             blend=blend,lighting='unlit' if shading==ue.MaterialShadingModel.MSM_UNLIT else 'lit',
             scalars=[],vectors=[],textures=[],notes=['读取材质实例继承后的参数；静态开关与父材质自定义表达式需要另行烘焙。'])
    folder.mkdir(parents=True,exist_ok=False);images={}
    for kind in ('scalar','vector','texture'):
        names=getattr(lib,'get_'+kind+'_parameter_names')(parent)
        read=getattr(lib,'get_material_instance_'+kind+'_parameter_value')
        for key in names:
            value=read(instance,key)
            if kind=='vector':value=[value.r,value.g,value.b,value.a]
            if kind=='texture':
                if value is None:continue
                ref=value.get_path_name()
                if ref not in images:images[ref]=texture_file(value,folder,len(images))
                value=images[ref]
            out[kind+'s'].append(dict(name=str(key),value=value))
    if blend=='masked' and not any(x['name'].lower()=='opacitymaskclipvalue' for x in out['scalars']):
        out['scalars'].append(dict(name='OpacityMaskClipValue',value=effective('opacity_mask_clip_value')))
    (folder/'unreal.surface.json').write_text(json.dumps(out,ensure_ascii=False,allow_nan=False,indent=2),encoding='utf-8')
    ue.log('棱光材质已导出：'+str(folder))


root=Path(ue.Paths.convert_relative_path_to_full(ue.Paths.project_saved_dir()))/'Prism'/'Materials'
assets=ue.EditorUtilityLibrary.get_selected_assets()
if not assets:raise ValueError('请在内容浏览器选中材质实例')
for asset in assets:
    if not isinstance(asset,ue.MaterialInstanceConstant):
        ue.log_warning('已跳过非实例资源：'+asset.get_name());continue
    try:export(asset,root/(asset.get_name()+'_'+uuid4().hex[:8]))
    except Exception as exc:ue.log_error(asset.get_name()+' 未完成：'+str(exc))
