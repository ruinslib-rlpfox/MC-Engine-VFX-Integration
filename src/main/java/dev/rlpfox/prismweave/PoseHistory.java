package dev.rlpfox.prismweave;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** 按动作秒数采样，不按显示帧数计龄。一个时间格只占一行，头部始终跟随本帧。 */
final class PoseHistory<T> {
    static final int ROWS=24;
    record Sample<T>(int row,double time,T state,ByteBuffer pose) {}
    record Pair<T>(Sample<T> older,Sample<T> newer,float mix) {}
    private final Sample<T>[] ring;
    private int head=-1,count;
    @SuppressWarnings("unchecked") PoseHistory() { ring=(Sample<T>[])new Sample<?>[ROWS]; }
    int size() { return count; }
    void reset() { count=0; head=-1; }
    Sample<T> back(int n) {
        if(n<0 || n>=count) throw new IndexOutOfBoundsException();
        return ring[(head+ROWS-n)%ROWS];
    }
    void clear() { reset(); java.util.Arrays.fill(ring,null); }
    void append(double now,T state,ByteBuffer live) {
        store(now,state,live,0,live==null?0:live.remaining(),0);
    }
    void appendBaked(double now,T state,ByteBuffer poses,int stride,float frame) {
        store(now,state,poses,(int)frame*stride,stride,frame-(int)frame);
    }
    private void store(double now,T state,ByteBuffer live,int offset,int size,float mix) {
        if(!Double.isFinite(now)) throw new IllegalArgumentException("无效动作时钟");
        if(count>0 && (now<back(0).time-1e-6 || now-back(0).time>.16)) reset();
        if(count==0 || Math.floor(now*60+1e-6)>Math.floor(back(0).time*60+1e-6)) {
            head=(head+1)%ROWS; count=Math.min(ROWS,count+1);
        }
        ByteBuffer copy=null;
        if(live!=null) {
            copy=ring[head]==null?null:ring[head].pose;
            if(copy==null || copy.capacity()!=size) copy=ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder());
            copy.clear();
            var src=live.duplicate().order(ByteOrder.nativeOrder());
            int start=src.position()+offset;
            if(mix==0) copy.put(src.slice(start,size));
            else for(int p=start;p<start+size;p+=4) {
                float a=src.getFloat(p),b=src.getFloat(p+size);
                copy.putFloat(a+(b-a)*mix);
            }
            copy.flip();
        }
        ring[head]=new Sample<>(head,now,state,copy);
    }
    Pair<T> at(double time) {
        for(int i=1;i<count;i++) {
            var a=back(i); var b=back(i-1);
            if(time>=a.time-1e-6 && time<=b.time+1e-6) return new Pair<>(a,b,(float)Math.clamp((time-a.time)/Math.max(1e-8,b.time-a.time),0,1));
        }
        return null;
    }
}
