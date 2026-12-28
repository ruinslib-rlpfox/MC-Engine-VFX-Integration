// 复制到 Unity 工程 Assets/Editor/ 下。仅在编辑器播放时读取选中的单个粒子系统。
#if UNITY_EDITOR
using UnityEngine;
using UnityEditor;
using System;
using System.IO;
using System.Text;
using System.Collections.Generic;
using System.Globalization;

public static class PrismParticleRecorder
{
    const string Menu = "Tools/棱光/录制三秒粒子";
    static ParticleSystem source;
    static readonly ParticleSystem.Particle[] particles = new ParticleSystem.Particle[8193];
    static readonly HashSet<uint> ids = new HashSet<uint>();
    static StringBuilder table;
    static string destination;
    static double start, next;
    static int rows;
    static bool hasParticles;
    static readonly CultureInfo Inv = CultureInfo.InvariantCulture;

    [Serializable]
    sealed class Tint
    {
        public string format = "Prism.UnityParticle/1";
        public string blend = "alpha";
        public float[] color;
        public float intensity = 1f, opacity = 1f, falloff = 4f;
    }

    [MenuItem("Tools/棱光/导出粒子材质参数")]
    static void ExportMaterial()
    {
        var renderer = Selection.activeGameObject ? Selection.activeGameObject.GetComponent<ParticleSystemRenderer>() : null;
        var mat = renderer ? renderer.sharedMaterial : null;
        if (!mat) { Debug.LogWarning("请选择带粒子材质的对象。"); return; }
        string property = mat.HasProperty("_BaseColor") ? "_BaseColor" : mat.HasProperty("_TintColor") ? "_TintColor" : "_Color";
        if (!mat.HasProperty(property)) { Debug.LogWarning("没有识别到基础颜色属性，请使用示例手填。"); return; }
        Color c = mat.GetColor(property);
        if (QualitySettings.activeColorSpace == ColorSpace.Gamma) c = c.linear;
        var data = new Tint { color = new float[] { c.r, c.g, c.b, c.a } };
        if (mat.IsKeywordEnabled("_ALPHATEST_ON")) data.blend = "cutout";
        else if (mat.HasProperty("_DstBlend") && mat.GetInt("_DstBlend") == (int)UnityEngine.Rendering.BlendMode.One) data.blend = "additive";
        string path = EditorUtility.SaveFilePanel("保存棱光粒子材质", "", "unity_preview", "json");
        if (string.IsNullOrEmpty(path)) return;
        try {
            File.WriteAllText(path,JsonUtility.ToJson(data,true),new UTF8Encoding(false));
            Debug.Log("已导出颜色和近似混合方式，请核对 blend；不包含贴图或着色器：" + path);
        } catch (Exception e) { Debug.LogError("材质导出失败：" + e.Message); }
    }

    [MenuItem(Menu)]
    static void Start()
    {
        if (table != null) { Debug.LogWarning("正在录制，请等待三秒。"); return; }
        source = Selection.activeGameObject ? Selection.activeGameObject.GetComponent<ParticleSystem>() : null;
        if (!EditorApplication.isPlaying || EditorApplication.isPaused || !source) {
            Debug.LogWarning("请先播放场景，选中带 ParticleSystem 的对象。"); return;
        }
        if (source.main.simulationSpace != ParticleSystemSimulationSpace.Local ||
            (source.transform.lossyScale - Vector3.one).sqrMagnitude > 0.000001f) {
            Debug.LogWarning("只支持本地模拟空间、世界缩放为 1 的粒子系统。"); return;
        }
        destination = EditorUtility.SaveFilePanel("保存棱光粒子表", "", "preview", "csv");
        if (string.IsNullOrEmpty(destination)) return;
        rows = 0; hasParticles = false;
        table = new StringBuilder("#prism unity\nTime,RandomSeed,Position.X,Position.Y,Position.Z,Size.X,Size.Y,Rotation,Color.R,Color.G,Color.B,Color.A\n");
        start = Time.timeAsDouble; next = 0;
        EditorApplication.update += Tick;
        Tick();
    }

    static void Tick()
    {
        try {
            if (!source || !EditorApplication.isPlaying) throw new InvalidOperationException("录制对象已消失或播放已停止");
            double t = Time.timeAsDouble - start;
            if (t < next) return;
            next = t + 1.0 / 30.0 - 0.00001;
            int count = source.GetParticles(particles);
            if (count > 8192 || rows + Math.Max(1,count) > 100000) throw new InvalidOperationException("粒子超限，请减少数量");
            rows += Math.Max(1,count);
            string time = t.ToString("F6",Inv);
            ids.Clear();
            if (count == 0) table.Append(time).Append(",empty,,,,,,,,,,\n");
            else hasParticles = true;
            for (int i = 0; i < count; ++i) {
                var p = particles[i];
                if (!ids.Add(p.randomSeed)) throw new InvalidOperationException("同帧随机种子重复，无法匹配粒子");
                var pos = p.position;
                var size = p.GetCurrentSize3D(source);
                Color color = p.GetCurrentColor(source);
                if (QualitySettings.activeColorSpace == ColorSpace.Gamma) color = color.linear;
                table.AppendFormat(Inv,"{0},{1},{2:R},{3:R},{4:R},{5:R},{6:R},{7:R},{8:R},{9:R},{10:R},{11:R}\n",
                    time,p.randomSeed,pos.x,pos.y,pos.z,size.x,size.y,p.rotation,color.r,color.g,color.b,color.a);
            }
            if (table.Length > 16 * 1024 * 1024) throw new InvalidOperationException("文件超过 16 MiB");
            if (t < 3.0) return;
            if (!hasParticles) throw new InvalidOperationException("未捕获到粒子");
            File.WriteAllText(destination,table.ToString(),new UTF8Encoding(false));
            Debug.Log("粒子录制完成：" + destination);
        } catch (Exception e) { Debug.LogError("粒子录制失败：" + e.Message); }
        EditorApplication.update -= Tick;
        table = null; source = null;
    }
}
#endif
