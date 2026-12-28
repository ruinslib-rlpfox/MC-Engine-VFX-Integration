package dev.rlpfox.prismweave;

import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector4f;
import java.util.function.Consumer;

/** 只限制原版颜色的两次转换，不改变模型的视口、深度或透明排序。 */
record AssetRegion(int x, int y, int width, int height) {
    // 补全尚未初始化的部分。四条边不重叠，不能再次覆盖已经画好的剑。
    void outside(int w,int h,Consumer<AssetRegion> fill) {
        if(y>0) fill.accept(new AssetRegion(0,0,w,y));
        if(y+height<h) fill.accept(new AssetRegion(0,y+height,w,h-y-height));
        if(x>0) fill.accept(new AssetRegion(0,y,x,height));
        if(x+width<w) fill.accept(new AssetRegion(x+width,y,w-x-width,height));
    }

    static final class Builder {
        private final Matrix4fc projection;
        private final Matrix4f mvp=new Matrix4f();
        private final Vector4f p=new Vector4f();
        private float left=1, right=-1, vertical;
        private boolean full;
        Builder(Matrix4fc projection) { this.projection=projection; }
        void include(Matrix4fc transform,MeshLayout.Bounds box) {
            if(full) return;
            projection.mul(transform,mvp);
            for(int i=0;i<8;i++) {
                p.set((i&1)==0?-box.x():box.x(), (i&2)==0?-box.y():box.y(), (i&4)==0?-box.z():box.z(),1).mul(mvp);
                // 穿过相机平面后，八角投影不再包住模型。
                if(!p.isFinite() || p.w<=0.01f) { full=true; return; }
                left=Math.min(left,p.x/p.w);
                right=Math.max(right,p.x/p.w);
                vertical=Math.max(vertical,Math.abs(p.y/p.w));
            }
        }
        AssetRegion finish(int w,int h) {
            if(full || left>=right || right<=-1 || left>=1) return null;
            // 上下对称，兼容两种屏幕 Y 原点；外扩两像素吸收浮点舍入。
            int x=Math.max(0,(int)Math.floor((1+left)*.5*w)-2);
            int end=Math.min(w,(int)Math.ceil((1+Math.min(1,right))*.5*w)+2);
            int y=Math.max(0,(int)Math.floor((1-Math.min(1,vertical))*.5*h)-2);
            if((long)(end-x)*(h-2*y)*10>=9L*w*h) return null;
            return new AssetRegion(x,y,end-x,h-2*y);
        }
    }
}
