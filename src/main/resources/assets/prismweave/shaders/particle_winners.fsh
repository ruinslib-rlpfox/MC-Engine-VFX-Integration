#version 330
#extension GL_ARB_separate_shader_objects : require
layout(std140) uniform BlockLight { vec4 Settings; vec4 LightTint; vec4 Jitter; };
uniform sampler2D Shortlist;
uniform sampler2D Spheres;
layout(location=0) out vec4 winner;
bool ahead(vec2 other,vec2 self) {
    return other.x>self.x || (other.x==self.x && other.y<self.y);
}
void main() {
    // 每个候选只排名一次。零表示空位，其他位置保存视空间坐标和索引加一。
    winner=vec4(0);
    ivec2 cell=ivec2(gl_FragCoord.xy);
    vec4 pair=texelFetch(Shortlist,ivec2(cell.x,0),0);
    vec2 self=cell.y==0?pair.xy:pair.zw;
    if (self.x<=0.0) return;
    if (Jitter.z>Jitter.w) {
        int rank=0;
        for (int i=0;i<min(64,int(Jitter.z));i++) {
            vec4 other=texelFetch(Shortlist,ivec2(i,0),0);
            if (ahead(other.xy,self)) rank++;
            if (ahead(other.zw,self)) rank++;
            if (rank>=int(Jitter.w)) return;
        }
    }
    int id=int(self.y);
    winner=vec4(texelFetch(Spheres,ivec2(id%256,id/256),0).xyz,self.y+1.0);
}
