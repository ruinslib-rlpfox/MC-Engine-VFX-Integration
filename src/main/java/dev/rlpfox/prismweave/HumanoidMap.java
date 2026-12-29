package dev.rlpfox.prismweave;

import java.util.*;

/** 只在资源准备期间匹配。保留非人形骨架的同名路径，不按节点序号猜左右。 */
final class HumanoidMap {
    private HumanoidMap() {}
    static String key(String name) {
        int prefix=Math.max(name.lastIndexOf(':'),Math.max(name.lastIndexOf('|'),name.lastIndexOf('/')));
        String k=name.substring(prefix+1).toLowerCase(Locale.ROOT).replaceAll("[ _.-]","");
        return k.replaceFirst("^(mixamorig[0-9]*|bip0[0-9]+|armature)","");
    }
    private static String limb(String k) {
        return switch(k) {
            case "clavicle","shoulder","collar" -> "shoulder";
            case "upperarm","arm","uparm" -> "arm";
            case "lowerarm","forearm","loarm","elbow" -> "forearm";
            case "hand","wrist" -> "hand";
            case "upleg","upperleg","thigh" -> "thigh";
            case "leg","lowerleg","calf","shin","knee" -> "shin";
            case "foot","ankle" -> "foot";
            case "ball","toe","toes","toebase" -> "toe";
            default -> "";
        };
    }
    static String role(String k) {
        if(k.equals("hips") || k.equals("pelvis") || k.equals("hip")) return "pelvis";
        if(k.matches("neck0*1?")) return "neck";
        if(k.equals("head") || k.equals("head01")) return "head";
        if(k.matches("spine[0-9]{0,2}|chest|upperchest")) return "spine";
        for(String side:List.of("left","right","l","r")) {
            String part=k.startsWith(side)?limb(k.substring(side.length())):"";
            if(part.isEmpty() && k.endsWith(side)) part=limb(k.substring(0,k.length()-side.length()));
            if(!part.isEmpty()) return side.charAt(0)+":"+part;
        }
        return "";
    }
    record Rig(String[] names,int[] parent,List<Integer> joints) {
        boolean below(int child,int ancestor) {
            for(int p=parent[child];p>=0;p=parent[p]) if(p==ancestor) return true;
            return false;
        }
        Map<String,Integer> unique(boolean semantic) {
            var out=new LinkedHashMap<String,Integer>();
            for(int i:joints) {
                String k=semantic?role(names[i]):names[i];
                if(!k.isEmpty()) out.merge(k,i,(a,b)->a.equals(b)?a:-1);
            }
            return out;
        }
        // 由父到子排列，分叉或重复时不自动重排脊柱。
        List<Integer> spine() {
            var chain=new ArrayList<Integer>();
            var exact=unique(false);
            for(int i:joints) if(role(names[i]).equals("spine")) {
                if(exact.get(names[i])<0 || !chain.isEmpty() && !below(i,chain.getLast())) return List.of();
                chain.add(i);
            }
            return chain;
        }
    }
    record Matches(Map<Integer,Integer> pairs,int automatic) {}
    static Matches match(Rig src,Rig dst,Map<String,String> aliases) {
        var a=src.unique(false); var b=dst.unique(false);
        var out=new LinkedHashMap<Integer,Integer>(); var reserved=new HashSet<Integer>();
        aliases.forEach((from,to)->{
            int i=a.getOrDefault(key(from),-1),j=b.getOrDefault(key(to),-1);
            if(i<0 || j<0 || out.putIfAbsent(i,j)!=null || !reserved.add(j))
                throw new IllegalArgumentException("骨骼映射缺失或重复："+from+" → "+to);
        });
        var ar=src.unique(true); var br=dst.unique(true);
        var source=src.spine(); var target=dst.spine();
        var spine=new HashMap<Integer,Integer>();
        int count=Math.min(source.size(),target.size());
        for(int k=0;k<count;k++) {
            double fraction=count==1?0:(double)k/(count-1);
            spine.put(source.get((int)Math.round(fraction*(source.size()-1))),target.get((int)Math.round(fraction*(target.size()-1))));
        }
        int auto=0;
        for(int i:src.joints) {
            String name=src.names[i],r=role(name);
            if(out.containsKey(i) || a.getOrDefault(name,-1)<0) continue;
            int j=b.getOrDefault(name,-1);
            if(r.equals("spine") && count>0) j=spine.getOrDefault(i,-1);
            else if(j<0 && !r.isEmpty() && ar.getOrDefault(r,-1)==i) j=br.getOrDefault(r,-1);
            if(j<0 || reserved.contains(j)) continue;
            if(!r.isEmpty()) {
                int p=src.parent[i];
                while(p>=0 && !out.containsKey(p)) p=src.parent[p];
                if(p>=0 && !dst.below(j,out.get(p))) continue;
                if(!name.equals(dst.names[j])) auto++;
            }
            out.put(i,j); reserved.add(j);
        }
        return new Matches(Collections.unmodifiableMap(out),auto);
    }
}
