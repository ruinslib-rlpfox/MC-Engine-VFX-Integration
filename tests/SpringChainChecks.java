package dev.rlpfox.prismweave;

import java.util.*;

public final class SpringChainChecks {
    static void require(boolean ok) { if(!ok) throw new AssertionError(); }
    static double length(double[] a,int j) {
        return Math.hypot(Math.hypot(a[j]-a[j-3],a[j+1]-a[j-2]),a[j+2]-a[j-1]);
    }
    static void lengths(SpringChain c,double[] x) {
        for(int i=0;i<3;i++) require(c.target[i]==x[i]);
        for(int i=3;i<x.length;i+=3) {
            double len=length(c.target,i),dot=0;
            require(Math.abs(len-length(x,i))<1e-8);
            for(int j=i;j<i+3;j++) dot+=(c.target[j]-c.target[j-3])*(x[j]-x[j-3]);
            require(dot>=.907*len*len);
        }
    }
    static double run(int fps,boolean hair) {
        var c=new SpringChain(hair?18:20,hair);
        int tip=c.target.length-3;
        double peak=0,sum=0,overshoot=0;
        for(int i=0;i<=fps*3;i++) {
            double t=(double)i/fps;
            for(int j=0;j<c.target.length;j+=3) {
                c.target[j]=.21*(1-Math.cos(Math.min(t,1)*Math.PI*3));
                c.target[j+1]=j/60.;
            }
            double[] x=c.solve(t); lengths(c,x);
            double lag=Math.abs(x[tip]-c.target[tip]);
            peak=Math.max(lag,peak); sum+=lag/fps;
            if(t>1) overshoot=Math.max(overshoot,x[tip]-.42);
            if(i==3*fps) require(lag<1e-5);
            require(Arrays.equals(x.clone(),c.solve(t)));
        }
        require(peak>.015 && overshoot>0);
        c.target[0]+=.02; require(Arrays.equals(c.target,c.solve(3)));
        c.target[0]+=3; require(Arrays.equals(c.target,c.solve(3.01)));
        c.target[0]-=.02; require(Arrays.equals(c.target,c.solve(3.3)));
        c.target[0]-=.04; require(Arrays.equals(c.target,c.solve(1)));
        return sum;
    }
    static void environment() {
        var tail=new SpringChain(20,false);
        for(int i=0;i<20;i++) tail.target[3*i]=.05*i;
        double peak=0;
        for(int i=0;i<=240;i++) {
            double z=.32-.24*Math.pow(Math.sin(i*Math.PI/240),2);
            tail.clearBody(); tail.capsule(.5,-.1,z,.5,.1,z,.15);
            var p=tail.solve(i/60.);
            for(int j=3;j<p.length;j+=3) {
                require(Math.abs(length(p,j)-.05)<1e-8);
                require(Math.hypot(p[j]-.5,p[j+2]-z)>.149999);
                peak=Math.max(peak,Math.abs(p[j+2]));
            }
            if(i==240) require(Math.abs(p[32])<.001);
        }
        require(peak>.069);
        var air=new PreviewAir(); var hair=new SpringChain(18,true);
        for(int i=0;i<18;i++) hair.target[3*i+1]=-.05*i;
        air.speed=5.6; air.exposure=1;
        for(int i=0;i<=60;i++) {
            air.update(i/60.,0,0,i*.04,1);
            hair.windX=air.windX; hair.windZ=air.windZ;
            var x=hair.solve(i/60.); lengths(hair,x);
            if(i==60) {
                System.out.printf("发尾水平偏移 %.4f %.4f；衣摆展开 %.4f 弧度 %.4f%n",x[51],x[53],air.hem,air.lift(.9));
                require(Math.hypot(x[51],x[53])>.015 && air.hem>.98 && air.lift(.9)>.3);
            }
        }
        double wind=air.windX; air.speed=0; air.exposure=0;
        air.update(1,0,0,0,1); require(air.windX==wind);
        for(int i=61;i<=180;i++) air.update(i/60.,0,0,2.4,1);
        require(air.hem<.001 && Math.abs(air.windX)<.001);
        air.update(0,0,0,0,1); require(air.hem==0);
        System.out.printf("胶囊挤入与回稳、发尾受力、衣摆启停通过；最大侧移 %.3f%n",peak);
    }
    public static void main(String[] args) {
        if(args.length>0) {
            var input=new Scanner(System.in).useLocale(Locale.ROOT);
            var chain=new SpringChain(20,false); var hair=new SpringChain(18,true);
            var air=new PreviewAir(); var output=new double[139];
            while(input.hasNextDouble()) {
                double time=input.nextDouble();
                for(int j=0;j<60;j++) chain.target[j]=input.nextDouble();
                for(int j=0;j<54;j++) hair.target[j]=input.nextDouble();
                chain.clearBody();
                for(int i=0;i<4;i++) chain.capsule(input.nextDouble(),input.nextDouble(),input.nextDouble(),input.nextDouble(),input.nextDouble(),input.nextDouble(),input.nextDouble());
                air.exposure=1; air.speed=4.6; air.bodyYaw=.7*Math.sin(2*time);
                air.update(time,0,0,0,1); hair.windX=air.windX; hair.windZ=air.windZ;
                double[] x=chain.solve(time); lengths(chain,x);
                double[] y=hair.solve(time); lengths(hair,y);
                System.arraycopy(x,0,output,0,60); System.arraycopy(y,0,output,60,54);
                int n=114;
                for(int count:new int[]{12,7,6}) for(int k=0;k<count;k++) output[n++]=air.bend(k,count);
                System.out.println(Arrays.toString(output));
            }
            return;
        }
        environment();
        for(boolean hair:new boolean[]{false,true}) {
            double ref=run(240,hair);
            for(int fps:new int[]{25,60,144,240}) {
                double error=Math.abs(run(fps,hair)/ref-1);
                System.out.printf("%s %d 帧，累计滞后偏差 %.2f%%%n",hair?"发尾":"狐尾",fps,error*100);
                require(error<.08);
            }
        }
    }
}
