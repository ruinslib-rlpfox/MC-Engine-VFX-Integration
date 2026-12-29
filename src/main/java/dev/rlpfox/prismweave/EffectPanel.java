package dev.rlpfox.prismweave;

import java.util.List;
import java.util.function.Supplier;

/** 只查询已有播放器，不另存一套开关。读取中、排队中也可以直接取消。 */
final class EffectPanel {
    enum Mode { OFF, WAIT, LIVE, FAULT }
    record Status(Mode mode, String detail) {
        static final Status OFF = new Status(Mode.OFF, "");
        boolean enabled() { return mode==Mode.WAIT || mode==Mode.LIVE; }
        static Status live(String text) { return new Status(Mode.LIVE,text); }
        static Status waiting(String text) { return new Status(Mode.WAIT,text); }
        static Status fault(String text) { return new Status(Mode.FAULT,text); }
    }
    record Row(String name, int color, Supplier<Status> read, Supplier<String> start, Runnable stop, Supplier<String> cycle) {
        Row(String name,int color,Supplier<Status> read,Supplier<String> start,Runnable stop) {
            this(name,color,read,start,stop,null);
        }
        Status status() { return read.get(); }
        String toggle() {
            if (status().enabled()) {
                stop.run();
                return name+"已关闭";
            }
            String message=start.get();
            return status().enabled() ? "再点同一行即可关闭" : message;
        }
    }
    final List<Row> rows;
    final Runnable stopAll;
    EffectPanel(List<Row> rows,Runnable stopAll) {
        this.rows=List.copyOf(rows);
        this.stopAll=stopAll;
    }

    /** 列表以整行为单位滚动，绘制、拖动和点击共用同一套边界。 */
    record Layout(int x,int y,int width,int height,int step,int count) {
        static Layout fit(int w,int h,int count) {
            int width=Math.min(w-12,Math.clamp(w*2/5,184,210));
            int step=Math.clamp((h-12-84)/count,16,24);
            int height=84+count*step;
            int x=Math.min((w-width)/2,Math.clamp(w/24,6,32));
            return new Layout(x,(h-height)/2,width,height,step,count);
        }
        int top() { return y+39; }
        int right() { return x+width; }
        int bottom() { return y+height; }
        int left() { return x+8; }
        int rowWidth() { return width-24; }
        int track() { return count*step-2; }
        boolean onBar(double mx,double my) {
            return mx>=right()-15 && mx<right()-2 && my>=top() && my<top()+track();
        }
        int thumb(int total) { return Math.max(12,track()*count/Math.max(total,count)); }
        int thumbY(int first,int total) {
            return top()+Math.round((track()-thumb(total))*first/(float)Math.max(1,total-count));
        }
        int scrollTo(double y,int total) {
            double ratio=(y-top())/Math.max(1,track()-thumb(total));
            return (int)Math.round(Math.clamp(ratio,0,1)*Math.max(0,total-count));
        }
        int hit(double mx,double my) {
            if(mx>=right()-25 && mx<right()-5 && my>=y+3 && my<y+23) return count+1;
            if(mx>=right()-67 && mx<right()-8 && my>=bottom()-23 && my<bottom()-5) return count;
            if(mx<left() || mx>=left()+rowWidth() || my<top() || my>=top()+track()) return -1;
            int index=(int)(my-top())/step;
            return my<top()+(index+1)*step-2 ? index : -1;
        }
    }
}
