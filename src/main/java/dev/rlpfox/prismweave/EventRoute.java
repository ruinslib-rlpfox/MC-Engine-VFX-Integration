package dev.rlpfox.prismweave;

import com.google.gson.JsonParser;
import java.io.*;
import java.util.*;

/** One event-driven receiver, with an independent particle per source queue lane. */
public record EventRoute(EmitterSettings receiver, Set<ParticleEvents.Trigger> triggers, float inheritVelocity) {
    public EventRoute {
        Objects.requireNonNull(receiver);
        triggers = Set.copyOf(triggers);
        if (triggers.isEmpty() || !(inheritVelocity>=-8 && inheritVelocity<=8))
            throw new IllegalArgumentException("需要事件类型，继承速度倍率须在 -8 到 8 之间");
    }
    public static final int MAX_HOPS = 4;
    private static int slots(EmitterSettings source) {
        int count = source.capacity()*source.events().queueSize();
        if (count > 65536) throw new IllegalArgumentException("来源容量 × QueueSize 超过接收器上限 65536");
        return count;
    }
    @FunctionalInterface public interface Files { Reader open(String name) throws IOException; }
    /** Resolve all links before creating any GPU resources. Readers are owned by this method. */
    public static List<EventRoute> chain(String name, EmitterSettings source, Files files) throws IOException {
        var seen = new LinkedHashSet<String>();
        var routes = new ArrayList<EventRoute>();
        while (name != null) {
            if (!name.matches("[a-z0-9_-]{1,64}") || !seen.add(name) || seen.size()>MAX_HOPS)
                throw new IOException("事件链名称非法、循环或超过 4 跳："+name);
            try (Reader reader = files.open(name)) {
                var root = JsonParser.parseReader(reader).getAsJsonObject();
                var next = nextName(root);
                var route = parse(root,source);
                routes.add(route);
                source = route.receiver();
                name = next;
            } catch (RuntimeException e) { throw new IOException("事件链 "+name+"："+e.getMessage(),e); }
        }
        return List.copyOf(routes);
    }
    public int mask(EmitterSettings source) {
        if (!source.events().triggers().containsAll(triggers)) throw new IllegalArgumentException("来源没有发布所选事件");
        if (slots(source)!=receiver.capacity()) throw new IllegalArgumentException("接收器容量须为来源容量 × QueueSize");
        int bits = 0;
        for (var t : triggers) bits |= 1 << t.ordinal();
        return bits;
    }
    public static EventRoute read(Reader input,EmitterSettings source) throws IOException {
        try {
            var root = JsonParser.parseReader(input).getAsJsonObject();
            nextName(root);
            return parse(root,source);
        } catch (RuntimeException e) {
            throw new IOException("跨发射器事件配置错误："+e.getMessage(),e);
        }
    }
    private static String nextName(com.google.gson.JsonObject root) {
        var next = root.remove("NextRoute");
        if (next == null) return null;
        if (!next.isJsonPrimitive() || !next.getAsJsonPrimitive().isString() || !next.getAsString().matches("[a-z0-9_-]{1,64}"))
            throw new IllegalArgumentException("NextRoute 名称非法");
        return next.getAsString();
    }
    private static EventRoute parse(com.google.gson.JsonObject root, EmitterSettings source) {
        if (!root.keySet().equals(Set.of("Format","Triggers","InheritVelocity","Receiver")) ||
            !"Prism.EventRoute/1".equals(root.get("Format").getAsString()))
            throw new IllegalArgumentException("需要 Prism.EventRoute/1、Triggers、InheritVelocity 和 Receiver");
        var types = EnumSet.noneOf(ParticleEvents.Trigger.class);
        for (var t : root.getAsJsonArray("Triggers")) if (!types.add(ParticleEvents.Trigger.valueOf(t.getAsString())))
            throw new IllegalArgumentException("重复事件类型");
        var scale = root.getAsJsonPrimitive("InheritVelocity");
        if (!scale.isNumber()) throw new IllegalArgumentException("InheritVelocity 必须是数字");
        var config = NiagaraModules.compile(root.getAsJsonObject("Receiver"),slots(source));
        var route = new EventRoute(config,types,scale.getAsFloat());
        route.mask(source);
        return route;
    }
}
