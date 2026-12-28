// Unity 2022.3+，放入 Assets/Editor/。只读取选中的单个连续点发射器，不改动场景。
#if UNITY_EDITOR
using System;
using System.IO;
using System.Text;
using UnityEngine;
using UnityEditor;

public static class PrismEmitterExporter {
    [Serializable] sealed class Data {
        public string format="Prism.UnityEmitter/1", version=Application.unityVersion, @object;
        public bool local=true;
        public int seed, maxParticles;
        public float rateOverTime, startLifetime, startSize;
        public float[] startColor, velocity, acceleration;
    }
    static float Constant(ParticleSystem.MinMaxCurve v,string field) {
        if(v.mode!=ParticleSystemCurveMode.Constant) throw new InvalidOperationException(field+" 必须是常量；随机区间和曲线请改为录制");
        return v.constant;
    }
    [MenuItem("Tools/棱光/导出可编辑粒子")]
    static void Export() {
        var ps=Selection.activeGameObject ? Selection.activeGameObject.GetComponent<ParticleSystem>() : null;
        if(!ps) { Debug.LogWarning("请选择一个 ParticleSystem"); return; }
        try {
            var m=ps.main; var e=ps.emission; var t=ps.transform;
            if(m.simulationSpace!=ParticleSystemSimulationSpace.Local || (t.lossyScale-Vector3.one).sqrMagnitude>1e-6f)
                throw new InvalidOperationException("需要局部空间和单位缩放");
            if(!e.enabled || e.burstCount!=0 || Constant(e.rateOverDistance,"按距离生成")!=0 || !m.loop || m.prewarm || m.simulationSpeed!=1 || Constant(m.startDelay,"延迟")!=0)
                throw new InvalidOperationException("目前只支持无延迟、无预热、正常速度的循环连续生成");
            if(m.startSize3D || m.startRotation3D || Constant(m.startRotation,"起始旋转")!=0 || m.startColor.mode!=ParticleSystemGradientMode.Color)
                throw new InvalidOperationException("需要固定单色、统一尺寸和零起始旋转");
            if(ps.shape.enabled || ps.velocityOverLifetime.enabled || ps.limitVelocityOverLifetime.enabled || ps.inheritVelocity.enabled || ps.forceOverLifetime.enabled || ps.externalForces.enabled || ps.noise.enabled || ps.collision.enabled || ps.trigger.enabled || ps.subEmitters.enabled || ps.trails.enabled || ps.lights.enabled || ps.lifetimeByEmitterSpeed.enabled)
                throw new InvalidOperationException("仅支持点发射与主模块重力；关闭形状、额外受力、事件和子系统，或改用录制");
            if(ps.colorOverLifetime.enabled || ps.colorBySpeed.enabled || ps.sizeOverLifetime.enabled || ps.sizeBySpeed.enabled || ps.rotationOverLifetime.enabled || ps.rotationBySpeed.enabled || ps.textureSheetAnimation.enabled || ps.customData.enabled)
                throw new InvalidOperationException("不支持随时间或速度变化的外观、图集动画与自定义数据");
            var r=ps.GetComponent<ParticleSystemRenderer>();
            if(!r || !r.enabled || r.renderMode!=ParticleSystemRenderMode.Billboard) throw new InvalidOperationException("需要启用面向镜头的光片渲染器");
            Color c=m.startColor.color;
            if(QualitySettings.activeColorSpace==ColorSpace.Gamma) c=c.linear;
            Vector3 a=t.InverseTransformDirection(Physics.gravity)*Constant(m.gravityModifier,"重力倍率");
            var data=new Data {
                @object=ps.name, seed=(int)(ps.randomSeed & 0xffffffu), maxParticles=m.maxParticles,
                rateOverTime=Constant(e.rateOverTime,"每秒颗数"), startLifetime=Constant(m.startLifetime,"寿命"), startSize=Constant(m.startSize,"尺寸"),
                velocity=new float[]{0,0,Constant(m.startSpeed,"初速")}, acceleration=new float[]{a.x,a.y,a.z}, startColor=new float[]{c.r,c.g,c.b,c.a}
            };
            if(data.rateOverTime<.01f || data.startLifetime<.1f || data.startLifetime>60 || data.startSize<.0001f || data.startSize>10 || data.rateOverTime*data.startLifetime>Math.Min(65536,data.maxParticles)) throw new InvalidOperationException("寿命、大小、速率或容量超出工作台上限");
            string path=EditorUtility.SaveFilePanel("保存可编辑粒子", "", "unity_emitter", "json");
            if(!string.IsNullOrEmpty(path)) {
                File.WriteAllText(path,JsonUtility.ToJson(data,true),new UTF8Encoding(false));
                Debug.Log("已导出单发射器的局部常量。材质、父级运动、场景方位与随机序列不还原；种子取低 24 位。请拖入棱光工作台。 "+path);
            }
        } catch(Exception ex){Debug.LogError("未导出："+ex.Message);}
    }
}
#endif
