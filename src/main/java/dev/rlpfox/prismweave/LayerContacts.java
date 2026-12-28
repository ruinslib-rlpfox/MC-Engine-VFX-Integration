package dev.rlpfox.prismweave;

import java.util.Arrays;

/** 衣片本身的接触。共用拓扑，分槽保存扫掠网格和临时约束；热路径不创建集合。 */
final class LayerContacts {
    private final int[] triangles,first,neighbor,edges;
    private final float[] mobility,thickness;
    private final int count;

    LayerContacts(int[] faces,int[] links,int edgeCount,float[] free) {
        this(faces,links,edgeCount,free,null);
    }
    LayerContacts(int[] faces,int[] links,int edgeCount,float[] free,float[] thickness) {
        triangles=faces; mobility=free; count=free.length; this.thickness=thickness;
        first=new int[count+1]; neighbor=new int[edgeCount*2];
        for(int j=0;j<neighbor.length;j++) first[links[j]+1]++;
        for(int i=1;i<=count;i++) first[i]+=first[i-1];
        int[] cursor=first.clone();
        for(int j=0;j<neighbor.length;j++) neighbor[cursor[links[j]]++]=links[j^1];
        // 自由边单独配对：两个开衩边缘交叉时，两端的顶点可能都没穿过对方的面。
        int[] uses=new int[neighbor.length];
        for(int j=0;j<faces.length;j+=3) for(int k=0;k<3;k++) {
            int a=faces[j+k],b=faces[j+(k+1)%3];
            int index=find(Math.min(a,b),Math.max(a,b)); if(index>=0) uses[index]++;
        }
        int n=0;
        for(int i=0;i<uses.length;i++) if(uses[i]==1) n+=2;
        edges=new int[n]; n=0;
        for(int a=0;a<count;a++) for(int j=first[a];j<first[a+1];j++) if(uses[j]==1) {
            edges[n++]=a; edges[n++]=neighbor[j];
        }
    }
    private int find(int a,int b) {
        for(int i=first[a];i<first[a+1];i++) if(neighbor[i]==b) return i;
        return -1;
    }
    private boolean near(int a,int b) { return a==b || find(a,b)>=0; }
    int borders() { return edges.length/2; }
    private static final int MASK=16383, LIMIT=12288, CELLS=96;
    private static int hash(int i,int j,int k) { return (i*73856093 ^ j*19349663 ^ k*83492791)&MASK; }
    final class State {
        private final int[] head=new int[MASK+1],next=new int[Math.max(512,16*Math.max(count,borders()))],ids=new int[next.length];
        private final int[] seen=new int[Math.max(count,borders())],giants=new int[seen.length];
        private final float[] bounds=new float[6*seen.length];
        private final int[] indices=new int[LIMIT*4];
        private final float[] weights=new float[indices.length],planes=new float[indices.length];
        private final float[] rest=new float[3*count],checked=rest.clone();
        private final boolean[] isRim=new boolean[LIMIT];
        private double since;
        private float[] from,to;
        private float gap,scale;
        private int used,large,stamp,work,firstFace;
        private float residual;
        int hits,crossings,rimHits;
        boolean limited;
        void reset(float[] pose) {
            System.arraycopy(pose,0,rest,0,rest.length);
            System.arraycopy(pose,0,checked,0,checked.length); since=1;
            hits=crossings=rimHits=firstFace=0; limited=false;
        }
        private float lo(int a,int b,int c) {
            return Math.min(Math.min(from[a],to[a]),Math.min(Math.min(from[b],to[b]),Math.min(from[c],to[c])));
        }
        private float hi(int a,int b,int c) {
            return Math.max(Math.max(from[a],to[a]),Math.max(Math.max(from[b],to[b]),Math.max(from[c],to[c])));
        }
        private int cell(float x) { return Math.clamp((int)Math.floor(x*scale),-100000,100000); }
        private void bin(int i,int a,int b) {
            int j=6*i;
            for(int axis=0;axis<3;axis++) {
                int x=3*a+axis,y=3*b+axis;
                bounds[j+axis]=Math.min(Math.min(from[x],to[x]),Math.min(from[y],to[y]));
                bounds[j+axis+3]=Math.max(Math.max(from[x],to[x]),Math.max(from[y],to[y]));
            }
            int x=cell(bounds[j]),y=cell(bounds[j+1]),z=cell(bounds[j+2]);
            int X=cell(bounds[j+3]),Y=cell(bounds[j+4]),Z=cell(bounds[j+5]);
            long cells=(long)(X-x+1)*(Y-y+1)*(Z-z+1);
            if(cells>CELLS || used+cells>next.length) { giants[large++]=i; return; }
            for(int u=x;u<=X;u++) for(int v=y;v<=Y;v++) for(int w=z;w<=Z;w++) {
                int h=hash(u,v,w); ids[used]=i; next[used]=head[h]; head[h]=used++;
            }
        }
        private void query(int a,int b,int c,int rim) {
            int p=3*a,q=3*b,r=3*c;
            float x=lo(p,q,r)-gap,y=lo(p+1,q+1,r+1)-gap,z=lo(p+2,q+2,r+2)-gap;
            float X=hi(p,q,r)+gap,Y=hi(p+1,q+1,r+1)+gap,Z=hi(p+2,q+2,r+2)+gap;
            int u=cell(x),v=cell(y),w=cell(z),U=cell(X),V=cell(Y),W=cell(Z);
            boolean full=(long)(U-u+1)*(V-v+1)*(W-w+1)>CELLS;
            int all=rim<0?count:rim;
            if(++stamp==0) { Arrays.fill(seen,0); stamp=1; }
            // 超大或快速运动的元素退回有上限的逐个检查，不截断它们的运动包围盒。
            for(int k=full?all:large;k>0;) {
                --k; int i=full?k:giants[k];
                candidate(i,a,b,c,rim,x,y,z,X,Y,Z);
                if(limited) return;
            }
            if(full) return;
            for(int l=u;l<=U;l++) for(int m=v;m<=V;m++) for(int n=w;n<=W;n++) {
                for(int j=head[hash(l,m,n)];j!=-1;j=next[j]) {
                    int i=ids[j]; if(seen[i]==stamp) continue;
                    seen[i]=stamp;
                    candidate(i,a,b,c,rim,x,y,z,X,Y,Z);
                    if(limited) return;
                }
            }
        }
        private void candidate(int i,int a,int b,int c,int rim,float x,float y,float z,float X,float Y,float Z) {
            if(++work>450000) { limited=true; return; }
            int j=6*i;
            if(bounds[j]>X || bounds[j+3]<x || bounds[j+1]>Y || bounds[j+4]<y || bounds[j+2]>Z || bounds[j+5]<z) return;
            if(rim<0) {
                if(i==a || i==b || i==c || near(i,a) || near(i,b) || near(i,c)) return;
                contact(a,b,c,i,false);
            } else if(i<rim) {
                int e=edges[2*i],f=edges[2*i+1];
                if(!near(a,e) && !near(b,e) && !near(a,f) && !near(b,f)) contact(a,b,e,f,true);
            }
        }
        private float at(int i,float t) { return from[i]+t*(to[i]-from[i]); }
        // 两种接触共用有向四面体体积。边对边时第二条向量为 D-C，偏移取 C-A。
        private float nx,ny,nz,ux,uy,uz,vx,vy,vz,dx,dy,dz;
        private float side(int a,int b,int c,int d,boolean rim,float t) {
            int p=rim?c:a,q=rim?d:c,r=rim?c:d;
            float x=at(a,t),y=at(a+1,t),z=at(a+2,t);
            ux=at(b,t)-x; uy=at(b+1,t)-y; uz=at(b+2,t)-z;
            vx=at(q,t)-at(p,t); vy=at(q+1,t)-at(p+1,t); vz=at(q+2,t)-at(p+2,t);
            dx=at(r,t)-x; dy=at(r+1,t)-y; dz=at(r+2,t)-z;
            nx=uy*vz-uz*vy; ny=uz*vx-ux*vz; nz=ux*vy-uy*vx;
            return nx*dx+ny*dy+nz*dz;
        }
        private void contact(int a,int b,int c,int d,boolean rim) {
            int A=3*a,B=3*b,C=3*c,D=3*d;
            float old=side(A,B,C,D,rim,0);
            double x=ux,y=uy,z=uz,X=vx,Y=vy,Z=vz,h=dx,k=dy,l=dz;
            float end=side(A,B,C,D,rim,1);
            // 线性运动的四点有向体积是三次多项式。混合三个起末向量得到两个中间控制值；
            // 四个控制值同号时无穿越。否则按导数零点分段，不能只二分起末两个时刻。
            double b1=(y*Z-z*Y)*dx+(z*X-x*Z)*dy+(x*Y-y*X)*dz
                +((uy*Z-uz*Y)+(y*vz-z*vy))*h+((uz*X-ux*Z)+(z*vx-x*vz))*k+((ux*Y-uy*X)+(x*vy-y*vx))*l;
            double b2=nx*h+ny*k+nz*l+((uy*Z-uz*Y)+(y*vz-z*vy))*dx
                +((uz*X-ux*Z)+(z*vx-x*vz))*dy+((ux*Y-uy*X)+(x*vy-y*vx))*dz;
            if(Math.min(Math.min(old,end),Math.min(b1,b2))<0 && Math.max(Math.max(old,end),Math.max(b1,b2))>0) {
                double u=end-old+b1-b2,v=3*old-2*b1+b2,w=b1-3*old;
                double disc=v*v-3*u*w,first=1,second=1;
                if(disc>0) {
                    double q=-v-Math.copySign(Math.sqrt(disc),v);
                    double a1=q/(3*u),a2=w/q;
                    if(a1>0 && a1<1) first=a1;
                    if(a2>0 && a2<1) { second=Math.max(first,a2); first=Math.min(first,a2); }
                }
                double start=0,prev=old;
                for(int seg=0;seg<3;seg++) {
                    double stop=seg==0?first:seg==1?second:1;
                    double next=stop==1?end:((u*stop+v)*stop+w)*stop+old;
                    if(prev*next<0) {
                        double lo=start,hi=stop;
                        for(int j=0;j<17;j++) {
                            double mid=(lo+hi)*.5;
                            if((((u*mid+v)*mid+w)*mid+old)*prev>0) lo=mid; else hi=mid;
                        }
                        side(A,B,C,D,rim,(float)((hi+lo)*.5));
                        int n=hits;
                        recordContact(a,b,c,d,rim,true,(float)prev,end);
                        if(hits!=n) return; // 只限制第一次有效命中；在面外的根不能遮住后续命中。
                    }
                    if(stop==1) break;
                    start=stop; prev=next;
                }
                side(A,B,C,D,rim,1);
            }
            recordContact(a,b,c,d,rim,false,end,end);
        }
        private void recordContact(int a,int b,int c,int d,boolean rim,boolean pass,float old,float end) {
            int A=3*a,B=3*b,C=3*c,D=3*d;
            float n2=nx*nx+ny*ny+nz*nz;
            if(n2<1e-12f*gap*gap*gap*gap || !pass && end*end>gap*gap*n2) return;
            // 投影到三角面求重心坐标；边缘相交时则是两条线段各自的长度比例。
            float s=((dy*vz-dz*vy)*nx+(dz*vx-dx*vz)*ny+(dx*vy-dy*vx)*nz)/n2;
            float t=((uy*dz-uz*dy)*nx+(uz*dx-ux*dz)*ny+(ux*dy-uy*dx)*nz)/n2;
            if(rim) t=-t;
            if(s<-.0001f || s>1.0001f || t<-.0001f || t>1.0001f || !rim && s+t>1.0001f) return;
            float wa=rim?s-1:s+t-1,wb=-s,wc=rim?1-t:-t,wd=rim?t:1;
            float mass=wa*wa*mobility[a]+wb*wb*mobility[b]+wc*wc*mobility[c]+wd*wd*mobility[d];
            if(mass<.0001f) return;
            float sq=0;
            for(int k=0;k<3;k++) {
                float e=wa*rest[A+k]+wb*rest[B+k]+wc*rest[C+k]+wd*rest[D+k]; sq+=e*e;
            }
            // 原本贴在一起的滚边不能被人为撑开。用第一次蒙皮后的层间距给厚度设上限。
            float local=thickness==null?gap:gap*(Math.abs(wa)*thickness[a]+Math.abs(wb)*thickness[b]
                +Math.abs(wc)*thickness[c]+Math.abs(wd)*thickness[d])/(2*1.32f);
            float thick=Math.min(local,.78f*(float)Math.sqrt(sq));
            if(thick<gap*.01f || !pass && end*end>=thick*thick*n2) return;
            float inv=Math.copySign(1f/(float)Math.sqrt(n2),old==0?end:old);
            isRim[hits]=rim;
            int j=4*hits++;
            indices[j]=A; indices[j+1]=B; indices[j+2]=C; indices[j+3]=D;
            weights[j]=wa; weights[j+1]=wb; weights[j+2]=wc; weights[j+3]=wd;
            planes[j]=nx*inv; planes[j+1]=ny*inv; planes[j+2]=nz*inv; planes[j+3]=thick;
            if(pass) crossings++;
            if(rim) rimHits++;
            if(hits==LIMIT) limited=true;
        }
        private void project(int j,boolean friction) {
            float x=0,y=0,z=0,mass=0,tx=0,ty=0,tz=0;
            for(int k=j;k<j+4;k++) {
                int p=indices[k]; float w=weights[k]; mass+=w*w*mobility[p/3];
                x+=w*to[p]; y+=w*to[p+1]; z+=w*to[p+2];
                if(friction) { tx+=w*from[p]; ty+=w*from[p+1]; tz+=w*from[p+2]; }
            }
            float a=planes[j],b=planes[j+1],c=planes[j+2],push=planes[j+3]-a*x-b*y-c*z;
            if(!(push>0)) return;
            residual=Math.max(residual,push);
            float drag=0;
            if(friction) {
                tx-=x; ty-=y; tz-=z; float normal=tx*a+ty*b+tz*c;
                tx-=a*normal; ty-=b*normal; tz-=c*normal;
                drag=Math.min(.32f,.24f*push/(float)Math.sqrt(tx*tx+ty*ty+tz*tz+1e-20));
            }
            for(int k=j;k<j+4;k++) {
                int p=indices[k]; float w=mobility[p/3]*weights[k]/mass;
                to[p]+=w*(push*a+drag*tx); to[p+1]+=w*(push*b+drag*ty); to[p+2]+=w*(push*c+drag*tz);
            }
        }
        // 扫描间保留已命中的四元组，重新求接触点和朝向而不是沿用旧法线。新接触从上次扫描的位置扫起。
        void advance(float[] before,float[] predicted,float unit,float h) {
            since+=h;
            boolean refresh=limited || since>=1./60-1e-8;
            for(int i=0;!refresh && i<predicted.length;i++) refresh=Math.abs(predicted[i]-checked[i])>.008f*unit;
            if(refresh) {
                solve(checked,predicted,unit);
                since=0;
            } else {
                from=before; to=predicted; gap=(thickness==null?.0045f:.00594f)*unit;
                int n=hits;
                hits=crossings=rimHits=0;
                for(int i=0;i<n;i++) {
                    int j=i*4;
                    contact(indices[j]/3,indices[j+1]/3,indices[j+2]/3,indices[j+3]/3,isRim[i]);
                }
                relax();
            }
        }
        void remember(float[] finalPose) {
            if(since==0) System.arraycopy(finalPose,0,checked,0,checked.length);
        }
        void solve(float[] before,float[] predicted,float unit) {
            from=before; to=predicted; gap=(thickness==null?.0045f:.00594f)*unit; scale=31/unit;
            hits=crossings=rimHits=work=used=large=0; limited=false;
            Arrays.fill(head,-1);
            for(int i=0;i<count;i++) bin(i,i,i);
            for(int step=0;step<triangles.length && !limited;step+=3) {
                int i=(firstFace+step)%triangles.length;
                query(triangles[i],triangles[i+1],triangles[i+2],-1);
                if(limited) firstFace=(i+3)%triangles.length;
            }
            used=large=0; Arrays.fill(head,-1);
            for(int i=0;i<borders() && !limited;i++) {
                int a=edges[2*i],b=edges[2*i+1];
                query(a,b,b,i); bin(i,a,b);
            }
            relax();
        }
        private void relax() {
            // 反向再迭代，夹在两层间的中间片同时接受两边的推力。
            for(int pass=0;pass<14;pass++) {
                residual=0;
                for(int i=0;i<hits;i++) project(4*((pass&1)==0?i:hits-1-i),pass==0);
                if(pass>=3 && residual<gap*.005f) break;
            }
        }
    }
}
