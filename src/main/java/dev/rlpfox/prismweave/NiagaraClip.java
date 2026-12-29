package dev.rlpfox.prismweave;

import java.io.*;
import java.util.*;
import java.util.function.Consumer;

/** Immutable, local-space particle snapshots. Positions and full sprite sizes use centimetres. */
public final class NiagaraClip {
    public record Sprite(int id, float x, float y, float z, float width, float height, float degrees,
                         float r, float g, float b, float alpha) {
        private Sprite mix(Sprite to, float s) {
            if (s == 0 || to == null) return this;
            return new Sprite(id, x+(to.x-x)*s, y+(to.y-y)*s, z+(to.z-z)*s,
                width+(to.width-width)*s, height+(to.height-height)*s,
                degrees+(float)Math.IEEEremainder(to.degrees-degrees, 360)*s,
                r+(to.r-r)*s, g+(to.g-g)*s, b+(to.b-b)*s, alpha+(to.alpha-alpha)*s);
        }
    }
    private final NavigableMap<Double, Map<Integer, Sprite>> frames;
    private final boolean unity;
    private NiagaraClip(NavigableMap<Double, Map<Integer, Sprite>> frames,boolean unity) { this.frames = frames; this.unity=unity; }
    public String sourceSpace() { return unity?"Unity":"UE"; }
    public double duration() { return frames.lastKey(); }
    public void sample(double seconds, Consumer<Sprite> output) {
        sprites(seconds).forEachRemaining(output);
    }
    // 各时段可交替拉取一颗，无需为每个挂点缓存整帧。
    Iterator<Sprite> sprites(double seconds) {
        double t = Math.clamp(seconds, 0d, duration());
        var a = frames.floorEntry(t);
        var b = frames.ceilingEntry(t);
        var source=a.getValue().values().iterator();
        if (a.getKey().equals(b.getKey())) return source;
        float s = (float)((t-a.getKey())/(b.getKey()-a.getKey()));
        return new Iterator<>() {
            public boolean hasNext() { return source.hasNext(); }
            public Sprite next() {
                var p=source.next();
                return p.mix(b.getValue().get(p.id),s);
            }
        };
    }
    private static String clean(String text) {
        return text.strip().replace("\ufeff", "").replace("\"", "").toLowerCase(Locale.ROOT).replace("particles.", "");
    }
    private static int column(List<String> names, String... aliases) throws IOException {
        for (String a : aliases) if (names.contains(a)) return names.indexOf(a);
        throw new IOException("缺少列 " + aliases[0]);
    }
    private static float value(String text, float min, float max) {
        float n = Float.parseFloat(text);
        if (!Float.isFinite(n) || n < min || n > max) throw new IllegalArgumentException("数值越界 " + text);
        return n;
    }
    /** Numeric CSV/TSV. The caller owns the reader. */
    public static NiagaraClip read(Reader source) throws IOException {
        var in = new BufferedReader(source);
        String header = in.readLine();
        if (header == null || header.length() > 4096) throw new IOException("缺少有效表头");
        int line=1, fps=0;
        boolean unity=false;
        String marker=header.replace("\ufeff", "").strip().toLowerCase(Locale.ROOT);
        if(marker.startsWith("#")) {
            String[] fields=marker.split("\\s+");
            if(fields.length<2 || fields.length>3 || !fields[0].equals("#prism") || !Set.of("unity","unreal").contains(fields[1]))
                throw new IOException("首行应为 #prism unity 或 #prism unreal，后面可加帧率");
            unity=fields[1].equals("unity");
            if(fields.length==3) {
                if(!fields[2].matches("[1-9][0-9]{0,2}") || (fps=Integer.parseInt(fields[2]))>240) throw new IOException("帧率需要 1–240 的整数");
            }
            header=in.readLine(); line++;
            if(header==null || header.length()>4096) throw new IOException("缺少有效表头");
        }
        String sep = header.contains("\t") ? "\t" : ",";
        var names = Arrays.stream(header.split(sep, -1)).map(NiagaraClip::clean).toList();
        int t=fps==0?column(names,"time","time_seconds"):column(names,"frame");
        int id=unity?column(names,"randomseed","id"):column(names,"id","uniqueid","id.index");
        int tag=names.get(id).equals("id.index")?names.indexOf("id.acquiretag"):-1;
        var identities=new HashMap<Long,Integer>();
        int x = column(names, "position.x", "x"), y = column(names, "position.y", "y"), z = column(names, "position.z", "z");
        int w = column(names, "spritesize.x", "size.x", "width", "size"), h = column(names, "spritesize.y", "size.y", "height", "size");
        int rot = names.indexOf(unity?"rotation":"spriterotation");
        int r = column(names, "color.r", "r"), g = column(names, "color.g", "g");
        int b = column(names, "color.b", "b"), a = column(names, "color.a", "a");
        var frames = new TreeMap<Double, Map<Integer, Sprite>>();
        int endLine=line+100000;
        Set<Double> empty=new HashSet<>();
        float unit=unity?100:1;
        for (String row; (row = in.readLine()) != null;) {
            if (++line > endLine || row.length() > 4096) throw new IOException("粒子表过大");
            if (row.isBlank()) continue;
            try {
                String[] c = row.split(sep, -1);
                if (c.length != names.size()) throw new IllegalArgumentException("列数不符");
                for (int i = 0; i < c.length; i++) c[i] = c[i].strip().replace("\"", "");
                double time=fps==0?value(c[t],0,3600)+0d:Integer.parseInt(c[t])/(double)fps;
                if(time<0 || time>3600) throw new IllegalArgumentException("帧号超出 0–3600 秒范围");
                var frame = frames.computeIfAbsent(time, k -> new LinkedHashMap<>());
                if(empty.contains(time)) throw new IllegalArgumentException("空帧不能包含其他行");
                if(c[id].equalsIgnoreCase("empty")) {
                    if(!frame.isEmpty()) throw new IllegalArgumentException("已有粒子，不能标为空帧");
                    empty.add(time); continue;
                }
                int key=unity && names.get(id).equals("randomseed")?Integer.parseUnsignedInt(c[id]):Integer.parseInt(c[id]);
                if(tag>=0) {
                    long pair=((long)Integer.parseInt(c[tag])<<32) | Integer.toUnsignedLong(key);
                    key=identities.computeIfAbsent(pair,k->identities.size());
                }
                if (frame.size() >= 8192) throw new IllegalArgumentException("单帧超过 8192 个粒子");
                float px=value(c[x],-1e7f/unit,1e7f/unit)*unit, py=value(c[y],-1e7f/unit,1e7f/unit)*unit, pz=value(c[z],-1e7f/unit,1e7f/unit)*unit;
                // 内部沿用 UE 的前、右、上和厘米；Unity 输入为右、上、前和米。
                var p = new Sprite(key,unity?pz:px,unity?px:py,unity?py:pz,
                    value(c[w], 0, 1e5f/unit)*unit, value(c[h], 0, 1e5f/unit)*unit, rot < 0 ? 0 : value(c[rot], -1e6f, 1e6f),
                    value(c[r], 0, 64), value(c[g], 0, 64), value(c[b], 0, 64), value(c[a], 0, 1));
                if (frame.putIfAbsent(key, p) != null) throw new IllegalArgumentException("同一时刻粒子 ID 重复");
            } catch (IllegalArgumentException e) {
                throw new IOException("第 " + line + " 行：" + e.getMessage(), e);
            }
        }
        if (frames.isEmpty() || frames.firstKey() != 0) throw new IOException("需要从第 0 秒开始");
        if(frames.size()==empty.size()) throw new IOException("粒子表只有空帧");
        return new NiagaraClip(frames,unity);
    }
}
