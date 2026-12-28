"""在 UE 编辑器中选中一个材质实例，然后运行此 Python 文件。"""
import json
from pathlib import Path
import unreal


def export(instance):
    lib = unreal.MaterialEditingLibrary
    parent = instance
    chain = []
    while isinstance(parent, unreal.MaterialInstanceConstant):
        chain.append(parent.get_editor_property('base_property_overrides'))
        parent = parent.get_editor_property('parent')
    if not isinstance(parent, unreal.Material):
        raise ValueError('材质实例缺少可读取的父材质')

    def effective(name):
        for overrides in chain:
            if overrides.get_editor_property('override_' + name):
                return overrides.get_editor_property(name)
        return parent.get_editor_property(name)

    mode = effective('blend_mode')
    modes = {unreal.BlendMode.BLEND_ADDITIVE: 'BLEND_Additive',
             unreal.BlendMode.BLEND_TRANSLUCENT: 'BLEND_Translucent',
             unreal.BlendMode.BLEND_MASKED: 'BLEND_Masked'}
    if mode not in modes:
        raise ValueError('仅支持叠加、半透明或遮罩粒子材质')
    props = {'BlendMode': modes[mode], 'TextureMap': {}}
    if mode == unreal.BlendMode.BLEND_MASKED:
        props['OpacityMaskClipValue'] = effective('opacity_mask_clip_value')
    for kind in ('Scalar', 'Vector', 'Texture'):
        values = props[kind + 'ParameterValues'] = []
        names = getattr(lib, 'get_' + kind.lower() + '_parameter_names')(parent)
        read = getattr(lib, 'get_material_instance_' + kind.lower() + '_parameter_value')
        for name in names:
            value = read(instance, name)
            if kind == 'Vector':
                value = {k.upper(): getattr(value, k) for k in 'rgba'}
            if kind == 'Texture':
                if not value:
                    continue
                path = value.get_path_name()
                props['TextureMap'][path] = 'prismweave:textures/particles/' + value.get_name().lower() + '.png'
                value = path
            values.append({'ParameterInfo': {'Name': str(name)}, 'ParameterValue': value})
    output = Path(unreal.Paths.convert_relative_path_to_full(unreal.Paths.project_saved_dir())) / 'Prism' / 'particle.json'
    output.parent.mkdir(parents=True, exist_ok=True)
    output.write_text(json.dumps({'Properties': props}, ensure_ascii=False, allow_nan=False, indent=2), encoding='utf-8')
    unreal.log('粒子材质参数已导出到 ' + str(output) + '，贴图请另存为 PNG。')


assets = unreal.EditorUtilityLibrary.get_selected_assets()
if len(assets) != 1 or not isinstance(assets[0], unreal.MaterialInstanceConstant):
    raise ValueError('请在内容浏览器中只选中一个材质实例')
export(assets[0])
