#version 330
#extension GL_ARB_separate_shader_objects : require
layout(location=0) flat out float source;
layout(std140) uniform ListInfo { ivec4 Range; };
uniform sampler2D Prefix;
uniform sampler2D Masks;
void main(){
    int i=gl_VertexIndex, group=i/16, bit=i%16;
    ivec2 cell=ivec2(group%256,group/256);
    ivec4 bits=ivec4(texelFetch(Masks,cell,0));
    int channel=0;
    while(channel<4 && (bits[channel]&(1<<bit))==0) channel++;
    source=float(i+(Range.x<0?~Range.x:Range.x));
    gl_PointSize=1.0;
    if(channel==4){gl_Position=vec4(2,2,2,1);return;}
    int mask=bits[channel];
    int end=int(texelFetch(Prefix,cell,0)[channel]);
    if(channel>0) {
        int last=(Range.y-1)/16;
        ivec4 totals=ivec4(texelFetch(Prefix,ivec2(last%256,last/256),0));
        for(int k=0;k<channel;k++) end+=totals[k];
    }
    // 包含本组的前缀减去本位及右侧的置位数，得到无空洞的稳定索引。
    int v=mask>>bit;
    v-=(v>>1)&0x5555;
    v=(v&0x3333)+((v>>2)&0x3333);
    v=(v+(v>>4))&0x0f0f;
    int dst=end-((v+(v>>8))&31);
    vec2 size=vec2(1024,Range.z);
    gl_Position=vec4((vec2(dst%1024,dst/1024)+0.5)*2.0/size-1.0,0,1);
}
