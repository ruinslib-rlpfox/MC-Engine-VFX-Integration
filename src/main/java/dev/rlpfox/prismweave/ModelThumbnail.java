package dev.rlpfox.prismweave;

import java.nio.*;
import java.nio.file.*;
import java.util.*;

/** 按可见页串行计算首帧缩略图，缓存的只有像素，不保留骨架和贴图。 */
final class ModelThumbnail {
    static final int SIZE=40;
    private static final Map<Path,int[]> cache=new LinkedHashMap<>(64,.75f,true);
    private static boolean busy;
    static synchronized int[] request(BatchShelf.Entry entry) {
        var path=entry.path(); var image=cache.get(path);
        if(image!=null || busy) return image;
        busy=true;
        Thread.startVirtualThread(()->{
            int[] result=new int[0];
            try(var stream=Files.newInputStream(path,LinkOption.NOFOLLOW_LINKS)) {
                if(BatchShelf.valid(path,entry.bytes())) result=render(GlbAsset.read(stream));
            } catch(java.io.IOException | RuntimeException ignored) {
                // 损坏的条目仅显示占位文字，不阻塞其余卡片。
            } finally {
                synchronized(ModelThumbnail.class) {
                    if(cache.size()>=96) cache.remove(cache.keySet().iterator().next());
                    cache.put(path,result); busy=false;
                }
            }
        });
        return null;
    }
    static int[] render(GlbAsset.Model model) {
        var skin=model.skin(); var v=skin.vertices().duplicate().order(ByteOrder.nativeOrder());
        var poses=skin.poses().duplicate().order(ByteOrder.nativeOrder());
        int size=v.limit()/SkinAsset.STRIDE;
        var x=new float[size]; var y=new float[size]; var z=new float[size];
        float left=Float.POSITIVE_INFINITY,right=-left,top=left,bottom=-left;
        for(var part:model.parts()) if(part.lod()==0) for(int i=part.first();i<part.first()+part.count();i++) {
            int offset=i*SkinAsset.STRIDE;
            float px=0,py=0,pz=0;
            for(int k=0;k<4;k++) {
                float weight=v.getFloat(offset+52+4*k); if(weight<=0) continue;
                int base=(int)v.getFloat(offset+36+4*k)*48;
                for(int r=0;r<3;r++) {
                    int row=base+r*16;
                    float f=poses.getFloat(row+12);
                    for(int c=0;c<12;c+=4) f+=v.getFloat(offset+c)*poses.getFloat(row+c);
                    if(r==0) px+=weight*f; else if(r==1) py+=weight*f; else pz+=weight*f;
                }
            }
            float depth=.5f*px+.866f*pz;
            x[i]=.866f*px-.5f*pz; y[i]=.26f*depth-.966f*py; z[i]=.966f*depth+.26f*py;
            left=Math.min(left,x[i]); right=Math.max(right,x[i]); top=Math.min(top,y[i]); bottom=Math.max(bottom,y[i]);
        }
        float scale=(SIZE-4)/Math.max(.000001f,Math.max(right-left,bottom-top));
        for(int i=0;i<size;i++) {
            x[i]=(x[i]-(left+right)*.5f)*scale+(SIZE-1)*.5f;
            y[i]=(y[i]-(top+bottom)*.5f)*scale+(SIZE-1)*.5f; z[i]*=scale;
        }
        int[] pixels=new int[SIZE*SIZE]; float[] depths=new float[pixels.length]; Arrays.fill(depths,Float.NEGATIVE_INFINITY);
        int budget=12_000_000;
        for(var part:model.parts()) if(part.lod()==0) {
            var material=part.parameters().duplicate().order(ByteOrder.nativeOrder());
            var base=part.base();
            for(int a=part.first();a<part.first()+part.count();a+=3) {
                int b=a+1,c=a+2;
                float ux=x[b]-x[a],uy=y[b]-y[a],uz=z[b]-z[a],vx=x[c]-x[a],vy=y[c]-y[a],vz=z[c]-z[a];
                float det=ux*vy-uy*vx; if(Math.abs(det)<.00001f) continue;
                float nx=(uy*vz-uz*vy)/det,ny=(uz*vx-ux*vz)/det;
                float light=.55f+.55f*Math.max(0,(.7f-.42f*nx-.55f*ny)/(float)Math.sqrt(1+nx*nx+ny*ny));
                int l=Math.max(0,(int)Math.ceil(Math.min(x[a],Math.min(x[b],x[c]))));
                int r=Math.min(SIZE-1,(int)Math.max(x[a],Math.max(x[b],x[c])));
                int t=Math.max(0,(int)Math.ceil(Math.min(y[a],Math.min(y[b],y[c]))));
                int d=Math.min(SIZE-1,(int)Math.max(y[a],Math.max(y[b],y[c])));
                for(int j=t;j<=d;j++) for(int i=l;i<=r;i++) {
                    if(--budget<0) return pixels;
                    float wb=((i-x[a])*vy-(j-y[a])*vx)/det,wc=(ux*(j-y[a])-uy*(i-x[a]))/det,wa=1-wb-wc;
                    if(wa<0 || wb<0 || wc<0) continue;
                    float depth=wa*z[a]+wb*z[b]+wc*z[c]; int index=j*SIZE+i;
                    if(depth<=depths[index]) continue;
                    int pos=a*SkinAsset.STRIDE,texel=0;
                    if(base!=null) {
                        float u=coord(v,pos+12,wa,wb,wc),w=coord(v,pos+16,wa,wb,wc);
                        int s=(int)((u-Math.floor(u))*base.width()),h=(int)((w-Math.floor(w))*base.height());
                        texel=4*(h*base.width()+s);
                        if((base.pixels().get(texel+3)&255)*material.getFloat(12)<255*material.getFloat(40)) continue;
                    }
                    int color=0xff000000;
                    for(int k=0;k<3;k++) {
                        int value=base==null?255:base.pixels().get(texel+k)&255;
                        float tint=(v.get(pos+32+k)&255)/255f;
                        int channel=Math.clamp(Math.round(value*light*tint*(float)Math.sqrt(material.getFloat(k*4))),0,255);
                        color|=channel<<(16-8*k);
                    }
                    pixels[index]=color; depths[index]=depth;
                }
            }
        }
        return pixels;
    }
    private static float coord(ByteBuffer data,int p,float a,float b,float c) {
        return a*data.getFloat(p)+b*data.getFloat(p+SkinAsset.STRIDE)+c*data.getFloat(p+2*SkinAsset.STRIDE);
    }
}
