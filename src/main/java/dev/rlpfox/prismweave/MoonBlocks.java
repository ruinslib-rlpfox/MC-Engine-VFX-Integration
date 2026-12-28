package dev.rlpfox.prismweave;

import java.util.*;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.StainedGlassBlock;
import net.minecraft.world.level.block.StainedGlassPaneBlock;
import net.minecraft.tags.FluidTags;

/** 客户端每两个游戏刻采集一次预览台周围的遮挡形状；不加载区块、不在绘制时读取世界。 */
final class MoonBlocks {
    static volatile MoonShadow.Scene scene;
    private static int cooldown;
    static void update(ClientLevel world,Vec3 center) {
        if(center==null || world==null) { scene=null; cooldown=0; return; }
        int x=(int)Math.floor(center.x)-10,y=(int)Math.floor(center.y)-10,z=(int)Math.floor(center.z)-10;
        var old=scene;
        boolean stationary=old!=null && old.x()==x && old.y()==y && old.z()==z;
        if(stationary && cooldown-->0) return;
        cooldown=1;
        var p=new BlockPos.MutableBlockPos();
        var shapes=new IdentityHashMap<VoxelShape,List<AABB>>();
        float[] boxes=new float[6*1024],glass=new float[7*64]; int used=0,filters=0;
        int[] water=new int[21*21]; int levels=0;
        for(int i=0;i<=20;i++) for(int k=0;k<=20;k++) {
            if(!world.hasChunkAt(x+i,z+k)) continue;
            for(int j=0;j<=20;j++) {
                int a=i-10,b=j-10,c=k-10;
                if(a*a+b*b+c*c>121) continue;
                p.set(x+i,y+j,z+k);
                var state=world.getBlockState(p);
                if(state.isAir()) continue;
                var block=state.getBlock();
                if(block==Blocks.WATER) {
                    // 静水的顶面在方块内约 8/9 高。排除水下层、流水、含水台阶。
                    if(state.getFluidState().isSource() && !world.getFluidState(p.above()).is(FluidTags.WATER)) {
                        water[k*21+i]|=1<<j; levels|=1<<j;
                    }
                    continue;
                }
                var dye=block instanceof StainedGlassBlock solid?solid.getColor():
                    block instanceof StainedGlassPaneBlock pane?pane.getColor():null;
                if(dye==null && !state.canOcclude() && block!=Blocks.TINTED_GLASS) continue;
                var shape=dye!=null || block==Blocks.TINTED_GLASS?state.getShape(world,p):state.getOcclusionShape();
                if(shape.isEmpty()) continue;
                for(var box:shapes.computeIfAbsent(shape,VoxelShape::toAabbs)) {
                    if(dye==null) {
                        // 同列连续实心方块只投一次阴影；半砖、镂空和玻璃仍保留各自边界。
                        if(used>=6 && box.minX==0 && box.minY==0 && box.minZ==0 && box.maxX==1 && box.maxY==1 && box.maxZ==1
                            && boxes[used-6]==i && boxes[used-4]==k && boxes[used-3]==i+1 && boxes[used-2]==j && boxes[used-1]==k+1) {
                            boxes[used-2]=j+1; continue;
                        }
                        if(used>=6*32768) break;
                        if(used==boxes.length) boxes=Arrays.copyOf(boxes,2*used);
                        put(boxes,used,box,i,j,k); used+=6;
                    } else {
                        if(filters>=7*16384) break;
                        if(filters==glass.length) glass=Arrays.copyOf(glass,2*filters);
                        put(glass,filters,box,i,j,k); glass[filters+6]=dye.getTextureDiffuseColor()&0xffffff; filters+=7;
                    }
                }
            }
        }
        if(!stationary || !Arrays.equals(old.boxes(),0,old.boxes().length,boxes,0,used)
            || !Arrays.equals(old.glass(),0,old.glass().length,glass,0,filters) || !Arrays.equals(old.water(),water))
            scene=new MoonShadow.Scene(x,y,z,Arrays.copyOf(boxes,used),Arrays.copyOf(glass,filters),water,levels);
    }
    private static void put(float[] data,int at,AABB box,int i,int j,int k) {
        data[at]=i+(float)box.minX; data[at+1]=j+(float)box.minY; data[at+2]=k+(float)box.minZ;
        data[at+3]=i+(float)box.maxX; data[at+4]=j+(float)box.maxY; data[at+5]=k+(float)box.maxZ;
    }
}
