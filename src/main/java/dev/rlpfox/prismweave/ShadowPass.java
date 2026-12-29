package dev.rlpfox.prismweave;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import org.slf4j.LoggerFactory;

/** Iris 是可选依赖。只在第一次进入世界时查找公开接口。 */
final class ShadowPass {
    private static MethodHandle pack;
    private static boolean unknown;
    private static MethodHandle query = locate();
    static boolean externalOptics() {
        if(pack==null) return unknown;
        try { return (boolean)pack.invokeExact(); }
        catch(Throwable error) {
            if(error instanceof Error fatal && !(fatal instanceof LinkageError)) throw fatal;
            pack=null; unknown=true;
            LoggerFactory.getLogger("PrismMesh").warn("无法确定外部光影状态，暂停空间扭曲",error);
            return true;
        }
    }
    private static MethodHandle locate() {
        try {
            var api = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
            unknown=true;
            var instance = api.getMethod("getInstance").invoke(null);
            try { pack=MethodHandles.publicLookup().findVirtual(api,"isShaderPackInUse",MethodType.methodType(boolean.class)).bindTo(instance); }
            catch(ReflectiveOperationException ignored) { /* 旧接口不影响原有阴影检查 */ }
            return MethodHandles.publicLookup().findVirtual(api, "isRenderingShadowPass", MethodType.methodType(boolean.class)).bindTo(instance);
        } catch (ClassNotFoundException absent) {
            return null;
        } catch (ReflectiveOperationException | LinkageError | RuntimeException error) {
            warn(error);
            return null;
        }
    }
    static boolean active() {
        if (query == null) return false;
        try { return (boolean)query.invokeExact(); }
        catch (Throwable error) {
            if (error instanceof Error fatal && !(fatal instanceof LinkageError)) throw fatal;
            query = null;
            warn(error);
            return false;
        }
    }
    private static void warn(Throwable error) {
        LoggerFactory.getLogger("PrismMesh").warn("无法读取 Iris 阴影通道，已停用额外阴影检查", error);
    }
}
