#version 330
#extension GL_ARB_separate_shader_objects : require
layout(location=0) in vec4 uv;
layout(location=1) flat in int kind;
layout(location=0) out vec4 fragColor;
float spike(vec2 p) {
    vec2 a=abs(p);
    float d=min(a.x*10.0+a.y*1.25,a.y*11.0+a.x*1.65);
    return pow(max(0.0,1.0-d),1.6)+.42*exp(-13.0*dot(p,p));
}
float line(float d,float w,float aa) {
    return 1.0-smoothstep(w,w+aa,abs(d));
}
const vec3 gold=vec3(1.58,1.03,.51),lilac=vec3(.56,.29,1.26),ice=vec3(.36,.88,1.45);
// 月盘刻纹按像素足迹柔化。分支只取决于整组三角形共享的类型。
vec3 seal(vec2 p,float t) {
    float r=length(p),a=atan(p.y,p.x+.000001)+t;
    float aa=clamp(fwidth(r),.002,.038);
    float petal=.635+.175*cos(8.0*a);
    float rim=line(r-.897,.002,aa)+.55*line(r-.94,.001,aa);
    float ticks=smoothstep(.85,1.0,cos(96.0*a))*line(r-.855,.014,aa);
    float cut=smoothstep(-.5,.45,cos(8.0*a));
    float bloom=exp(-32.0*abs(r-.89))+.38*exp(-18.0*abs(r-.52));
    float lotus=line(r-petal,.001,aa)+.54*line(r-1.27+petal,.001,aa);
    float jewel=line(abs(r-.886)+.13*abs(sin(4.0*a))-.072,.003,aa);
    float orbit=line(r-.39,.002,aa)+.48*line(r-.436,.001,aa);
    return ice*(rim*(.43+.42*cut)+.51*orbit)+gold*(jewel+.47*ticks)+lilac*(lotus*.59+.32*bloom);
}
vec3 corona(vec2 p,float cover) {
    float t=cover*1.57;
    float r=length(p),a=atan(p.y,p.x+.000001);
    float aa=clamp(fwidth(r),.003,.06);
    float rim=r-.514;
    float shadow=length(p-vec2(.77,.13)*(1.0-cover))-.526;
    float crescent=1.0-smoothstep(-aa,aa,max(rim,-shadow));
    float ray=.65+.21*sin(13.0*a+3.0*t)+.14*sin(23.0*a-4.0*t);
    float fire=exp(-abs(rim)*13.0/ray);
    float arc=line(r-.67,.003,aa)*smoothstep(-.25,.1,cos(4.0*a+t*2.0));
    float dial=line(r-.751,.002,aa)*smoothstep(.32,.8,cos(56.0*a-t*4.0));
    float kite=line(abs(r-.78)+.21*abs(sin(2.0*a))-.12,.002,aa);
    float star=spike((p-vec2(.0,.778))*2.85)+spike((p+vec2(.0,.778))*2.85);
    vec3 edge=mix(ice,gold,.5+.5*cos(a-1.2));
    vec3 pearl=gold*cover*spike((p+vec2(.504,.087))*2.8);
    return pearl+edge*(.88*line(rim,.005,aa)+crescent*(.57-.22*p.y)+(.38+.53*cover)*fire)+gold*(.52*arc+.61*kite+star)
        +lilac*(.49*dial+.54*fire+.14*exp(-5.0*abs(rim)));
}
void main() {
    float power=uv.z,t=uv.w;
    if(kind==4) { fragColor=vec4(seal(uv.xy,t),power); return; }
    if(kind==5) {
        float u=uv.y,x=uv.x;
        float wave=.48+.21*sin(21.0*u-6.0*t);
        float aa=min(.13,fwidth(x)*.7);
        float core=line(x-wave,.019,aa);
        float glint=line(x-.48-.27*cos(15.0*u+4.0*t),.008,aa);
        vec3 hue=mix(ice,lilac,.5+.5*cos(11.0*u-t));
        vec3 glow=hue*(.44*exp(-5.0*abs(x-wave))+.65*core)+gold*(.45*glint+.13*core);
        fragColor=vec4(glow,power*sin(3.14159265*u)*smoothstep(.0,.16,min(x,1.0-x)));
        return;
    }
    if(kind==6) {
        // 将外晕收在月轮贴片内，避免高亮时显出四条直边。
        fragColor=vec4(corona(uv.xy,t),power*(1.0-smoothstep(.89,1.0,length(uv.xy)))); return;
    }
    if(kind==7) {
        float r=length(uv.xy),aa=min(.04,fwidth(r));
        fragColor=vec4(ice*(line(r-.91,.006,aa)+.6*exp(-27.0*abs(r-.91)))+gold*.5*line(r-.85,.002,aa),power);
        return;
    }
    if(kind==2) {
        float star=spike(uv.xy)*(.84+.16*cos(6.0*t));
        fragColor=vec4(mix(vec3(1.9,1.3,.83),vec3(.78,1.55,2.0),.5+.5*sin(t))*star,power);
        return;
    }
    if(kind==3) {
        vec2 p=uv.xy;
        float d=length(p),outer=d-.59,inner=length(p-vec2(.215,.13))-.55;
        float aa=max(.012,fwidth(d)*.65);
        float moon=1.0-smoothstep(-aa,aa,max(outer,-inner));
        float halo=exp(-8.0*abs(outer))*(1.0-smoothstep(.75,1.0,d));
        float rim=1.0-smoothstep(.0,aa+.012,abs(d-.71));
        float flare=spike((p-vec2(.48,.51))*1.8);
        vec3 glow=moon*mix(vec3(.65,.97,1.6),vec3(1.85,1.43,.91),.5+.5*p.y);
        glow+=vec3(.48,.27,1.0)*(.58*halo+.29*rim)+vec3(1.7,1.22,.7)*flare;
        fragColor=vec4(glow,smoothstep(0.0,.48,power));
        return;
    }
    float age=clamp(uv.y,0.0,1.0),x=uv.x;
    float wave=sin(14.0*age-5.0*t+2.0*x);
    float river=.57+.13*wave;
    float aa=min(.09,fwidth(x)*.65);
    float core=1.0-smoothstep(.0,.054+aa,abs(x-.88));
    float mist=exp(-6.0*abs(x-.84));
    float silk=1.0-smoothstep(.0,.02+aa,abs(x-river));
    float strand=1.0-smoothstep(.0,.013+aa,abs(x-.36-.12*cos(12.0*age-4.0*t)));
    float stream=.5+.5*cos(22.0*age-7.0*t+3.0*x);
    vec3 hue=mix(vec3(.06,.81,1.18),vec3(.56,.08,1.0),age);
    vec3 silver=vec3(.68,1.08,1.2);
    if(kind==1) {
        hue=mix(vec3(.17,.42,1.05),vec3(.58,.12,.9),smoothstep(.0,.78,age));
        silver=mix(vec3(1.2,1.36,1.48),vec3(1.55,.91,.48),stream*.64);
    }
    vec3 light=hue*(.18+.48*mist+.16*wave*wave+.43*silk)+silver*(.78*core+.23*strand+.31*silk*stream);
    float edges=smoothstep(.0,.33,x)*(1.0-smoothstep(.91,1.0,x));
    fragColor=vec4(light,edges*(1.0-age)*(1.0-.42*age)*power);
}
