package dev.rlpfox.prismweave;

import static dev.rlpfox.prismweave.FxTimeline.*;
import static dev.rlpfox.prismweave.FxLayout.*;

/** 曲线的纵轴根据当前通道自动取景。拖动期间固定纵轴，不让控制点从鼠标下滑走。 */
final class FxCurve {
    final FxStrip strip;
    final int top,bottom;
    final float low,high;
    final Channel channel;
    FxCurve(FxStrip strip,int height,Track t,Channel channel){
        this.strip=strip;this.channel=channel;top=strip.top+22;bottom=height-53;
        float extent=channel==Channel.ALPHA?1:channel==Channel.GAIN?4:2;
        for(var k:t.keys())if(k.channel()==channel)extent=Math.max(extent,(float)Math.ceil(Math.abs(k.value())*1.1));
        high=Math.min(channel.max,extent);low=Math.max(channel.min,-extent);
    }
    int y(float value){return bottom-Math.round((value-low)*(bottom-top)/(high-low));}
    float value(double y){
        double v=low+(bottom-y)*(high-low)/(bottom-top);
        return Math.clamp(Math.round(v*100)/100f,channel.min,channel.max);
    }
    int closest(Track t,double mx,double my){
        double best=49;int frame=-1;
        for(var k:t.keys())if(k.channel()==channel){
            double dx=strip.px(t.start()+k.frame())-mx,dy=y(k.value())-my;
            if(dx*dx+dy*dy<best){frame=k.frame();best=dx*dx+dy*dy;}
        }
        return frame;
    }
    void draw(FxLayout ui,Track t,int frame){
        int left=strip.left,right=strip.right;
        ui.boxes.add(new Box(left,top-4,right-left,bottom-top+9,0xff122336,0,"","curveArea",false));
        ui.label(8,top-4,left-14,channel.title+"  "+FxStrip.value(high),MINT);
        ui.label(8,bottom-6,left-12,FxStrip.value(low),DIM);
        ui.label(8,(top+bottom)/2-6,left-12,"双击加点",DIM);
        for(int j=0;j<=4;j++)ui.rect(left,top+(bottom-top)*j/4,right-left,1,j==2?LINE:SOFT);
        for(int j=0;j<8;j++)ui.rect(left+(right-left)*j/8,top,1,bottom-top,SOFT);
        int start=Math.max(strip.base,t.start()),end=Math.min(strip.base+strip.span-1,t.end()-1);
        if(start>end)return;
        int x0=strip.px(start),x1=strip.px(end);ui.rect(x0,top,Math.max(1,x1-x0),bottom-top,0x141fbbaa);
        // 密集区按像素抽样，放大后逐帧绘制。曲线直接复用播放时的采样器。
        int prevX=x0,prevY=y(t.sample(channel,start-t.start()));
        int steps=Math.min(Math.max(1,end-start),Math.min(480,Math.max(1,x1-x0)));
        for(int i=1;i<=steps;i++){
            int f=start+Math.round(i*(float)(end-start)/steps);int x=strip.px(f),py=y(t.sample(channel,f-t.start()));
            int width=Math.max(1,x-prevX),h=Math.abs(py-prevY);
            if(h<=1||width<=1){ui.rect(prevX,Math.min(py,prevY),width,h+1,MINT);}
            else{
                // 纵向变化超过一格时，按横向像素分段；保持插值在下一个关键帧处垂直跳变。
                boolean jump=t.at(channel,f-t.start())!=null&&t.sample(channel,f-t.start()-1)==t.sample(channel,f-t.start()-2);
                if(jump){ui.rect(prevX,prevY,width,1,MINT);ui.rect(x,Math.min(py,prevY),1,h+1,MINT);}
                else for(int dx=0;dx<width;dx++){
                    int y0=prevY+Math.round((py-prevY)*(float)dx/width),y1=prevY+Math.round((py-prevY)*(float)(dx+1)/width);
                    ui.rect(prevX+dx,Math.min(y0,y1),1,Math.abs(y0-y1)+1,MINT);
                }
            }
            prevX=x;prevY=py;
        }
        for(var k:t.keys())if(k.channel()==channel){
            int f=t.start()+k.frame(),x=strip.px(f),y=y(k.value());if(f<start||f>end)continue;
            ui.rect(x-3,y-3,7,7,DARK);ui.rect(x-2,y-2,5,5,f==frame?TEXT:AMBER);
        }
        int x=strip.px(frame);ui.rect(x,top-4,1,bottom-top+8,AMBER);
        if(t.covers(frame))ui.rect(x-2,y(t.sample(channel,frame-t.start()))-2,5,5,TEXT);
    }
}
