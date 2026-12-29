#version 330
#extension GL_ARB_separate_shader_objects : require
layout(location=0) in vec3 sunSpace;
layout(location=2) in vec2 uv;
layout(location=3) in vec4 tint;
layout(location=0) out vec4 depth;
layout(std140) uniform Surface {
    vec4 Base; vec4 Glow; vec4 Properties; vec4 Maps; vec4 Detail; vec4 Mapping[16]; vec4 Coat;
    vec4 Specular; vec4 SpecMaps; vec4 SpecMapping[4];
    vec4 Sheen; vec4 ClothMaps; vec4 ClothMapping[4];
    vec4 Grain; vec4 GrainMapping[2];
};
uniform sampler2D BaseMap;
void main() {
    vec4 m=Mapping[0];
    vec2 st=mat2(m.xy,m.zw)*uv+Mapping[1].xy;
    float alpha=Maps.x>0.5?texture(BaseMap,st).a:1.0;
    if(alpha*Base.a*tint.a<Properties.z || abs(sunSpace.z)>8.0) discard;
    // MAX 混合保留最靠太阳的表面；两侧模型共用同一张图。
    // 绿色通道反向编码背光侧深度，接地距离不再由模型顶部决定。
    depth=vec4(0.5+sunSpace.z/16.0,0.5-sunSpace.z/16.0,0.0,1.0);
}
