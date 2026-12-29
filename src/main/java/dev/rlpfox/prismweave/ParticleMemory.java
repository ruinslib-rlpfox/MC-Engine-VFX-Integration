package dev.rlpfox.prismweave;

/** 仅计算粒子独占的常驻资源，不把世界的深度、HDR 或共享模型算两次。 */
record ParticleMemory(boolean spatial,boolean temporal,boolean half,boolean fine,int layers,boolean adaptive) {
    static final ParticleMemory DIRECT=new ParticleMemory(false,false,false,false,1,false);
    // Accum、Glow、Flow 为 RGBA16，Density 和 Moments 为 RG16。
    static int channelBytes(int i) { return i==1 || i==4?4:8; }
    int stride() { return temporal?32:20; }
    long detailBytes(int w,int h) { return (long)w*h*stride(); }
    long reserved(int w,int h,int count,int details) {
        if(!spatial && !temporal) return 0;
        long base=new ParticleMemory(spatial,temporal,half,false,count,adaptive).bytes(w,h);
        return base+(fine?2L*ParticleAllocation.BYTES+details*detailBytes(w,h):0);
    }
    int capacity(int w,int h,int count,long available) {
        if(!fine) return 0;
        return Math.clamp((available-reserved(w,h,count,0))/detailBytes(w,h),0,count);
    }
    ParticleMemory sparse(int w,int h,long available) {
        // 先保证普通通道，只有检测到细粒子的层才计入高清费用。
        var base=new ParticleMemory(spatial,temporal,half,false,layers,adaptive).fit(w,h,available);
        if(!fine || !base.half) return base;
        var candidate=new ParticleMemory(base.spatial,base.temporal,true,true,base.layers,base.adaptive);
        return candidate.reserved(w,h,1,0)+ParticleAllocation.area(w,h,1)*candidate.stride()<=available && candidate.reserved(w,h,base.layers,0)<=available?candidate:base;
    }
    long bytes(int w,int h) {
        if(!spatial && !temporal) return 0;
        long full=(long)w*h;
        long base=half?(long)Math.ceilDiv(w,2)*Math.ceilDiv(h,2):full;
        long channels=(base+(fine?full:0))*stride();
        long history=temporal?full*16:0;
        return (channels+history)*layers+(adaptive?2L*ParticleDepth.BYTES:0);
    }
    ParticleMemory fit(int w,int h,long available) {
        ParticleMemory p=this;
        while(!p.equals(DIRECT) && p.bytes(w,h)>available) {
            // 优先保留至少双层和高清通道，四层不合适时先试三层、双层。
            if(p.layers>2) p=new ParticleMemory(spatial,p.temporal,p.half,p.fine,p.layers-1,p.adaptive);
            else if(p.fine) p=new ParticleMemory(spatial,p.temporal,true,false,p.layers,p.adaptive);
            else if(spatial && !p.half) p=new ParticleMemory(true,p.temporal,true,false,p.layers,p.adaptive);
            else if(p.layers>1) p=new ParticleMemory(spatial,p.temporal,p.half,false,1,false);
            else if(p.temporal && spatial) p=new ParticleMemory(true,false,true,false,layers,adaptive);
            else p=DIRECT;
        }
        return p;
    }
}
