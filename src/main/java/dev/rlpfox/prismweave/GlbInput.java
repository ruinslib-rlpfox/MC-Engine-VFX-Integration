package dev.rlpfox.prismweave;

import java.io.*;
import java.lang.management.BufferPoolMXBean;
import java.lang.management.ManagementFactory;
import java.nio.*;
import javax.imageio.stream.ImageInputStreamImpl;

/** 读入一次不可变快照，供预览、关键帧和入库共用，不依赖外部文件一直存在。 */
final class GlbInput {
    private GlbInput() {}
    static final int MIB=1024*1024;
    static final int LIMIT=512*MIB;
    static final int JSON_LIMIT=16*MIB;
    static final int NODES=4096;
    // 每个关节占姿态贴图的三列，最大宽度为 3072。
    static final int JOINTS=1024;
    static final int ELEMENTS=3_000_000;
    static final int TEXTURES=512*MIB;
    static final int EDGE=8192;
    interface Progress { void update(int percent,String stage); }
    static final Progress SILENT=(percent,stage)->{};

    static void checkSize(long size) throws IOException {
        if(size>LIMIT) throw new IOException("GLB 超过 512 MiB，请缩小贴图或拆分模型");
        if(size<28) throw new IOException("GLB 文件不完整");
    }
    static void heap(long bytes) throws IOException {
        var runtime=Runtime.getRuntime();
        long available=runtime.maxMemory()-(runtime.totalMemory()-runtime.freeMemory());
        long reserve=Math.min(128L*MIB,runtime.maxMemory()/8);
        if(bytes+reserve>available) throw new IOException("游戏内存不足，请增加分配内存或缩小贴图（需空闲约 "+((bytes+reserve+MIB-1)/MIB)+" MiB）");
    }
    // 默认直接缓冲区预算取游戏最大堆；显式设置更小的上限时，分配失败也转成可恢复的提示。
    private static final BufferPoolMXBean DIRECT=ManagementFactory.getPlatformMXBeans(BufferPoolMXBean.class).stream()
        .filter(pool->pool.getName().equals("direct")).findFirst().orElse(null);
    static ByteBuffer direct(int bytes) {
        if(bytes>=MIB && DIRECT!=null && DIRECT.getTotalCapacity()+bytes>Runtime.getRuntime().maxMemory())
            throw new IllegalArgumentException("模型缓冲内存不足，请减少贴图或面数后重试");
        try { return ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder()); }
        catch(OutOfMemoryError error) { throw new IllegalArgumentException("模型缓冲内存不足，请减少贴图或面数后重试",error); }
    }
    static ByteBuffer read(InputStream in,long expected,Progress progress) throws IOException {
        progress.update(0,"检查文件");
        if(expected>=0) checkSize(expected);
        var head=ByteBuffer.wrap(in.readNBytes(20)).order(ByteOrder.LITTLE_ENDIAN);
        if(head.remaining()!=20 || head.getInt()!=0x46546c67 || head.getInt()!=2) throw new IOException("需要完整的 GLB 2.0 文件");
        long size=Integer.toUnsignedLong(head.getInt());
        checkSize(size);
        if(expected>=0 && size!=expected) throw new IOException("GLB 声明长度与文件大小不符");
        int json=head.getInt();
        if(head.getInt()!=0x4e4f534a || json<=0 || json>Math.min(JSON_LIMIT,size-28)) throw new IOException("GLB 描述区无效或超过 "+JSON_LIMIT/MIB+" MiB");
        heap(size+json*16L);
        byte[] data;
        try { data=new byte[(int)size]; }
        catch(OutOfMemoryError error) { throw new IOException("游戏内存不足，请增加分配内存或拆分模型",error); }
        System.arraycopy(head.array(),0,data,0,20);
        for(int pos=20;pos<data.length;) {
            int chunk=Math.min(MIB,data.length-pos);
            if(in.readNBytes(data,pos,chunk)!=chunk) throw new IllegalArgumentException("GLB 文件不完整");
            pos+=chunk;
            progress.update((int)(30L*pos/size),"读取文件");
        }
        if(in.read()!=-1) throw new IOException("GLB 声明长度与文件大小不符");
        return ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
    }
    // PNG/JPEG 解码器需要回读；直接在原始数据段内定位，不再缓存一份压缩图。
    static final class ImageStream extends ImageInputStreamImpl {
        private final ByteBuffer data;
        ImageStream(ByteBuffer slice) { data=slice.slice(); }
        @Override public long length() { return data.limit(); }
        @Override public int read() throws IOException {
            checkClosed(); bitOffset=0;
            return streamPos>=length()?-1:data.get((int)streamPos++)&255;
        }
        @Override public int read(byte[] dst,int offset,int length) throws IOException {
            checkClosed(); bitOffset=0;
            java.util.Objects.checkFromIndexSize(offset,length,dst.length);
            if(length==0) return 0;
            if(streamPos>=length()) return -1;
            int n=(int)Math.min(length,length()-streamPos);
            data.get((int)streamPos,dst,offset,n); streamPos+=n;
            return n;
        }
    }
}
