package dev.rlpfox.prismweave;

import java.nio.*;
import java.nio.file.*;
import java.util.*;
import static dev.rlpfox.prismweave.FabricContactsChecks.require;

public final class Prism134Checks {
    static float[] fold(double a) {
        return new float[]{0,0,0, .1f,0,0, .03f,.08f,0, .07f,(float)(-.08*Math.cos(a)),(float)(-.08*Math.sin(a))};
    }
    static double angle(float[] p) { return HemFolds.angle(p,0,3,6,9,null); }
    static HemFolds.State hinge(HemMesh.Fabric cloth) {
        var f=new HemMesh.Fabric[4]; Arrays.fill(f,cloth);
        return new HemFolds(new int[]{0,1,2,3},new float[]{0,0,0,1},f).new State();
    }
    static void hinges() {
        double[] g=new double[12];
        for(double a:new double[]{-3.1,-1.4,0,.4,2.1,3.12}) {
            float[] p=fold(a);
            require(Math.abs(HemFolds.angle(p,0,3,6,9,g)-a)<1e-6,"折角符号错误");
            for(int j=0;j<12;j++) {
                float orig=p[j]; p[j]=orig+.00002f; double hi=angle(p); float x=p[j];
                p[j]=orig-.00002f; double slope=(hi-angle(p))/(x-p[j]); p[j]=orig;
                require(Math.abs(slope-g[j])<.006,"折角梯度错误 "+j+" "+slope+" / "+g[j]);
            }
        }
        for(int sign:new int[]{-1,1}) {
            float[] guide=fold(0); var h=hinge(HemMesh.Fabric.WEAVE);
            for(int j=0;j<240;j++) {
                float[] p=fold(sign*1.45); h.project(p,guide,1f/120,1);
                require(Math.abs(angle(p))<1.45 && Arrays.equals(p,0,9,guide,0,9),"抗弯方向或固定端错误");
            }
            require(sign*h.memory(0)>.4 && Math.abs(h.memory(0))<.561,"未记住有向折痕");
            float[] p=guide.clone(); for(int j=0;j<60;j++) h.project(p,guide,1f/120,1);
            require(sign*angle(p)>.38,"卸力后丢失折痕");
            h.clear(); require(h.memory(0)==0,"重置残留");
            p=fold(-3.13); h.project(p,fold(3.13),1f/120,1);
            require(angle(p)<-3.13 && h.memory(0)==0,"跨越正负半周绕远");
            p=new float[12]; h.project(p,guide,1f/120,1);
            require(Arrays.equals(p,new float[12]),"退化面非法");
        }
        float[] silk=fold(.22),trim=silk.clone();
        hinge(HemMesh.Fabric.SILK).project(silk,fold(0),1f/120,1);
        hinge(HemMesh.Fabric.TRIM).project(trim,fold(0),1f/120,1);
        require(angle(trim)<angle(silk),"材质抗弯没有区别");
        System.out.println("72 个折角梯度、双向回弹、塑性记忆、跨半周、退化面与材质检查通过");
    }
    static void fur() {
        float[] start={-.08f,0,0,.08f,0,0}; float gap=.0032f,slide=10;
        for(int wet=0;wet<=1;wet++) {
            float[] end={.08f,0,0,-.08f,0,0},v={8,2,0,-8,-2,0};
            require(TailCoat.sweep(start,end,v,0,3,gap,wet),"快速毛束错过");
            require(end[3]-end[0]>=gap-1e-6 && Math.abs(v[0]-v[3])<1e-6,"毛束穿越或相向加速");
            require(v[1]-v[4]<slide && v[1]+v[4]==0,"梳理摩擦未增强"); slide=v[1]-v[4];
        }
        float[] miss={.08f,.01f,0,-.08f,0,0};
        require(!TailCoat.sweep(start,miss,new float[6],0,3,gap,0),"擦肩误判");
        float[] same=new float[6];
        require(TailCoat.sweep(new float[6],same,new float[6],0,3,gap,0) && Math.abs(same[0]-same[3])>=gap,"重合未分离");
        System.out.println("高速交叉、擦肩、重合与湿毛摩擦通过");
    }
    static void coupling() {
        int[] face={0,1,2};
        var cloth=new HemMesh.Fabric[3]; Arrays.fill(cloth,HemMesh.Fabric.WEAVE);
        float[] sheet={-.1f,-.1f,0, .1f,-.1f,0, 0,.1f,0};
        var contact=new CoatContact(); float friction=0;
        for(int wet=0;wet<=1;wet++) {
            float[] x=sheet.clone(), p={.02f,0,-.01f},start={0,0,.045f};
            contact.solve(face,new float[]{0,1,1},cloth,sheet,x,start,p,new float[]{wet},1);
            require(contact.hits==1 && !contact.limited,"毛束高速穿面漏检");
            require(x[8]<0 && x[5]<0 && p[2]>0 && Arrays.equals(x,0,3,sheet,0,3),"双向反力或固定端失效");
            require(x[6]>friction && p[0]<.02,"湿毛拖拽没有增强"); friction=x[6];
        }
        float[] move=sheet.clone(),end={0,0,.025f};
        for(int i=2;i<9;i+=3) move[i]=.04f;
        contact.solve(face,new float[3],cloth,sheet,move,end.clone(),end,new float[1],1);
        require(contact.hits==1 && end[2]>.0549 && move[2]==.04f,"运动布片反扫毛束失败");
        for(float y:new float[]{-.106f,-.119f}) {
            float[] edge={0,y,0};
            contact.solve(face,new float[3],cloth,sheet,sheet.clone(),edge.clone(),edge,new float[1],1);
            require((contact.hits==1)==(y>-.11f),"边缘接触判定错误");
        }
        float[] many=new float[720],next=many.clone(); Arrays.fill(many,10); Arrays.fill(next,10);
        for(int i=717;i<720;i++) { many[i]=i==719?.02f:0; next[i]=0; }
        contact.solve(face,new float[3],cloth,sheet,sheet.clone(),many,next,new float[240],1);
        require(contact.hits==1 && next[719]>.0149 && contact.tests<10,"末环毛束过滤错误");
        System.out.println("毛布双向挤压、湿毛拖拽、固定端、反向运动、边缘与第 240 束筛选通过");
    }
    static void wrap() {
        int[] faces={0,1,2}; byte[] open={1};
        float[] sheet={-.10f,0,0, .10f,0,0, 0,.12f,0}, mass={0,1,1};
        var cloth=new HemMesh.Fabric[3]; Arrays.fill(cloth,HemMesh.Fabric.WEAVE);
        int n=TailCoat.SIDES,p=n*3;
        float drag=0;
        for(int water=0;water<=1;water++) {
            var c=new CoatContact(); float[] fur=new float[9*n],wet=new float[3*n];
            Arrays.fill(fur,1); Arrays.fill(wet,water);
            for(int j=0;j<3;j++) {
                fur[j*p]=0; fur[j*p+1]=j==1?-.016f:.027f; fur[j*p+2]=(1-j)*.034f;
            }
            // 内部边不能形成挂点，即使几何形状相同。
            for(int k=0;k<16;k++) c.solve(faces,mass,cloth,sheet,sheet.clone(),fur,fur.clone(),wet,1,new byte[1],1f/120);
            require(c.wraps.grip(n)==0,"内侧接缝误缠绕");
            for(int k=0;k<16;k++) c.solve(faces,mass,cloth,sheet,sheet.clone(),fur,fur.clone(),wet,1,open,1f/120);
            require(c.wraps.active==1 && c.wraps.grip(n)>.99,"未识别布边包角");
            float[] to=fur.clone(),x=sheet.clone(); to[p]=.011f;
            c.solve(faces,mass,cloth,sheet,x,fur,to,wet,1,open,1f/120);
            require(x[3]>.1f && to[p]<.011f && Arrays.equals(x,0,3,sheet,0,3),"缠绕双向反力错误");
            require(.011f-to[p]>drag && to[p]>.004f,"湿态摩擦或沿边滑动失效"); drag=.011f-to[p];
            float[] loose=fur.clone(); loose[2*p+2]=.034f;
            int released=0;
            for(int k=0;k<18;k++) {
                c.solve(faces,mass,cloth,sheet,sheet.clone(),loose,loose.clone(),wet,1,open,1f/120);
                if(k==1) require(c.wraps.grip(n)>0 && c.wraps.grip(n)<1,"未逐步解缠");
                released+=c.wraps.released;
            }
            require(released==1 && c.wraps.grip(n)==0,"松开后残留约束或重复挂住");
            for(int k=0;k<16;k++) c.solve(faces,mass,cloth,sheet,sheet.clone(),fur,fur.clone(),wet,1,open,1f/120);
            require(c.wraps.active==1,"无法重新缠绕");
            to=fur.clone(); to[p+1]=-.11f;
            c.solve(faces,mass,cloth,sheet,sheet.clone(),fur,to,wet,1,open,1f/120);
            require(c.wraps.released==1 && to[p+1]==-.11f,"强拉后仍被锁住");
            c.wraps.clear();
            float[] straight=fur.clone(); straight[1]=straight[2*p+1]=-.016f;
            for(int k=0;k<16;k++) c.solve(faces,mass,cloth,sheet,sheet.clone(),straight,straight.clone(),wet,1,open,1f/120);
            require(c.wraps.grip(n)==0,"擦边误挂");
        }
        System.out.println("布边包角、干湿滑移、固定端、分步解缠、再挂、强拉和擦边检查通过");
    }
    static void glass(Path dir) throws Exception {
        var s=new MoonShadow(); int w=MoonShadow.WIDTH,h=MoonShadow.SIZE;
        int center=w*(h/2)+5*h+h/2;
        float[] glass={-2,-2,-2,2,2,-1.7f,0x0033ff, -1,-1,-1,1,1,-.7f,0xff2200};
        var test=new MoonShadow.Scene(0,0,0,new float[]{-1,-1,-1.5f,1,1,-1.25f},glass,new int[441],0);
        s.draw(test,0,0,0);
        require(s.filter[center]==.7f && s.color[center]==0xff2200 && s.depth[center]==1.25f,"玻璃最近层与不透明遮挡混淆");
        require(s.optics[1][center]==0 && s.layers==2,"中央应被墙截断，墙外仍可见两层");
        var stack=new float[]{-1,-1,-3,1,1,-2.7f,0x111111,-1,-1,-1,1,1,-.7f,0x222222,
            -1,-1,-5,1,1,-4.7f,0x333333,-1,-1,-2,1,1,-1.7f,0x444444,-1,-1,-4,1,1,-3.7f,0x555555};
        s.draw(new MoonShadow.Scene(0,0,0,new float[0],stack,new int[441],0),0,0,0);
        require(s.layers==4 && s.dye[3][center]==0x555555 && s.dye[0][center]==0x222222,"四层排序或预算错误");
        for(int j=0;j<4;j++) {
            int code=(int)s.optics[j][center];
            require((code>>22)==2 && ((code>>13)&511)==77 && (code&8191)==Math.round((.7f+j)*256),"入射法轴或光程丢失");
        }
        s.draw(new MoonShadow.Scene(0,0,0,new float[0]),0,0,0);
        require(s.filter[center]==64 && s.color[center]==0 && s.glassFaces==0,"拆除玻璃残色");
        s.draw(new MoonShadow.Scene(0,0,0,new float[0],new float[]{-.4f,-.4f,-2,.4f,.4f,-1.7f,0x223344},new int[441],0),0,0,0);
        require(s.glassFaces==(1<<5),"彩玻方向没有正确裁剪");
        // 预览用真实六面投影：左红右蓝，中间一条实体竖梁；第二槽无滤色。
        float[] split={5,8,9.4f,10.5f,17,9.6f,0xf33427, 10.5f,8,9.4f,16,17,9.6f,0x345ce7};
        float[] post={10.41f,8,9.7f,10.59f,17,9.8f};
        int slot=w*MoonShadow.HEIGHT;
        var out=ByteBuffer.allocate(4*(slot*2+w)).order(ByteOrder.LITTLE_ENDIAN);
        var buffer=out.asFloatBuffer();
        s.draw(new MoonShadow.Scene(0,0,0,post,split,new int[441],0),10.5,13.5,10.5); s.pack(buffer);
        s.draw(new MoonShadow.Scene(0,0,0,new float[0]),10.5,13.5,10.5); s.pack(buffer.position(slot));
        buffer.position(slot*2);
        for(int j=0;j<441;j++) buffer.put(1<<10);
        Files.createDirectories(dir); Files.write(dir.resolve("prism134.bin"),out.array());
        System.out.println("染色玻璃最近层、实体遮挡、拆除刷新、双槽图集通过");
    }
    public static void main(String[] args) throws Exception {
        var budget=new DomainBudget(); long now=1;
        require(!budget.sample(now),"神域开始即降载");
        for(int i=1;i<=5;i++) require(budget.sample(now+=32_000_000L)==(i==5),"连续掉帧降载时机错误");
        for(int i=1;i<=90;i++) require(budget.sample(now+=16_000_000L)==(i<90),"稳定后恢复时机错误");
        require(!budget.sample(now+2_000_000_000L),"暂停时间计入掉帧");
        System.out.println("神域连续慢帧降载、稳定恢复、暂停隔离通过");
        require(budget.scale(1920,1080,2,false)==.5,"全高清不应过度降载");
        require(budget.scale(3840,2160,3,false)<.36 && budget.scale(3840,2160,3,true)<.17,"超高清采样超预算");
        hinges(); fur(); coupling(); wrap(); glass(Path.of(args[0]));
        HemMeshChecks.patch(); Layers131Checks.main(args); Moon132Checks.main(args);
        if(args.length>1) Physics132Checks.main(new String[]{args[1]});
        else { Physics132Checks.crossTwice(); Physics132Checks.crush(); }
    }
}
