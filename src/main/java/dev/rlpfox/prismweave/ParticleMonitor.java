package dev.rlpfox.prismweave;

import com.mojang.blaze3d.pipeline.TextureTarget;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;

/** 帧末枚举实际持有的粒子资源；只计算未对齐的载荷，不查询驱动或同步显卡。 */
final class ParticleMonitor {
    static long bytes(TextureTarget target,int stride) {
        return target==null?0:(long)target.width*target.height*stride;
    }
    static final class Usage {
        long simulation,events,lists,base,detail,history,probe;
        void surface(TextureTarget[] normal,TextureTarget[] fine) {
            for(int i=0;i<normal.length;i++) {
                int stride=ParticleMemory.channelBytes(i);
                base+=bytes(normal[i],stride);
                detail+=bytes(fine[i],stride);
            }
        }
        long total() { return simulation+events+lists+base+detail+history+probe; }
    }
    private static String mib(long n) { return Double.toString(Math.round(n/104857.6)/10.0); }
    record Sample(long used,long cap,long peak,long reserved,long simulation,long events,long lists,long base,long detail,
                  long history,long probe,boolean limited,boolean fine,ParticleDepth.Bands bands,boolean auto,int batches,String mode,int allocated,int wanted,int ceiling) {
        String title() { return "粒子显存估算  "+mib(used)+" / "+(cap>>20)+" MiB"; }
        String limits() { return "峰值 "+mib(peak)+"  预留 "+mib(reserved)+(limited?"  已降档":""); }
        String state() { return "模拟 "+mib(simulation)+"  事件 "+mib(events)+"  名单 "+mib(lists); }
        String channels() { return "普通 "+mib(base)+"  高清 "+mib(detail)+"  历史 "+mib(history); }
        String depth() { return mode+" · "+(auto?"自动 ":"")+bands.label()+" · 上限 "+ceiling; }
        String allocation() { return fine?"高清分块 "+allocated+" / "+wanted+" 块 · 每层 4×4":"高清通道关闭"; }
        String report() { return title()+" · "+limits()+"\n"+state()+" · "+channels()+" · 取样 "+(probe>>10)+" KiB\n"+depth()+" · "+allocation()+" · 高清名单 "+batches+" 批"; }
        void draw(GuiGraphicsExtractor g) {
            var font=Minecraft.getInstance().font;
            String[] lines={title(),limits(),state(),channels(),depth(),allocation()};
            int width=0;
            for(var line:lines) width=Math.max(width,font.width(line));
            int accent=limited || used*10>=cap*9?0xffffba65:0xff6ce3d6;
            g.fill(5,5,15+width,86,0xd0182130);
            g.fill(10,22,10+width,25,0xff3d495b);
            g.fill(10,22,10+(int)(width*Math.min(used,cap)/Math.max(cap,1)),25,accent);
            for(int i=0;i<lines.length;i++) g.text(font,lines[i],10,i==0?10:17+i*11,i==0?accent:0xffebeff6,false);
        }
    }
    private volatile Sample latest;
    Sample latest() { return latest; }
    void reset() { latest=null; }
    void publish(Usage u,long budget,long reserved,boolean limited,boolean fine,ParticleDepth.Bands bands,boolean auto,int batches,String mode,int allocated,int wanted,int ceiling) {
        long peak=Math.max(latest==null?0:latest.peak(),u.total());
        latest=new Sample(u.total(),budget,peak,reserved,u.simulation,u.events,u.lists,u.base,u.detail,u.history,u.probe,
            limited,fine,bands,auto,batches,mode,allocated,wanted,ceiling);
    }
}
