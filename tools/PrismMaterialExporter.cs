// Unity 2022.3+：放入 Assets/Editor，支持同时选择多个 Standard、URP 或 HDRP 材质。
#if UNITY_EDITOR
using System;
using System.Collections.Generic;
using System.IO;
using System.Text;
using UnityEngine;
using UnityEditor;

public static class PrismMaterialExporter {
    [Serializable] class Scalar { public string name; public float value; }
    [Serializable] class Vector { public string name; public float[] value; }
    [Serializable] class Map { public string name, value; public float[] scale, offset; }
    [Serializable] class Snapshot {
        public string format="Prism.Surface/1", engine="Unity", colors="linear", normalY="up", name, shader, blend, lighting;
        public List<Scalar> scalars=new List<Scalar>();
        public List<Vector> vectors=new List<Vector>();
        public List<Map> textures=new List<Map>();
        public List<string> notes=new List<string>();
    }
    static float Read(Material m,string key,float fallback=0) { return m.HasProperty(key)?m.GetFloat(key):fallback; }
    static float[] Pair(Vector2 v) {return new[]{v.x,v.y};}
    static string Mode(Material m) {
        if(m.IsKeywordEnabled("_ALPHATEST_ON")||Read(m,"_AlphaClip")>.5f||Read(m,"_AlphaCutoffEnable")>.5f)return "masked";
        bool transparent=m.GetTag("RenderType",false)=="Transparent"||Read(m,"_Surface")>.5f||Read(m,"_SurfaceType")>.5f||Read(m,"_Mode")>=2;
        if(!transparent)return "opaque";
        if(Read(m,"_DstBlend",-1)==(int)UnityEngine.Rendering.BlendMode.One||Read(m,"_Blend",-1)==2)return "additive";
        return "translucent";
    }
    static void Write(Material m,string folder) {
        if(!m.shader)throw new InvalidOperationException("找不到着色器");
        string shader=m.shader.name;
        var d=new Snapshot { name=m.name,shader=shader,blend=Mode(m),lighting=shader.IndexOf("unlit",StringComparison.OrdinalIgnoreCase)>=0?"unlit":"lit" };
        d.notes.Add("Unity / "+shader+"，读取有效参数和源贴图，不执行自定义节点。");
        foreach(var key in new[]{"_Metallic","_MetallicRemapMin","_MetallicRemapMax","_AORemapMin","_AORemapMax","_SmoothnessRemapMin","_SmoothnessRemapMax","_Smoothness","_Glossiness","_GlossMapScale","_BumpScale","_NormalScale","_OcclusionStrength","_Cutoff","_AlphaCutoff","_ClearCoatMask","_ClearCoatSmoothness","_SoftParticlesFarFadeDistance","_UScroll","_VScroll","_SheetColumns","_SheetRows","_SheetFrames","_SheetFPS"}) {
            if(!m.HasProperty(key))continue;
            if(key=="_Glossiness"&&m.HasProperty("_Smoothness"))continue;
            if(key=="_GlossMapScale"&&m.HasProperty("_Smoothness"))continue;
            if(key=="_SoftParticlesFarFadeDistance"&&!m.IsKeywordEnabled("_SOFTPARTICLES_ON")&&!m.IsKeywordEnabled("SOFTPARTICLES_ON"))continue;
            d.scalars.Add(new Scalar{name=key,value=m.GetFloat(key)});
        }
        foreach(var group in new[]{new[]{"_BaseColor","_Color","_TintColor"},new[]{"_EmissiveColor","_EmissionColor"}}){
            foreach(var key in group){
                if(!m.HasProperty(key))continue;
                if(key=="_EmissionColor"&&!m.IsKeywordEnabled("_EMISSION")&&!shader.Contains("Particles"))break;
                Color c=m.GetColor(key);
                if(QualitySettings.activeColorSpace==ColorSpace.Gamma)c=c.linear;
                d.vectors.Add(new Vector{name=key,value=new[]{c.r,c.g,c.b,c.a}});break;
            }
        }
        Directory.CreateDirectory(folder);
        foreach(var group in new[]{new[]{"_BaseColorMap","_BaseMap","_MainTex"},new[]{"_EmissiveColorMap","_EmissionMap"},new[]{"_NormalMap","_BumpMap"},new[]{"_MaskMap","_MetallicGlossMap"},new[]{"_OcclusionMap"}}){
            foreach(var key in group){
                if(!m.HasProperty(key)||!m.GetTexture(key))continue;
                if(key=="_EmissionMap"&&!m.IsKeywordEnabled("_EMISSION")&&!shader.Contains("Particles"))break;
                string original=AssetDatabase.GetAssetPath(m.GetTexture(key));
                if(String.IsNullOrEmpty(original)||!original.StartsWith("Assets/")) { d.notes.Add(key+" 是内置或包资源，请检查是否需要另存源图。");continue; }
                string ext=Path.GetExtension(original).ToLowerInvariant();
                if(!Array.Exists(new[]{".png",".jpg",".jpeg",".tga",".tif",".tiff",".bmp"},x=>x==ext))throw new InvalidOperationException("请将 "+key+" 的源图另存为 PNG："+original);
                var importer=AssetImporter.GetAtPath(original) as TextureImporter;
                if(importer!=null && importer.convertToNormalmap)throw new InvalidOperationException("请先把高度图烘焙成法线图："+original);
                if(importer!=null && importer.textureType==TextureImporterType.NormalMap&&importer.flipGreenChannel)d.normalY="down";
                string file=key+ext;File.Copy(Path.GetFullPath(original),Path.Combine(folder,file),false);
                string uv=m.HasProperty("_BaseMap")?"_BaseMap":m.HasProperty("_MainTex")?"_MainTex":key;
                if(shader.Contains("HDRP"))uv=key;
                d.textures.Add(new Map{name=key,value=file,scale=Pair(m.GetTextureScale(uv)),offset=Pair(m.GetTextureOffset(uv))});break;
            }
        }
        File.WriteAllText(Path.Combine(folder,"unity.surface.json"),JsonUtility.ToJson(d,true),new UTF8Encoding(false));
    }
    [MenuItem("Tools/棱光/导出选中材质和源图")]
    static void Export(){
        var materials=Selection.GetFiltered<Material>(SelectionMode.Assets);
        if(materials.Length==0){Debug.LogWarning("请在项目视图选择材质");return;}
        string root=EditorUtility.OpenFolderPanel("选择导出目录（建议在工程外）","","");if(root.Length==0)return;
        foreach(var m in materials){
            string dest=Path.Combine(root,"prism_"+AssetDatabase.AssetPathToGUID(AssetDatabase.GetAssetPath(m))+"_"+Guid.NewGuid().ToString("N").Substring(0,6));
            try {Write(m,dest);Debug.Log(m.name+" 已导出："+dest);}catch(Exception ex){Debug.LogError(m.name+" 导出未完成："+ex.Message);}
        }
    }
}
#endif
