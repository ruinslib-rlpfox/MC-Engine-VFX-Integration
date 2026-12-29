package dev.rlpfox.prismweave;

import java.util.Arrays;

/** 六面月光图。实体保存最近深度，彩玻按入射距离排序，和实体分开裁剪。 */
final class MoonShadow {
    static final int SIZE=96,WIDTH=SIZE*6,LAYERS=4,HEIGHT=(1+2*LAYERS)*SIZE;
    final float[] depth=new float[SIZE*WIDTH];
    // 深度仍供 CPU 选最近遮挡。上传时改存命中面的法向截距，斜射地面不再比较两条不同射线的长度。
    // 主轴保持正深度，横轴为 -1-|u|，纵轴为 -33-|v|；采集盒各轴长 21 格。
    private final float[] planes=new float[SIZE*WIDTH];
    private static final float[] RECIP=new float[SIZE];
    static { for(int i=0;i<SIZE;i++) RECIP[i]=SIZE/(2f*i+1-SIZE); }
    final float[][] entry=new float[LAYERS][depth.length],dye=new float[LAYERS][depth.length],optics=new float[LAYERS][depth.length];
    final float[] filter=entry[0],color=dye[0];
    int layers,glassFaces;
    MoonShadow() { for(float[] row:entry) Arrays.fill(row,64); }
    record Scene(int x,int y,int z,float[] boxes,float[] glass,int[] water,int levels) {
        Scene(int x,int y,int z,float[] boxes) { this(x,y,z,boxes,new float[0],new int[441],0); }
        // 仅对完整、同高的实心地坪启用解析阴影。断层、玻璃、水和非整格形状一律走六面图。
        double floorHeight() {
            if(levels!=0 || glass.length!=0 || boxes.length==0) return Double.NaN;
            int[] filled=new int[21];
            float top=boxes[4];
            for(int k=0;k<boxes.length;k+=6) {
                int u=(int)boxes[k],v=(int)boxes[k+2];
                if(u<0 || u>20 || v<0 || v>20 || boxes[k]!=u || boxes[k+2]!=v || boxes[k+3]!=u+1
                    || boxes[k+5]!=v+1 || boxes[k+4]!=top || top-boxes[k+1]<1) return Double.NaN;
                filled[v]|=1<<u;
            }
            for(int v=0;v<=20;v++) for(int u=0;u<=20;u++) {
                if((u-10)*(u-10)+(v-10)*(v-10)<=100 && (filled[v]&(1<<u))==0) return Double.NaN;
            }
            return y+(double)top;
        }
    }
    // 只上传实际用到的层。槽号单独传递层数，清除彩玻后不读上一帧的旧行。
    void pack(java.nio.FloatBuffer out) {
        out.put(planes);
        for(int n=0;n<layers;n++) out.put(optics[n]).put(dye[n]);
    }
    private Scene cache;
    double x,y,z;
    void reset() { cache=null; }
    boolean draw(Scene scene,double X,double Y,double Z) {
        if(scene==cache && Math.abs(X-x)+Math.abs(Y-y)+Math.abs(Z-z)<.012) return false;
        cache=scene; x=X; y=Y; z=Z;
        Arrays.fill(depth,64); Arrays.fill(planes,64);
        for(int n=0;n<layers;n++) {
            Arrays.fill(entry[n],64); Arrays.fill(optics[n],0); Arrays.fill(dye[n],0);
        }
        layers=glassFaces=0;
        if(scene==null) return true;
        float dx=(float)(scene.x-X),dy=(float)(scene.y-Y),dz=(float)(scene.z-Z);
        project(scene.boxes,6,dx,dy,dz);
        project(scene.glass,7,dx,dy,dz);
        return true;
    }
    private void project(float[] b,int stride,float dx,float dy,float dz) {
        for(int i=0;i<b.length;i+=stride) {
            float a=b[i]+dx,c=b[i+1]+dy,e=b[i+2]+dz,A=b[i+3]+dx,C=b[i+4]+dy,E=b[i+5]+dz;
            float rgb=stride==7?b[i+6]:-1;
            if(rgb<0 && a<0 && c<0 && e<0 && A>0 && C>0 && E>0) {
                Arrays.fill(depth,0); Arrays.fill(planes,0); break;
            }
            face(0,a,A,c,C,e,E,rgb); face(1,-A,-a,c,C,e,E,rgb);
            face(2,c,C,e,E,a,A,rgb); face(3,-C,-c,e,E,a,A,rgb);
            face(4,e,E,a,A,c,C,rgb); face(5,-E,-e,a,A,c,C,rgb);
        }
    }
    private static int lower(float v,float near,float far) {
        return Math.clamp((int)((1+v/(v<0?near:far))*(SIZE*.5f)),0,SIZE-1);
    }
    private void glass(int at,float t,float exit,int axis,float rgb) {
        if(exit-t<.0001f) return;
        int n=0;
        while(n<LAYERS && entry[n][at]<t-.0001f) n++;
        if(n==LAYERS) return;
        // 同一平面接缝不重复吸收。24 位整数：入射深度 13 位、光线在盒内的轴向行程 9 位、入射法轴 2 位。
        int length=Math.clamp(Math.round(256*(exit-t)),1,511);
        if(Math.abs(entry[n][at]-t)<.0001f) {
            if(length<=(((int)optics[n][at]>>13)&511)) return;
        } else {
            for(int j=Math.min(layers,LAYERS-1);j>n;j--) {
                entry[j][at]=entry[j-1][at]; dye[j][at]=dye[j-1][at]; optics[j][at]=optics[j-1][at];
            }
            if(layers<LAYERS && entry[layers][at]<64) layers++;
        }
        entry[n][at]=t; dye[n][at]=rgb;
        optics[n][at]=Math.min(8191,Math.round(256*t))|(length<<13)|(axis<<22);
        layers=Math.max(layers,n+1);
    }
    private void face(int face,float near,float far,float left,float right,float bottom,float top,float rgb) {
        if(far<=0 || left>far || bottom>far || right< -far || top< -far) return;
        near=Math.max(.00001f,near);
        int x0=lower(left,near,far),x1=SIZE-1-lower(-right,near,far);
        int y0=lower(bottom,near,far),y1=SIZE-1-lower(-top,near,far);
        for(int j=y0;j<=y1;j++) {
            float u=bottom*RECIP[j],v=top*RECIP[j];
            float start=Math.max(near,Math.min(u,v)),stop=Math.min(far,Math.max(u,v));
            if(stop<start) continue;
            int row=j*WIDTH+face*SIZE;
            for(int i=x0;i<=x1;i++) {
                int at=row+i;
                if(depth[at]<=start) continue;
                float a=left*RECIP[i],b=right*RECIP[i];
                float t=Math.max(start,Math.min(a,b)),exit=Math.min(stop,Math.max(a,b));
                if(t>exit || t>=depth[at]) continue;
                if(rgb<0) {
                    depth[at]=t;
                    planes[at]=t==near?t:t==start?-33-Math.abs(RECIP[j]>0?bottom:top)
                        :-1-Math.abs(RECIP[i]>0?left:right);
                } else {
                    glassFaces|=1<<face;
                    glass(at,t,Math.min(depth[at],exit),t==near?2:t==start?1:0,rgb);
                }
            }
        }
    }
}
