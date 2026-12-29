// 放在 Assets/Editor 下。需要 com.unity.nuget.newtonsoft-json。
#if UNITY_EDITOR
using System;
using System.IO;
using System.Linq;
using System.Collections.Generic;
using System.Text;
using Newtonsoft.Json.Linq;
using UnityEditor;
using UnityEngine;

public sealed class PrismModelExporter
{
    [MenuItem("Tools/PrismWeave/导出模型与动作 GLB")]
    static void Export()
    {
        var root = Selection.activeGameObject;
        if (!root || EditorUtility.IsPersistent(root)) {
            EditorUtility.DisplayDialog("棱光", "请在场景层级中选择包含模型和骨架的根对象。", "确定"); return;
        }
        string path = EditorUtility.SaveFilePanel("导出棱光模型", "", "unity", "glb");
        if (String.IsNullOrEmpty(path)) return;
        try {
            var exporter = new PrismModelExporter();
            byte[] glb = exporter.Build(root);
            File.WriteAllBytes(path, glb);
            Debug.Log($"棱光：已导出 {path}，{exporter.animations.Count} 段动作，{exporter.materials.Count} 个材质");
        } catch (Exception e) {
            Debug.LogException(e); EditorUtility.DisplayDialog("棱光导出失败", e.Message, "确定");
        }
    }

    static string Source(Transform t) {
        var chain=new Stack<string>();
        for(var node=t;node;node=node.parent) chain.Push(node.name+"["+node.GetSiblingIndex()+"]");
        return t.gameObject.scene.path+"/"+String.Join("/",chain);
    }
    [MenuItem("Tools/PrismWeave/批量导出选中模型 GLB")]
    static void Batch() {
        var roots=Selection.GetTransforms(SelectionMode.TopLevel | SelectionMode.ExcludePrefab)
            .Where(t=>t && !EditorUtility.IsPersistent(t) && t.gameObject.scene.IsValid())
            .OrderBy(t=>Source(t),StringComparer.Ordinal).ToArray();
        if(roots.Length==0) { EditorUtility.DisplayDialog("棱光","请在场景层级中多选模型根对象。","确定"); return; }
        if(roots.Length>4096) { EditorUtility.DisplayDialog("棱光","每批最多 4096 项，请分批导出。","确定"); return; }
        var parent=EditorUtility.OpenFolderPanel("选择批量导出位置","","");
        if(String.IsNullOrEmpty(parent)) return;
        var folder=Path.Combine(parent,"unity-batch-"+Guid.NewGuid().ToString("N").Substring(0,12));
        int success=0,failed=0;
        bool cancelled=false;
        var rows=new JArray();
        try {
            Directory.CreateDirectory(folder);
            for(int i=0;i<roots.Length;i++) {
                var root=roots[i];
                if(EditorUtility.DisplayCancelableProgressBar("棱光批量导出",root.name,(float)i/roots.Length)) { cancelled=true; break; }
                string name=System.Text.RegularExpressions.Regex.Replace(root.name,@"[^\w-]","_");
                string file=$"{i+1:D4}_{name.Substring(0,Math.Min(48,name.Length))}.glb";
                var row=new JObject { ["source"]=Source(root) };
                var target=Path.Combine(folder,file);
                try {
                    var exporter=new PrismModelExporter();
                    var bytes=exporter.Build(root.gameObject);
                    try { File.WriteAllBytes(target+".tmp",bytes); File.Move(target+".tmp",target); }
                    finally { if(File.Exists(target+".tmp")) File.Delete(target+".tmp"); }
                    row["ok"]=true; row["file"]=file; row["bytes"]=bytes.Length;
                    row["summary"]=$"{exporter.triangles} 个三角形，{exporter.animations.Count} 段动作，{exporter.materials.Count} 个材质";
                    success++;
                } catch(Exception ex) {
                    failed++; row["ok"]=false; row["error"]=ex.Message;
                    Debug.LogWarning($"棱光：{root.name}：{ex.Message}");
                }
                rows.Add(row);
            }
            var report=new JObject { ["format"]="prismweave.models", ["version"]=1,
                ["engine"]="unity", ["total"]=roots.Length, ["success"]=success,
                ["failed"]=failed, ["cancelled"]=cancelled, ["items"]=rows };
            var data=new UTF8Encoding(false).GetBytes(report.ToString(Newtonsoft.Json.Formatting.None));
            Check(roots.Length<=4096 && data.Length<=2097152,"每批最多 4096 项、清单最多 2 MiB，请分批导出；已有 GLB 可单独加载");
            var draft=Path.Combine(folder,"manifest.tmp");
            File.WriteAllBytes(draft,data);
            File.Move(draft,Path.Combine(folder,"manifest.json"));
            Debug.Log($"棱光：成功 {success}，失败 {failed}，清单位于 {folder}");
        } catch(Exception ex) { Debug.LogException(ex); EditorUtility.DisplayDialog("批量导出中断",ex.Message,"确定"); }
        finally { EditorUtility.ClearProgressBar(); }
    }

