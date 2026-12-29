package dev.rlpfox.prismweave;

import java.nio.ByteBuffer;
import java.util.Arrays;
import org.joml.Vector3f;

/** 沿绑定尾轴平行搬运截面。每束保留自己的惯性，顶点在相邻两环、两束间连续插值。 */
final class TailCoat {
    static final int SIDES=12, TEXELS=20*SIDES;
    private final int[] joint;
    private final Vector3f[] radial;
    private final float[] radius;
    private final int[] ring;
    private final int size;
    private final Vector3f[] centers;
    TailCoat(int[] joint,Vector3f[] centers,int jointCount) {
        this.joint=joint; this.centers=centers;
        size=joint.length*SIDES;
        ring=new int[jointCount]; Arrays.fill(ring,-1);
        radial=new Vector3f[size]; radius=new float[joint.length];
        Vector3f u=new Vector3f(1,0,0);
        for(int i=0;i<joint.length;i++) {
            ring[joint[i]]=i;
            var t=new Vector3f(centers[Math.min(i+1,joint.length-1)]).sub(centers[Math.max(i-1,0)]);
            if(t.lengthSquared()<1e-14f) t.set(centers[i]).sub(centers[i-1]);
            t.normalize();
            if(Math.abs(u.dot(t))>.99f) u.set(0,Math.abs(t.y)<.9f?1:0,Math.abs(t.y)<.9f?0:1);
            u.fma(-u.dot(t),t).normalize();
            var v=t.cross(u,new Vector3f());
            for(int j=0;j<SIDES;j++) {
                double angle=j*2*Math.PI/SIDES;
                radial[i*SIDES+j]=new Vector3f(u).mul((float)Math.cos(angle)).fma((float)Math.sin(angle),v);
            }
        }
    }
    // 只在读入外毛材质时编码；轴向由原蒙皮权重给出，不会把回折的尾尖绑到附近的尾根。
    int bind(ByteBuffer data,int first,int count,int stride) {
        var p=new Vector3f(); int used=0;
        for(int pass=0;pass<2;pass++) for(int j=first*stride;j<(first+count)*stride;j+=stride) {
            float f=0,w=0;
            for(int k=0;k<16;k+=4) {
                int r=ring[(int)data.getFloat(j+36+k)]; if(r<0) continue;
                float a=data.getFloat(j+52+k); w+=a; f+=r*a;
            }
            if(w<.001f) continue;
            f=Math.clamp(f/w,0,joint.length-1); int i=Math.min((int)f,joint.length-2);
            p.set(data.getFloat(j),data.getFloat(j+4),data.getFloat(j+8)).fma(f-i-1,centers[i]).fma(i-f,centers[i+1]);
            int at=i*SIDES;
            float x=p.dot(radial[at]),y=p.dot(radial[at+3]);
            float r=(float)Math.hypot(x,y);
            if(pass==0) { radius[i]=Math.max(r,radius[i]); radius[i+1]=Math.max(r,radius[i+1]); continue; }
            float angle=(float)(Math.atan2(y,x)*SIDES/(2*Math.PI)); if(angle<0) angle+=SIDES;
            float fullness=Math.clamp(r/Math.max(1e-7f,.82f*Math.max(radius[i],radius[i+1])),0,1);
            float outer=fullness*fullness*(3-2*fullness)*Math.min(1,f*.38f)*w;
            if(!(outer>.001f)) continue;
            pack(data,j+40,angle/16); pack(data,j+44,f/32); pack(data,j+48,outer); used++;
        }
        return used;
    }
    private static void pack(ByteBuffer data,int at,float x) {
        data.putFloat(at,(int)data.getFloat(at)+Math.clamp(Math.round(x*8192),0,8191)/8192f);
    }
    // 两束的相对运动是一条线段。取首次触及间距的法线，只消去相向速度，保留梳过时的滑动。
    static boolean sweep(float[] start,float[] p,float[] v,int a,int b,float gap,float wet) {
        float x=start[a]-start[b],y=start[a+1]-start[b+1],z=start[a+2]-start[b+2];
        float dx=p[a]-p[b],dy=p[a+1]-p[b+1],dz=p[a+2]-p[b+2];
        if((x>gap && dx>gap)||(x< -gap && dx< -gap)||(y>gap && dy>gap)||(y< -gap && dy< -gap)
            ||(z>gap && dz>gap)||(z< -gap && dz< -gap)) return false;
        float u=dx-x,w=dy-y,l=dz-z;
        double c=x*x+y*y+z*z-gap*gap;
        if(c>0) {
            double dot=x*u+y*w+z*l;
            if(dot>=0) return false;
            double disc=dot*dot-(u*u+w*w+l*l)*c;
            if(disc<0) return false;
            double t=c/(-dot+Math.sqrt(disc));
            if(t>1) return false;
            x+=t*u; y+=t*w; z+=t*l;
        } else if(x*x+y*y+z*z<1e-18f) {
            x=dx; y=dy; z=dz;
            if(x*x+y*y+z*z<1e-18f) x=1;
        }
        float inv=1/(float)Math.sqrt(x*x+y*y+z*z); x*=inv; y*=inv; z*=inv;
        float push=.5f*(gap-x*dx-y*dy-z*dz);
        if(push<=0) return false;
        float vn=x*(v[a]-v[b])+y*(v[a+1]-v[b+1])+z*(v[a+2]-v[b+2]);
        for(int i=0;i<3;i++) {
            float normal=i==0?x:i==1?y:z;
            float impulse=.5f*(Math.min(0,vn)*normal+(.08f+.37f*wet)*(v[a+i]-v[b+i]-vn*normal));
            p[a+i]+=push*normal; p[b+i]-=push*normal;
            v[a+i]-=impulse; v[b+i]+=impulse;
        }
        return true;
    }
    @FunctionalInterface interface WaterProbe { boolean under(float x,float y,float z); }
    final class State {
        private final float[] target=new float[3*size],prior=target.clone(),pos=target.clone(),vel=target.clone(),out=target.clone();
        private final float[] soak=new float[size],wet=new float[size];
        private final boolean[] dipped=new boolean[size];
        // 在游戏刻边界读取上一次真正显示的毛束位置，子步中不再访问世界。
        void sampleWater(WaterProbe probe) {
            if(!Double.isFinite(last)) return;
            for(int i=0;i<size;i++) dipped[i]=probe.under(lastContact[3*i],lastContact[3*i+1],lastContact[3*i+2]);
        }
        float moisture(int a) { return wet[a]; }
        private void moisture(float dt,float rain) {
            float absorb=(float)(1-Math.exp(-6*dt)),dry=(float)Math.exp(-.23*dt);
            for(int i=0;i<size;i++) {
                soak[i]=dipped[i]?soak[i]+(1-soak[i])*absorb:soak[i]*dry;
                wet[i]=Math.max(rain,soak[i]);
            }
        }
        private final float[] start=target.clone(),bounds=new float[6*joint.length];
        private void separate(float unit) {
            float gap=.0032f*unit;
            // 用每环整个运动区间的包围盒剔除远处毛束，尾尖折回尾根时仍会参与碰撞。
            for(int r=0;r<joint.length;r++) {
                int k=6*r;
                for(int l=0;l<3;l++) {
                    float lo=Float.POSITIVE_INFINITY,hi=Float.NEGATIVE_INFINITY;
                    for(int a=3*r*SIDES+l;a<3*(r+1)*SIDES;a+=3) {
                        lo=Math.min(lo,Math.min(start[a],pos[a])); hi=Math.max(hi,Math.max(start[a],pos[a]));
                    }
                    bounds[k+l]=lo-gap; bounds[k+l+3]=hi;
                }
            }
            for(int r=0;r<joint.length;r++) for(int s=r;s<joint.length;s++) {
                int i=6*r,k=6*s;
                if(bounds[i]>bounds[k+3] || bounds[k]>bounds[i+3] || bounds[i+1]>bounds[k+4] || bounds[k+1]>bounds[i+4]
                    || bounds[i+2]>bounds[k+5] || bounds[k+2]>bounds[i+5]) continue;
                for(int j=0;j<SIDES;j++) for(int q=s==r?j+2:0;q<SIDES;q++) {
                    if(r==s && q-j==SIDES-1) continue;
                    int a=r*SIDES+j,b=s*SIDES+q;
                    float water=.5f*(wet[a]+wet[b]);
                    sweep(start,pos,vel,3*a,3*b,gap-.0011f*unit*water,water);
                }
            }
        }
        private final Vector3f n=new Vector3f();
        private double last=Double.NaN;
        void reset() { last=Double.NaN; releaseWraps(); Arrays.fill(dipped,false); Arrays.fill(soak,0); Arrays.fill(wet,0); }
        void releaseWraps() { coupling.wraps.clear(); released=0; }
        int wrapped() { return coupling.wraps.active; }
        private final float[] contact=target.clone(),lastContact=target.clone();
        private final float[] from=target.clone(),to=target.clone(),predicted=target.clone(),reaction=target.clone();
        private final CoatContact coupling=new CoatContact();
        private boolean fresh,continuous;
        private float elapsed;
        int clothHits,released;
        boolean limited;
        void predict(ByteBuffer pose,double now,float unit,PreviewAir air,FabricContacts world) {
            fresh=continuous=false;
            SpringChain tail=world.chains[0];
            if(!tail.active) { reset(); clothHits=0; limited=false; return; }
            for(int a=0;a<size;a++) {
                int r=a/SIDES,k=48*joint[r]; var v=radial[a];
                for(int l=0;l<3;l++,k+=16) n.setComponent(l,pose.getFloat(k)*v.x+pose.getFloat(k+4)*v.y+pose.getFloat(k+8)*v.z);
                float len=n.length();
                if(!(len>1e-8f)) n.zero(); else n.div(len);
                float depth=Math.min(.175f*unit,.75f*radius[r]*len);
                for(int l=0;l<3;l++) target[3*a+l]=(float)tail.position[3*r+l]+depth*n.get(l);
            }
            if(last==now && Arrays.equals(target,prior)) return;
            double dt=now-last;
            boolean cut=!(dt>1e-7 && dt<=.11) || !tail.continuous;
            if(cut) {
                if(dt<0) reset(); else releaseWraps();
                System.arraycopy(target,0,pos,0,pos.length); Arrays.fill(vel,0);
            }
            fresh=true; continuous=!cut; elapsed=cut?0:(float)dt;
            clothHits=0; limited=false;
            Arrays.fill(reaction,0);
            System.arraycopy(lastContact,0,from,0,from.length);
            moisture(elapsed,(float)air.wetness);
            int steps=cut?0:(int)Math.ceil(dt*144);
            for(int step=1;step<=steps;step++) {
                float t=(float)step/steps,h=(float)(dt/steps);
                System.arraycopy(pos,0,start,0,pos.length);
                for(int a=0;a<size;a++) {
                    int i=a/SIDES,j=a%SIDES; float u=(float)i/(joint.length-1);
                    float w=(54-27*u)*(1+.14f*(float)Math.sin(4.7*j+.23*i)),damping=.52f+.08f*(j%3)+.82f*wet[a];
                    float inv=1/(1+h*(2*damping*w+h*w*w));
                    for(int l=0;l<3;l++) {
                        int k=3*a+l;
                        float anchor=prior[k]+t*(target[k]-prior[k]);
                        float flow=(float)(l==0?air.windX:l==2?air.windZ:0)*unit*(.055f+.085f*u);
                        vel[k]=(vel[k]+h*w*w*(anchor+flow-pos[k]))*inv;
                        pos[k]+=h*vel[k]; out[k]=pos[k]-anchor;
                    }
                    // 限制高速反扫时的拖长，速度一并收敛，避免急停后积攒过大的弹力。
                    int b=a*3; float length=(float)Math.sqrt(out[b]*out[b]+out[b+1]*out[b+1]+out[b+2]*out[b+2]);
                    float limit=unit*(.006f+.056f*u)*(1+.13f*(float)Math.cos(j*2.5));
                    if(length>limit) for(int k=b;k<b+3;k++) {
                        float s=limit/length; pos[k]-=(1-s)*out[k]; out[k]*=s; vel[k]*=s;
                    }
                }
                // 轴向拉住前后毛根，横向较松；湿毛提高束间梳理力，聚成顺滑毛簇。
                for(int a=0;a<size;a++) for(int l=0;l<3;l++) {
                    int k=3*a+l;
                    float ax=out[a<SIDES?k:k-3*SIDES]+out[a+SIDES>=size?k:k+3*SIDES];
                    float az=out[a%SIDES==0?k+3*(SIDES-1):k-3]+out[a%SIDES==SIDES-1?k-3*(SIDES-1):k+3];
                    pos[k]+=h*((20+30*wet[a])*(ax-2*out[k])+(8+36*wet[a])*(az-2*out[k]));
                }
                separate(unit);
            }
            for(int a=0;a<size;a++) {
                int i=a/SIDES,b=3*a; float u=(float)i/(joint.length-1);
                n.set(target[b]-(float)tail.position[3*i],target[b+1]-(float)tail.position[3*i+1],target[b+2]-(float)tail.position[3*i+2]);
                float depth=n.length(); if(depth>1e-8f) n.div(depth);
                float normal=0;
                for(int l=0;l<3;l++) { out[b+l]=pos[b+l]-target[b+l]; normal+=n.get(l)*out[b+l]; }
                // 回弹沿毛面滑动为主；迎风压紧、背风蓬起，并在靠身体处压扁外毛。
                float puff=depth*(.065f+.052f*u)*(1-.68f*wet[a])+Math.clamp(normal,-.23f*depth,.19f*depth)-normal;
                for(int l=0;l<3;l++) out[b+l]+=n.get(l)*puff;
                tail.comb(target,out,b,unit);
                // 沿每一束上帧的真实接触点扫向新位置，紧贴墙时只压缩这一侧的毛层。
                for(int k=b;k<b+3;k++) contact[k]=target[k]+out[k];
                world.surface(cut?target:lastContact,contact,b,.009*unit);
                float distance=0;
                for(int k=b;k<b+3;k++) { float d=contact[k]-target[k]-out[k]; distance+=d*d; }
                float compress=Math.min(1,.035f*unit/(float)Math.sqrt(distance+1e-20));
                for(int k=b;k<b+3;k++) {
                    float delta=(contact[k]-target[k]-out[k])*compress;
                    float shift=out[k]+delta;
                    contact[k]=target[k]+shift;
                    pos[k]+=delta*.45f;
                }
            }
            last=now; System.arraycopy(target,0,prior,0,target.length);
        }
        // 由布料每个小步调用。毛束与面片同时更新，接触位移随下一段轨迹传下去。
        void couple(int[] faces,byte[] openEdges,float[] mass,HemMesh.Fabric[] fabric,float[] old,float[] x,float u,float h,float unit,FabricContacts world) {
            if(!continuous) return;
            for(int r=0;r<joint.length;r++) for(int k=0;k<3;k++) {
                float curve=world.tailCurve(3*r+k,u);
                for(int j=r*SIDES*3+k;j<(r+1)*SIDES*3;j+=3)
                    to[j]=predicted[j]=lastContact[j]+u*(contact[j]-lastContact[j])+curve+reaction[j];
            }
            coupling.solve(faces,mass,fabric,old,x,from,to,wet,unit,openEdges,h);
            released+=coupling.wraps.released;
            clothHits+=coupling.hits; limited|=coupling.limited;
            for(int j=0;j<to.length;j+=3) {
                if(to[j]!=predicted[j] || to[j+1]!=predicted[j+1] || to[j+2]!=predicted[j+2]) {
                    world.surface(from,to,j,.009*unit);
                    float length=0;
                    for(int k=j;k<j+3;k++) {
                        reaction[k]+=to[k]-predicted[k]; length+=reaction[k]*reaction[k];
                    }
                    float clamp=Math.min(1,.028f*unit/(float)Math.sqrt(length+1e-20));
                    for(int k=j;k<j+3;k++) {
                        to[k]-=(1-clamp)*reaction[k]; reaction[k]*=clamp;
                    }
                }
            }
            System.arraycopy(to,0,from,0,to.length);
        }
        void commit(ByteBuffer upload,float unit) {
            int base=upload.capacity()-16*TEXELS;
            if(!Double.isFinite(last)) {
                for(int i=0;i<size;i++) upload.putLong(base+i*16,0).putLong(base+i*16+8,0);
                return;
            }
            if(!fresh) return;
            float feedback=.28f/Math.max(elapsed,1f/120);
            for(int i=0;i<size;i++) {
                int j=3*i;
                float sq=0;
                for(int k=j;k<j+3;k++) {
                    out[k]=contact[k]-target[k]+reaction[k]; sq+=out[k]*out[k];
                }
                float clamp=Math.min(1,.127f*unit/(float)Math.sqrt(sq+1e-20));
                for(int k=j;k<j+3;k++) {
                    float shift=out[k]*clamp;
                    lastContact[k]=target[k]+shift;
                    // 将布料的反作用写回弹簧，而不只是挪动渲染顶点。
                    pos[k]+=.75f*reaction[k];
                    vel[k]+=Math.clamp(feedback*reaction[k],-unit,unit);
                    upload.putFloat(base+i*16+4*(k-j),shift);
                }
            }
            fresh=continuous=false;
        }
    }
}
