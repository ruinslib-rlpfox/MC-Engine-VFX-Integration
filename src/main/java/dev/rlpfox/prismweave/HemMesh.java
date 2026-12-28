package dev.rlpfox.prismweave;

import java.nio.*;
import java.util.*;

/** 从第零级的三角形和权重生成物理网格。拓扑只读；速度、碰撞和上传区属于单个预览槽。 */
final class HemMesh {
    static final int SCALE=8192;
    private record Point(float x,float y,float z,int joint) {}
    // 按原材质名选择物理预设，并非从颜色或贴图猜测质量。接缝取两侧较硬的一侧。
    enum Fabric {
        SILK(.53f,.044f,405,24,1.32f,.78f,1.12f),
        WEAVE(.68f,.095f,580,32,1,1,1),
        BROCADE(.81f,.23f,790,39,.70f,1.15f,.82f),
        TRIM(.93f,.46f,1190,49,.26f,1.32f,.54f);
        final float stretch,bend,spring,drag,wind,thick,mobility;
        Fabric(float s,float b,float k,float d,float w,float t,float m) {
            stretch=s; bend=b; spring=k; drag=d; wind=w; thick=t; mobility=m;
        }
        static Fabric of(String name) {
            String n=name.toLowerCase(Locale.ROOT);
            if(n.matches(".*(metal|jewel|arm[ou]+r|金属|宝石).*")) return TRIM;
            if(n.matches(".*(silk|chiffon|gauze|up_in|outin|薄纱|丝绸|内衬).*")) return SILK;
            if(n.matches(".*(brocade|leather|denim|up_out|织锦|皮革|厚布).*")) return BROCADE;
            return WEAVE;
        }
    }
    private final Fabric[] fabric;
    private final float[] bind,weights,free,stiffness,inverseMass;
    private final int[] joints,faces,links;
    private final byte[] openEdges;
    final int vertices,edges,rows;
    private final LayerContacts layers;
    private final HemFolds folds;
    private static long edge(int a,int b) { return ((long)Math.min(a,b)<<32)|Math.max(a,b); }

