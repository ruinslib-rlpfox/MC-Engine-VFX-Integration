package dev.rlpfox.prismweave;

import java.nio.ByteBuffer;
import java.util.*;

/** Inputs are in UE local axes (north, east, up), centimetres and seconds. */
public record ParticlePhysics(Vec velocity, Vec acceleration, List<Field> fields, Collision collision,
                              Color start, Color end, float endSize, boolean randomSpeed) {
    public static final int MAX_FIELDS = 8;
    public static final int GRID_WORDS = 128; // 16^3 occupancy bits
    static final int BYTES = (7 + MAX_FIELDS * 3) * 16 + GRID_WORDS * 4;
    public static final ParticlePhysics DEFAULT = new ParticlePhysics(new Vec(0,0,0), new Vec(0,0,0), List.of(), new Collision(false,null,0,0,0),
        new Color(0.18f,0.96f,1,1), new Color(0.72f,0.16f,1,1), 0.35f, true);
    public record Vec(float x, float y, float z) {
        public static final Vec ZERO = new Vec(0,0,0);
        public Vec {
            check("向量",x,-100000,100000); check("向量",y,-100000,100000); check("向量",z,-100000,100000);
        }
        void put(ByteBuffer b, float scale, float w) {
            b.putFloat(y*scale).putFloat(z*scale).putFloat(-x*scale).putFloat(w);
        }
    }
    public record Color(float r, float g, float b, float a) {
        public Color {
            check("R",r,0,64); check("G",g,0,64); check("B",b,0,64); check("A",a,0,1);
        }
        void put(ByteBuffer buf) { buf.putFloat(r).putFloat(g).putFloat(b).putFloat(a); }
    }
    public enum Type { POINT, VORTEX, WIND }
    public record Field(Type type, Vec center, Vec axis, float radius, float strength, float falloff) {
        public Field {
            Objects.requireNonNull(type); Objects.requireNonNull(center); Objects.requireNonNull(axis);
            check("力场半径",radius,0.01f,100000); check("力场强度",strength,-100000,100000); check("力场衰减",falloff,0,16);
            float len = (float)Math.sqrt(axis.x*axis.x + axis.y*axis.y + axis.z*axis.z);
            if (type != Type.POINT && len < 1e-6f) throw new IllegalArgumentException("力场方向不能为零");
            if (type != Type.POINT) axis = new Vec(axis.x/len,axis.y/len,axis.z/len);
        }
    }
    public record Collision(boolean blocks, Float floor, float radius, float bounce, float friction) {
        public static final Collision OFF = new Collision(false,null,0,0,0);
        public Collision {
            if (floor != null) check("平面高度",floor,-100000,100000);
            check("碰撞半径",radius,0,45); check("反弹系数",bounce,0,1); check("摩擦系数",friction,0,1);
        }
    }
    public ParticlePhysics {
        Objects.requireNonNull(velocity); Objects.requireNonNull(acceleration); Objects.requireNonNull(collision);
        Objects.requireNonNull(start); Objects.requireNonNull(end); check("结束尺寸倍率",endSize,0,16);
        fields = List.copyOf(fields);
        if (fields.size() > MAX_FIELDS) throw new IllegalArgumentException("每个发射器最多 8 个力场");
    }
    private static void check(String key, float x, float lo, float hi) {
        if (!(x >= lo && x <= hi)) throw new IllegalArgumentException(key + " 超出范围");
    }
    void write(ByteBuffer b, float gridX, float gridY, float gridZ, int[] grid) {
        velocity.put(b,0.01f,randomSpeed ? 1 : 0);
        acceleration.put(b,0.01f,fields.size());
        start.put(b); end.put(b);
        b.putFloat(endSize).putFloat(collision.floor == null ? 0 : 1).putFloat(collision.floor == null ? 0 : collision.floor*0.01f).putFloat(0);
        b.putFloat(collision.radius*0.01f).putFloat(collision.bounce).putFloat(collision.friction).putFloat(collision.blocks ? 1 : 0);
        b.putFloat(gridX).putFloat(gridY).putFloat(gridZ).putFloat(0);
        for (var field : fields) {
            field.center.put(b,0.01f,field.radius*0.01f);
            field.axis.put(b,1,field.strength*0.01f);
            b.putFloat(field.type.ordinal()).putFloat(field.falloff).putLong(0);
        }
        b.position(b.position() + (MAX_FIELDS - fields.size()) * 48);
        for (int bits : grid) b.putInt(bits);
    }
}
