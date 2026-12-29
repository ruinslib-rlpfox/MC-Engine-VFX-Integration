package dev.rlpfox.prismweave;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.phys.Vec3;
import java.nio.*;

/** 客户端刻读取已加载的方块；绘制线程只使用整份不可变快照。 */
final class BlockScene {
    private static final int SIZE=14, COUNT=SIZE*SIZE*SIZE;
    private record Grid(int x,int y,int z,int[] cells) {}
    private static volatile Grid published;
    private static final ByteBuffer data=ByteBuffer.allocateDirect(16+4*COUNT).order(ByteOrder.nativeOrder());
    private static int cooldown;
    static void update(ClientLevel world,Vec3 center) {
        if(world==null || center==null) { published=null; cooldown=0; return; }
        int x=(int)Math.floor(center.x)-7,y=(int)Math.floor(center.y)-7,z=(int)Math.floor(center.z)-7;
        Grid old=published;
        if(old!=null && old.x==x && old.y==y && old.z==z && cooldown-->0) return;
        cooldown=1;
        int[] cells=new int[COUNT];
        var p=new BlockPos.MutableBlockPos();
        for(int k=0;k<SIZE;k++) for(int i=0;i<SIZE;i++) {
            if(!world.hasChunkAt(x+i,z+k)) continue;
            for(int j=0;j<SIZE;j++) {
                p.set(x+i,y+j,z+k);
                var state=world.getBlockState(p);
                int sky=world.getBrightness(LightLayer.SKY,p),lamp=world.getBrightness(LightLayer.BLOCK,p);
                int cell=sky | lamp<<4;
                if(!state.isAir()) {
                    int emission=Math.clamp(state.getLightEmission(world,p),0,15);
                    var color=state.getMapColor(world,p);
                    if(emission>0 || color!=MapColor.NONE && (state.canOcclude() || !state.getFluidState().isEmpty())) {
                        int rgb=color==MapColor.NONE?0xffd193:color.col;
                        // 第 13–15 位是方块表面的近似反射率，避免普通土石也像镜子。
                        var block=state.getBlock();
                        int gloss=block==net.minecraft.world.level.block.Blocks.IRON_BLOCK || block==net.minecraft.world.level.block.Blocks.GOLD_BLOCK
                            || block==net.minecraft.world.level.block.Blocks.DIAMOND_BLOCK?6:
                            !state.getFluidState().isEmpty() || block==net.minecraft.world.level.block.Blocks.ICE
                            || block==net.minecraft.world.level.block.Blocks.PACKED_ICE?4:1;
                        cell|=gloss<<13;
                        cell|=emission<<8 | 4096 | (rgb&0xf80000)<<8 | (rgb&0xfc00)<<11 | (rgb&0xf8)<<13;
                    }
                }
                cells[i+SIZE*(j+SIZE*k)]=cell;
            }
        }
        published=new Grid(x,y,z,cells);
    }
    static GpuBufferSlice upload(PrismGraph.Frame frame) {
        var grid=published;
        var camera=frame.level().cameraRenderState.pos;
        data.clear();
        // w 的整数部分编码降噪档，零和负数仍表示场景网格不可用。
        if(grid==null) data.putLong(0).putFloat(0).putFloat(-1-GlbPreview.denoise);
        else {
            float settings=1+GlbPreview.denoise+(GlbPreview.bounces-1)*0.125f+(GlbPreview.contact?0.5f:0);
            data.putFloat((float)(camera.x-grid.x)).putFloat((float)(camera.y-grid.y)).putFloat((float)(camera.z-grid.z)).putFloat(settings);
            data.asIntBuffer().put(grid.cells);
        }
        return frame.encoder().transientMemory().uploadGpu(data.rewind(),256,GpuBuffer.USAGE_UNIFORM);
    }
}