    static HemMesh extract(ByteBuffer data,int count,int stride,float[] mobility) {
        return extract(data,count,stride,mobility,null,0);
    }
    static HemMesh extract(ByteBuffer data,int count,int stride,float[] mobility,Fabric[] materials,int reserve) {
        // 四个关节编号原本是整数浮点数。最多 1024 个关节，低 13 位足以无损保存顶点号；
        // 常规蒙皮仍然取整数部分，只有近景实时预览会读取小数部分。超过预算不改原网格。
        var points=new LinkedHashMap<Point,Integer>();
        int[] source=new int[SCALE],faces=new int[3*16384],corners=new int[faces.length];
        int used=0;
        for(int i=0;i<count*stride;i+=3*stride) {
            boolean fabric=false;
            for(int j=i;j<i+3*stride && !fabric;j+=stride) for(int k=0;k<16;k+=4) {
                if(mobility[(int)data.getFloat(j+36+k)]>0 && data.getFloat(j+52+k)>0) { fabric=true; break; }
            }
            if(!fabric) continue;
            if(used==faces.length) return null;
            for(int j=i;j<i+3*stride;j+=stride) {
                int major=0;
                for(int k=4;k<16;k+=4) if(data.getFloat(j+52+k)>data.getFloat(j+52+major)) major=k;
                var point=new Point(data.getFloat(j),data.getFloat(j+4),data.getFloat(j+8),(int)data.getFloat(j+36+major));
                int id=points.computeIfAbsent(point,p->points.size());
                if(id>=SCALE-1) return null;
                source[id]=j; corners[used]=j; faces[used++]=id;
            }
        }
        if(used==0) return null;
        Fabric[] cloth=new Fabric[points.size()];
        for(int k=0;k<used;k++) {
            int i=faces[k]; Fabric f=materials==null?Fabric.WEAVE:materials[corners[k]/stride];
            if(cloth[i]==null || f.bend>cloth[i].bend) cloth[i]=f;
        }
        var mesh=new HemMesh(data,Arrays.copyOf(source,points.size()),Arrays.copyOf(faces,used),mobility,cloth,reserve);
        for(int k=0;k<used;k++) {
            int at=corners[k]+36;
            data.putFloat(at,data.getFloat(at)+(faces[k]+1)/(float)SCALE);
        }
        return mesh;
    }
    private HemMesh(ByteBuffer data,int[] source,int[] faces,float[] mobility,Fabric[] fabric,int reserve) {
        vertices=source.length; this.faces=faces; this.fabric=fabric;
        int width=3*mobility.length;
        rows=(2*vertices+reserve+width-1)/width;
        bind=new float[3*vertices]; joints=new int[4*vertices]; weights=new float[joints.length]; free=new float[vertices];
        for(int i=0;i<vertices;i++) {
            int p=source[i];
            for(int j=0;j<3;j++) bind[3*i+j]=data.getFloat(p+4*j);
            for(int k=0;k<4;k++) {
                int j=4*i+k;
                joints[j]=(int)data.getFloat(p+36+4*k); weights[j]=data.getFloat(p+52+4*k);
                free[i]+=weights[j]*mobility[joints[j]];
            }
        }
        // 只有恰好两片不同三角形相接的边才建立铰链，跳过开边与多片叠缝。
        var opposite=new LinkedHashMap<Long,int[]>();
        for(int i=0;i<faces.length;i+=3) for(int j=0;j<3;j++) {
            int a=faces[i+j],b=faces[i+(j+1)%3],c=faces[i+(j+2)%3];
            if(a==b || b==c || c==a) continue;
            int[] pair=opposite.computeIfAbsent(edge(a,b),key->new int[]{-1,-1});
            if(pair[0]<0) pair[0]=c;
            else if(c!=pair[0] && c!=pair[1]) pair[1]=pair[1]==-1?c:-2;
        }
        // 只允许绕过开边。普通内部对角线和多片重叠的接缝都不是布边。
        openEdges=new byte[faces.length/3];
        for(int f=0;f<faces.length;f+=3) for(int j=0;j<3;j++) {
            int[] pair=opposite.get(edge(faces[f+j],faces[f+(j+1)%3]));
            if(pair!=null && pair[1]==-1) openEdges[f/3]|=(byte)(1<<j);
        }
        edges=opposite.size(); links=new int[2*edges]; stiffness=new float[edges];
        int[] hinges=new int[4*edges]; int n=0,i=0;
        for(var entry:opposite.entrySet()) {
            long key=entry.getKey(); int a=(int)(key>>>32),b=(int)key;
            links[2*i]=a; links[2*i+1]=b;
            stiffness[i++]=.5f*(fabric[a].stretch+fabric[b].stretch);
            int[] pair=entry.getValue();
            if(pair[1]<0 || free[a]+free[b]+free[pair[0]]+free[pair[1]]<1e-5f) continue;
            hinges[n++]=a; hinges[n++]=b; hinges[n++]=pair[0]; hinges[n++]=pair[1];
        }
        inverseMass=new float[vertices];
        float[] thick=new float[vertices];
        for(i=0;i<vertices;i++) { inverseMass[i]=free[i]*fabric[i].mobility; thick[i]=fabric[i].thick; }
        folds=new HemFolds(Arrays.copyOf(hinges,n),inverseMass,fabric);
        layers=new LayerContacts(faces,links,edges,inverseMass,thick);
    }
    int triangles() { return faces.length/3; }
    int bends() { return folds.count; }
    final class State {
        private final float[] target=new float[bind.length],old=target.clone(),x=target.clone(),v=target.clone(),before=target.clone();
        private final float[] guide=target.clone(),surface=target.clone(),normals=target.clone(),rest=new float[links.length/2];
        private final float[] contactNormal=target.clone();
        private final boolean[] touched=new boolean[vertices];
        private final ByteBuffer upload;
        final LayerContacts.State self;
        private double last=Double.NaN;
        private final HemFolds.State bending=folds.new State();
        State(int width) { this(width,true); }
        State(int width,boolean layered) {
            self=layered?layers.new State():null;
            upload=ByteBuffer.allocateDirect(width*rows*16).order(ByteOrder.nativeOrder());
        }
        void reset() { last=Double.NaN; }
        private void skin(ByteBuffer pose) {
            for(int i=0;i<vertices;i++) {
                int j=3*i;
                float a=bind[j],b=bind[j+1],c=bind[j+2];
                target[j]=target[j+1]=target[j+2]=0;
                for(int k=i*4;k<i*4+4;k++) {
                    float w=weights[k]; if(w==0) continue;
                    int pos=joints[k]*48;
                    for(int r=0;r<3;r++,pos+=16) target[j+r]+=w*(a*pose.getFloat(pos)+b*pose.getFloat(pos+4)+c*pose.getFloat(pos+8)+pose.getFloat(pos+12));
                }
            }
        }
        private void normals(float[] p,float[] n) {
            Arrays.fill(n,0);
            for(int i=0;i<faces.length;i+=3) {
                int a=3*faces[i],b=3*faces[i+1],c=3*faces[i+2];
                float u=p[b]-p[a],v=p[b+1]-p[a+1],w=p[b+2]-p[a+2];
                float U=p[c]-p[a],V=p[c+1]-p[a+1],W=p[c+2]-p[a+2];
                float dx=v*W-w*V,dy=w*U-u*W,dz=u*V-v*U;
                for(int k=i;k<i+3;k++) { int j=faces[k]*3; n[j]+=dx; n[j+1]+=dy; n[j+2]+=dz; }
            }
            for(int j=0;j<n.length;j+=3) {
                float m=1/(float)Math.sqrt(1e-24+n[j]*n[j]+n[j+1]*n[j+1]+n[j+2]*n[j+2]);
                n[j]*=m; n[j+1]*=m; n[j+2]*=m;
            }
        }
        private float length(float[] p,int i) {
            int a=links[2*i]*3,b=links[2*i+1]*3;
            float u=p[b]-p[a],v=p[b+1]-p[a+1],w=p[b+2]-p[a+2];
            return (float)Math.sqrt(u*u+v*v+w*w);
        }
        private void constrain(float k,int pass) {
            for(int t=0;t<rest.length;t++) {
                int i=pass==0?t:rest.length-1-t;
                int a=links[2*i],b=links[2*i+1]; float wa=free[a],wb=free[b];
                if(wa+wb<1e-5f) continue;
                float d=length(x,i); if(d<1e-9f) continue;
                float diff=(1-rest[i]/d)*stiffness[i]*k/Math.max(.5f,wa+wb);
                for(int j=0;j<3;j++) {
                    int p=a*3+j,q=b*3+j;
                    float dx=diff*(x[q]-x[p]); x[p]+=wa*dx; x[q]-=wb*dx;
                }
            }
        }
        // 直接约束三角片的面积而非只拉边。参考面随动画转动，不把整个衣片的折回当成翻面。
        private void resistCollapse(float k) {
            for(int i=0;i<faces.length;i+=3) {
                int a=3*faces[i],b=3*faces[i+1],c=3*faces[i+2];
                float u=guide[b]-guide[a],v=guide[b+1]-guide[a+1],w=guide[b+2]-guide[a+2];
                float U=guide[c]-guide[a],V=guide[c+1]-guide[a+1],W=guide[c+2]-guide[a+2];
                float nx=v*W-w*V,ny=w*U-u*W,nz=u*V-v*U;
                float sq=nx*nx+ny*ny+nz*nz; if(sq<1e-22f) continue;
                u=x[b]-x[a]; v=x[b+1]-x[a+1]; w=x[b+2]-x[a+2];
                U=x[c]-x[a]; V=x[c+1]-x[a+1]; W=x[c+2]-x[a+2];
                float area=(v*W-w*V)*nx+(w*U-u*W)*ny+(u*V-v*U)*nz;
                float loss=(.34f+.42f*fabric[a/3].bend)*sq-area;
                if(loss<=0) continue;
                float bx=V*nz-W*ny,by=W*nx-U*nz,bz=U*ny-V*nx;
                float cx=ny*w-nz*v,cy=nz*u-nx*w,cz=nx*v-ny*u;
                float ax=-bx-cx,ay=-by-cy,az=-bz-cz;
                float ma=free[a/3],mb=free[b/3],mc=free[c/3];
                float denom=ma*(ax*ax+ay*ay+az*az)+mb*(bx*bx+by*by+bz*bz)+mc*(cx*cx+cy*cy+cz*cz);
                float lambda=.68f*k*loss/Math.max(1e-28f,denom);
                ma*=lambda; mb*=lambda; mc*=lambda;
                x[a]+=ma*ax; x[a+1]+=ma*ay; x[a+2]+=ma*az;
                x[b]+=mb*bx; x[b+1]+=mb*by; x[b+2]+=mb*bz;
                x[c]+=mc*cx; x[c+1]+=mc*cy; x[c+2]+=mc*cz;
            }
        }
        private void collide(float[] prior,float[] points,int j,float mobility,FabricContacts world,float margin) {
            int id=j/3;
            float ax=points[j],ay=points[j+1],az=points[j+2];
            world.surface(prior,points,j,margin);
            float nx=points[j]-ax,ny=points[j+1]-ay,nz=points[j+2]-az;
            float n2=nx*nx+ny*ny+nz*nz;
            if(n2>1e-12f) {
                float inv=1/(float)Math.sqrt(n2);
                contactNormal[j]=nx*inv; contactNormal[j+1]=ny*inv; contactNormal[j+2]=nz*inv; touched[id]=true;
            }
        }
        private void step(double now,float h,float u,float unit,float windX,float windZ,FabricContacts world,TailCoat.State fur) {
            Arrays.fill(touched,false);
            float k=Math.min(1,120*h);
            System.arraycopy(x,0,before,0,x.length);
            for(int j=0;j<x.length;j++) guide[j]=old[j]+u*(target[j]-old[j]);
            // 动作皮肤提供随动参考。只给自由度较高的下摆增加惯性，腰线严格跟随。
            for(int j=0;j<x.length;j+=3) {
                float m=free[j/3];
                float gust=(float)(.8+.2*Math.sin(now*5.3+guide[j+1]*9/unit));
                var f=fabric[j/3];
                float pressure=(surface[j]*windX+surface[j+2]*windZ)*gust*unit*32*f.wind;
                for(int l=j;l<j+3;l++) {
                    float force=pressure*surface[l]-(l==j+1?1.25f*unit:0);
                    float speed=(v[l]+h*(force*m+f.spring*(guide[l]-x[l])))/(1+f.drag*h+f.spring*h*h);
                    x[l]+=(1-m)*(guide[l]-x[l])+m*h*speed;
                }
            }
            for(int i=0;i<edges;i++) rest[i]=length(guide,i);
            constrain(k,0);
            if(world!=null) for(int j=0;j<x.length;j+=3) if(free[j/3]>0) world.brush(before,x,j,free[j/3]);
            bending.project(x,guide,h,unit);
            constrain(k,1);
            if(fur!=null && world!=null) fur.couple(faces,openEdges,inverseMass,fabric,before,x,u,h,unit,world);
            if(self!=null) {
                resistCollapse(k);
                if(world!=null) for(int j=0;j<x.length;j+=3) if(free[j/3]>0) collide(before,x,j,free[j/3],world,(float)(unit*.008));
                self.advance(before,x,unit,h);
            }
            for(int j=0;j<x.length;j+=3) {
                float m=free[j/3];
                if(world!=null && m>0) collide(before,x,j,m,world,(float)(unit*.008));
                float a=x[j]-guide[j],b=x[j+1]-guide[j+1],c=x[j+2]-guide[j+2];
                float scale=Math.min(1,.045f*unit*m/(float)Math.sqrt(a*a+b*b+c*c+1e-24));
                for(int l=j;l<j+3;l++) {
                    x[l]=guide[l]+scale*(x[l]-guide[l]);
                    v[l]=Math.clamp((x[l]-before[l])/h,-3*unit,3*unit);
                }
                if(touched[j/3]) {
                    int ci=j/3*3; float nx=contactNormal[ci],ny=contactNormal[ci+1],nz=contactNormal[ci+2];
                    float normalSpeed=v[j]*nx+v[j+1]*ny+v[j+2]*nz;
                    // 布料贴墙后削弱切向滑动和法向反弹，形成随材质软硬变化的接触摩擦。
                    float slide=(float)Math.exp(-h*(16+21*fabric[j/3].thick));
                    float bounce=Math.max(0,normalSpeed)*.16f;
                    v[j]=slide*(v[j]-normalSpeed*nx)+bounce*nx;
                    v[j+1]=slide*(v[j+1]-normalSpeed*ny)+bounce*ny;
                    v[j+2]=slide*(v[j+2]-normalSpeed*nz)+bounce*nz;
                }
            }
            if(self!=null) self.remember(x);
        }
        ByteBuffer solve(ByteBuffer pose,double now,double unit,double windX,double windZ,FabricContacts world) {
            return solve(pose,now,unit,windX,windZ,world,null);
        }
        ByteBuffer solve(ByteBuffer pose,double now,double unit,double windX,double windZ,FabricContacts world,TailCoat.State fur) {
            skin(pose);
            if(now==last && Arrays.equals(old,target)) return upload.rewind();
            double dt=now-last;
            boolean cut=!(dt>=1e-7 && dt<=.11);
            float travel=0;
            for(int i=0;i<target.length && !cut;i++) travel=Math.max(travel,Math.abs(target[i]-old[i]));
            if(travel>unit*.65) cut=true;
            normals(target,surface);
            if(cut) {
                bending.clear(); System.arraycopy(target,0,x,0,x.length); Arrays.fill(v,0);
                if(self!=null) self.reset(target);
                if(fur!=null) fur.releaseWraps();
            }
            else {
                int steps=Math.max(1,(int)Math.ceil(dt*120-1e-9));
                if(self!=null) steps=Math.max(steps,Math.min(16,(int)Math.ceil(travel/(.026*unit))));
                if(world!=null) steps=world.stepsForCloth(steps);
                for(int s=1;s<=steps;s++) {
                    if(world!=null) world.slice(s,steps,unit);
                    step(last+dt*s/steps,(float)(dt/steps),(float)s/steps,(float)unit,(float)windX,(float)windZ,world,fur);
                }
            }
            normals(x,normals); upload.clear();
            for(int j=0;j<x.length;j+=3) {
                for(int k=j;k<j+3;k++) upload.putFloat(x[k]-target[k]);
                upload.putFloat(0);
                for(int k=j;k<j+3;k++) upload.putFloat(normals[k]-surface[k]);
                upload.putFloat(0);
            }
            System.arraycopy(target,0,old,0,target.length); last=now;
            return upload.rewind();
        }
    }
}