    readonly MemoryStream bin = new MemoryStream();
    readonly JArray views = new JArray(), accessors = new JArray(), nodes = new JArray(), meshes = new JArray();
    readonly JArray skins = new JArray(), materials = new JArray(), animations = new JArray();
    readonly JArray images = new JArray(), textures = new JArray();
    readonly Dictionary<Transform,int> ids = new Dictionary<Transform,int>();
    readonly Dictionary<Material,int> mats = new Dictionary<Material,int>();
    readonly Dictionary<string,int> maps = new Dictionary<string,int>();
    readonly HashSet<string> extensions = new HashSet<string>();
    int triangles, joints, parts, rows, pixels, keys;
    const int Limit = 32*1024*1024;
    static void Check(bool ok, string message) { if (!ok) throw new InvalidOperationException(message); }
    static void Pad(Stream s, byte value=0) { while ((s.Position&3)!=0) s.WriteByte(value); }
    static JArray V(Vector3 v) => new JArray(v.x,v.y,v.z);
    static JArray Q(Quaternion q) => new JArray(q.x,q.y,q.z,q.w);
    static Vector3 Mirror(Vector3 v) => new Vector3(-v.x,v.y,v.z);
    static Quaternion Mirror(Quaternion q) => new Quaternion(q.x,-q.y,-q.z,q.w);
    int View(Action<BinaryWriter> write) {
        Pad(bin); long start=bin.Position;
        using (var w=new BinaryWriter(bin,Encoding.UTF8,true)) write(w);
        Check(bin.Position>start && bin.Position<=Limit,"空数据或模型超过 32 MiB，请减少贴图或动作。");
        views.Add(new JObject { ["buffer"]=0,["byteOffset"]=start,["byteLength"]=bin.Position-start });
        return views.Count-1;
    }
    int Access(string type,int count,Action<BinaryWriter> write,int component=5126) {
        Check(count>0 && count<=300000,"顶点、索引或动画数据量不适用");
        accessors.Add(new JObject { ["bufferView"]=View(write),["componentType"]=component,["count"]=count,["type"]=type });
        return accessors.Count-1;
    }
    int Vectors(Vector3[] data,bool bounds=false) {
        var min=data[0]; var max=min;
        int id=Access("VEC3",data.Length,w=>{ foreach(var v in data) {
            w.Write(v.x); w.Write(v.y); w.Write(v.z);
            if(bounds) { min=Vector3.Min(min,v); max=Vector3.Max(max,v); }
        }});
        if(bounds) { accessors[id]["min"]=V(min); accessors[id]["max"]=V(max); }
        return id;
    }
    void Extension(JObject target,string name,JObject fields) {
        extensions.Add(name);
        if(target["extensions"]==null) target["extensions"]=new JObject();
        target["extensions"][name]=fields;
    }
    // 读取原始图片而非平台压缩后的法线或通道重排结果，不改变项目导入设置。
    JObject Map(Material mat,string slot,string uv,string mode="color",float smooth=1,string alphaSlot=null) {
        var tex=mat.GetTexture(slot);
        string path=AssetDatabase.GetAssetPath(tex);
        Check(!String.IsNullOrEmpty(path) && File.Exists(path) && new[]{".png",".jpg",".jpeg"}.Contains(Path.GetExtension(path).ToLowerInvariant()),
              $"{mat.name} 的 {slot} 请使用工程内的 PNG/JPEG 源图");
        string alphaPath=alphaSlot==null?null:AssetDatabase.GetAssetPath(mat.GetTexture(alphaSlot));
        string key=path+"|"+alphaPath+"|"+mode+"|"+smooth.ToString("R",System.Globalization.CultureInfo.InvariantCulture);
        if(!maps.TryGetValue(key,out int id)) {
            var copy=new Texture2D(2,2,TextureFormat.RGBA32,false,true);
            try {
                Check(copy.LoadImage(File.ReadAllBytes(path)),"贴图解码失败："+path);
                pixels+=copy.width*copy.height;
                Check(copy.width<=4096 && copy.height<=4096 && pixels<=16777216,"贴图边长超过 4096 或总量超过 64 MiB");
                byte[] bytes;
                if(mode=="color") bytes=File.ReadAllBytes(path);
                else {
                    var data=copy.GetPixels32();
                    if(alphaSlot!=null) {
                        var alpha=new Texture2D(2,2,TextureFormat.RGBA32,false,true);
                        try {
                            Check(File.Exists(alphaPath) && alpha.LoadImage(File.ReadAllBytes(alphaPath)),"无法读取底色透明通道");
                            Check(copy.width==alpha.width && copy.height==alpha.height,"用底色光滑度配合金属图时，请让两张图尺寸相同");
                            var rgba=alpha.GetPixels32();
                            for(int i=0;i<data.Length;i++) data[i].a=rgba[i].a;
                        } finally { UnityEngine.Object.DestroyImmediate(alpha); }
                    }
                    for(int i=0;i<data.Length;i++) {
                        var c=data[i];
                        if(mode=="ao") data[i]=new Color32(c.g,255,255,255);
                        else if(mode=="coat") data[i]=new Color32(c.r,(byte)Mathf.RoundToInt(255-smooth*c.g),255,255);
                        else data[i]=new Color32(255,(byte)Mathf.RoundToInt(255-smooth*c.a),mode=="metal"?c.r:(byte)255,255);
                    }
                    var packed=new Texture2D(copy.width,copy.height,TextureFormat.RGBA32,false,true);
                    try { packed.SetPixels32(data); packed.Apply(); bytes=packed.EncodeToPNG(); }
                    finally { UnityEngine.Object.DestroyImmediate(packed); }
                }
                bool png=mode!="color" || Path.GetExtension(path).ToLowerInvariant()==".png";
                images.Add(new JObject { ["bufferView"]=View(w=>w.Write(bytes)),["mimeType"]=png?"image/png":"image/jpeg" });
                id=textures.Count; maps[key]=id; textures.Add(new JObject { ["source"]=images.Count-1 });
            } finally { UnityEngine.Object.DestroyImmediate(copy); }
        }
        var info=new JObject { ["index"]=id };
        var s=mat.GetTextureScale(uv); var o=mat.GetTextureOffset(uv);
        if(s!=Vector2.one || o!=Vector2.zero) Extension(info,"KHR_texture_transform",new JObject {
            ["scale"]=new JArray(s.x,s.y),["offset"]=new JArray(o.x,1-s.y-o.y) });
        return info;
    }
    static float Number(Material m,string k,float fallback) => m.HasProperty(k)?Mathf.Clamp01(m.GetFloat(k)):fallback;
    static bool Has(Material m,string k) => m.HasProperty(k) && m.GetTexture(k)!=null;
    static Color Linear(Color c) => QualitySettings.activeColorSpace==ColorSpace.Gamma?c.linear:c;
    int Surface(Material m) {
        Check(m!=null,"发现空材质槽");
        if(mats.TryGetValue(m,out int existing)) return existing;
        bool complex=m.shader.name=="Universal Render Pipeline/Complex Lit";
        bool urp=complex || m.shader.name=="Universal Render Pipeline/Lit";
        Check(urp || m.shader.name=="Standard",m.name+"：仅支持 Standard、URP Lit 或 Complex Lit 金属工作流");
        Check(!urp || Number(m,"_WorkflowMode",1)>0,"暂不支持 URP 高光工作流");
        Check((urp?Number(m,"_Surface",0):m.GetFloat("_Mode")>1?1:0)==0,"半透明材质请改成不透明或裁切");
        string main=urp?"_BaseMap":"_MainTex";
        bool fromBase=Number(m,"_SmoothnessTextureChannel",0)>.5f;
        Check(!fromBase || !m.IsKeywordEnabled("_ALPHATEST_ON"),"裁切和光滑度不能同时占用底色透明通道");
        Color c=Linear(m.GetColor(urp?"_BaseColor":"_Color"));
        bool mask=Has(m,"_MetallicGlossMap");
        float smooth=Number(m,urp?"_Smoothness":(mask || fromBase)?"_GlossMapScale":"_Glossiness",.5f);
        bool baseAlpha=fromBase && Has(m,main);
        Check(!fromBase || baseAlpha || !mask,"底色光滑度配合金属图时需要底色源图");
        var p=new JObject { ["baseColorFactor"]=new JArray(c.r,c.g,c.b,c.a),
            ["metallicFactor"]=mask?1:Number(m,"_Metallic",0), ["roughnessFactor"]=(mask || baseAlpha)?1:1-smooth };
        var result=new JObject { ["name"]=m.name,["pbrMetallicRoughness"]=p };
        if(Has(m,main)) p["baseColorTexture"]=Map(m,main,main);
        if(mask) p["metallicRoughnessTexture"]=Map(m,"_MetallicGlossMap",main,"metal",smooth,baseAlpha?main:null);
        else if(baseAlpha) p["metallicRoughnessTexture"]=Map(m,main,main,"roughness",smooth);
        if(complex && (m.IsKeywordEnabled("_CLEARCOAT") || m.IsKeywordEnabled("_CLEARCOATMAP"))) {
            float gloss=Number(m,"_ClearCoatSmoothness",1);
            var coat=new JObject { ["clearcoatFactor"]=Number(m,"_ClearCoatMask",1), ["clearcoatRoughnessFactor"]=1-gloss };
            if(Has(m,"_ClearCoatMap") && m.IsKeywordEnabled("_CLEARCOATMAP")) {
                var info=Map(m,"_ClearCoatMap",main,"coat",gloss);
                coat["clearcoatTexture"]=info; coat["clearcoatRoughnessTexture"]=info.DeepClone();
                coat["clearcoatRoughnessFactor"]=1;
            }
            Extension(result,"KHR_materials_clearcoat",coat);
        }
        if(Number(m,urp?"_EnvironmentReflections":"_GlossyReflections",1)==0)
            result["extras"]=new JObject { ["prismReflection"]=0 };
        if(Has(m,"_BumpMap")) {
            var info=Map(m,"_BumpMap",main); info["scale"]=m.GetFloat("_BumpScale"); result["normalTexture"]=info;
        }
        if(Has(m,"_OcclusionMap")) {
            var info=Map(m,"_OcclusionMap",main,"ao"); info["strength"]=Number(m,"_OcclusionStrength",1); result["occlusionTexture"]=info;
        }
        if(m.IsKeywordEnabled("_ALPHATEST_ON")) { result["alphaMode"]="MASK"; result["alphaCutoff"]=Number(m,"_Cutoff",.5f); }
        if(m.IsKeywordEnabled("_EMISSION")) {
            Color e=Linear(m.GetColor("_EmissionColor")); float strength=Mathf.Max(1,e.maxColorComponent);
            result["emissiveFactor"]=new JArray(e.r/strength,e.g/strength,e.b/strength);
            if(strength>1) Extension(result,"KHR_materials_emissive_strength",new JObject { ["emissiveStrength"]=strength });
            if(Has(m,"_EmissionMap")) result["emissiveTexture"]=Map(m,"_EmissionMap",main);
        }
        if(Number(m,"_SpecularHighlights",1)==0) Extension(result,"KHR_materials_specular",new JObject { ["specularFactor"]=0 });
        mats[m]=materials.Count; materials.Add(result); return materials.Count-1;
    }
    void MeshData(Renderer renderer,Mesh mesh) {
        Check(mesh!=null && mesh.vertexCount>0,"未找到网格");
        var node=nodes[ids[renderer.transform]];
        Check(node["mesh"]==null,"同一节点请仅保留一个渲染器");
        Check(mesh.blendShapeCount==0,"请先移除变形目标");
        var attrs=new JObject { ["POSITION"]=Vectors(mesh.vertices.Select(Mirror).ToArray(),true) };
        if(mesh.normals.Length!=0) attrs["NORMAL"]=Vectors(mesh.normals.Select(Mirror).ToArray());
        var uv=mesh.uv;
        if(uv.Length!=0) attrs["TEXCOORD_0"]=Access("VEC2",uv.Length,w=>{foreach(var v in uv){w.Write(v.x); w.Write(1-v.y);}});
        if(renderer is SkinnedMeshRenderer skin) {
            Transform[] bones=skin.bones; var bind=mesh.bindposes; var weights=mesh.boneWeights;
            Check(bones.Length>0 && bones.Length==bind.Length && weights.Length==mesh.vertexCount && bones.All(b=>b && ids.ContainsKey(b)),"骨架不完整，请选中包含所有骨骼的根节点");
            joints+=bones.Length;
            attrs["JOINTS_0"]=Access("VEC4",weights.Length,w=>{foreach(var a in weights) {
                w.Write((ushort)a.boneIndex0); w.Write((ushort)a.boneIndex1); w.Write((ushort)a.boneIndex2); w.Write((ushort)a.boneIndex3);
            }},5123);
            attrs["WEIGHTS_0"]=Access("VEC4",weights.Length,w=>{foreach(var a in weights){w.Write(a.weight0); w.Write(a.weight1); w.Write(a.weight2); w.Write(a.weight3);}});
            int matrices=Access("MAT4",bind.Length,w=>{foreach(var b in bind) for(int col=0;col<4;col++) for(int row=0;row<4;row++)
                w.Write((col==0 ^ row==0)?-b[row,col]:b[row,col]);});
            node["skin"]=skins.Count;
            skins.Add(new JObject { ["joints"]=new JArray(bones.Select(b=>ids[b])),["inverseBindMatrices"]=matrices });
        } else joints++;
        var primitives=new JArray(); var slots=renderer.sharedMaterials;
        for(int i=0;i<mesh.subMeshCount;i++) {
            Check(mesh.GetTopology(i)==MeshTopology.Triangles && i<slots.Length,"需要三角网格和对应的材质槽");
            var indices=mesh.GetTriangles(i); if(indices.Length==0) continue;
            triangles+=indices.Length/3; parts++;
            Check(triangles<=100000 && parts<=128 && joints<=128,"超过十万三角形、128 分段或 128 关节与刚性节点");
            int index=Access("SCALAR",indices.Length,w=>{for(int k=0;k<indices.Length;k+=3){w.Write(indices[k]);w.Write(indices[k+2]);w.Write(indices[k+1]);}},5125);
            int material=Surface(slots[i]);
            Check(uv.Length!=0 || !materials[material].ToString().Contains("Texture"),"带贴图的模型需要第一套 UV");
            primitives.Add(new JObject { ["attributes"]=attrs.DeepClone(),["indices"]=index,["material"]=material });
        }
        Check(primitives.Count>0,"网格没有三角形"); node["mesh"]=meshes.Count;
        meshes.Add(new JObject { ["name"]=mesh.name,["primitives"]=primitives });
    }
    // 仅在独立的临时层级上采样通用骨架，不实例化用户脚本，也不修改场景。
    void Clip(Transform[] original,AnimationClip clip) {
        Check(!clip.humanMotion && clip.length>0 && clip.length<=120,"请选择 120 秒以内的 Generic 通用骨架动作");
        int count=Mathf.CeilToInt(clip.length*30)+1;
        Check((rows+=count)<=4095 && animations.Count<128,"动作帧数过多，请拆分控制器");
        var copy=new Transform[original.Length];
        try {
            for(int i=0;i<copy.Length;i++) {
                var t=original[i]; var obj=new GameObject(t.name); obj.hideFlags=HideFlags.HideAndDontSave;
                copy[i]=obj.transform;
                if(i>0) copy[i].SetParent(copy[ids[t.parent]],false);
                copy[i].localPosition=t.localPosition; copy[i].localRotation=t.localRotation; copy[i].localScale=t.localScale;
            }
            var times=new float[count];
            var poses=new (Vector3 p,Quaternion q,Vector3 s)[copy.Length,count];
            for(int f=0;f<count;f++) {
                times[f]=clip.length*((float)f/(count-1)); clip.SampleAnimation(copy[0].gameObject,times[f]);
                for(int i=0;i<copy.Length;i++) {
                    var t=copy[i]; var q=Mirror(t.localRotation);
                    if(f>0 && Quaternion.Dot(poses[i,f-1].q,q)<0) q=new Quaternion(-q.x,-q.y,-q.z,-q.w);
                    poses[i,f]=(Mirror(t.localPosition),q,t.localScale);
                }
            }
            int input=Access("SCALAR",count,w=>{foreach(var t in times) w.Write(t);});
            accessors[input]["min"]=new JArray(0); accessors[input]["max"]=new JArray(clip.length);
            var samplers=new JArray(); var channels=new JArray();
            void Add(int i,string path,int output) {
                Check((keys+=count)<=1000000,"动作数据超过一百万关键帧");
                channels.Add(new JObject { ["sampler"]=samplers.Count,["target"]=new JObject { ["node"]=i,["path"]=path } });
                samplers.Add(new JObject { ["input"]=input,["output"]=output });
            }
            var frames=Enumerable.Range(0,count);
            for(int i=0;i<copy.Length;i++) {
                var t=original[i];
                if(frames.Any(f=>poses[i,f].p!=Mirror(t.localPosition))) Add(i,"translation",Vectors(frames.Select(f=>poses[i,f].p).ToArray()));
                if(frames.Any(f=>poses[i,f].s!=t.localScale)) Add(i,"scale",Vectors(frames.Select(f=>poses[i,f].s).ToArray()));
                if(frames.Any(f=>Mathf.Abs(Quaternion.Dot(poses[i,f].q,Mirror(t.localRotation)))<.9999999f))
                    Add(i,"rotation",Access("VEC4",count,w=>{foreach(int f in frames){var q=poses[i,f].q;w.Write(q.x);w.Write(q.y);w.Write(q.z);w.Write(q.w);}}));
            }
            if(channels.Count!=0) animations.Add(new JObject { ["name"]=clip.name,["channels"]=channels,["samplers"]=samplers });
            else Debug.LogWarning("没有可导出的节点动作："+clip.name);
        } finally { if(copy[0]) UnityEngine.Object.DestroyImmediate(copy[0].gameObject); }
    }
    byte[] Build(GameObject root) {
        var hierarchy=root.GetComponentsInChildren<Transform>(true);
        Check(hierarchy.Length<=512,"节点超过 512，请缩小选择范围");
        for(int i=0;i<hierarchy.Length;i++) ids.Add(hierarchy[i],i);
        foreach(var t in hierarchy) {
            var n=new JObject { ["name"]=t.name,["translation"]=V(Mirror(t.localPosition)),["rotation"]=Q(Mirror(t.localRotation)),["scale"]=V(t.localScale) };
            if(t.childCount>0) n["children"]=new JArray(t.Cast<Transform>().Select(child=>ids[child]));
            nodes.Add(n);
        }
        foreach(var r in root.GetComponentsInChildren<Renderer>()) if(r.enabled) {
            if(r is SkinnedMeshRenderer skin) MeshData(r,skin.sharedMesh);
            else if(r is MeshRenderer) MeshData(r,r.GetComponent<MeshFilter>()?.sharedMesh);
        }
        Check(meshes.Count!=0,"未找到启用的网格渲染器");
        var animator=root.GetComponent<Animator>();
        if(animator && animator.runtimeAnimatorController)
            foreach(var clip in animator.runtimeAnimatorController.animationClips.Distinct()) Clip(hierarchy,clip);
        Pad(bin);
        var doc=new JObject { ["asset"]=new JObject { ["version"]="2.0",["generator"]="PrismWeave Unity" },
            ["scene"]=0,["scenes"]=new JArray(new JObject { ["nodes"]=new JArray(0) }),["nodes"]=nodes,["meshes"]=meshes,
            ["materials"]=materials,["bufferViews"]=views,["accessors"]=accessors,["buffers"]=new JArray(new JObject { ["byteLength"]=bin.Length }) };
        if(skins.Count!=0) doc["skins"]=skins;
        if(animations.Count!=0) doc["animations"]=animations;
        if(images.Count!=0) { doc["images"]=images; doc["textures"]=textures; }
        if(extensions.Count!=0) doc["extensionsUsed"]=new JArray(extensions);
        byte[] json=Encoding.UTF8.GetBytes(doc.ToString(Newtonsoft.Json.Formatting.None));
        int n=(json.Length+3)&~3, total=28+n+(int)bin.Length;
        Check(total<=Limit && n<=4194304,"GLB 超过 32 MiB 或描述区超过 4 MiB");
        using(var output=new MemoryStream()) using(var w=new BinaryWriter(output)) {
            w.Write(0x46546c67); w.Write(2); w.Write(total); w.Write(n); w.Write(0x4e4f534a); w.Write(json); Pad(output,32);
            w.Write((int)bin.Length); w.Write(0x004e4942); bin.WriteTo(output); return output.ToArray();
        }
    }
}
#endif
