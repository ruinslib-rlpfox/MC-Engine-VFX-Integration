package dev.rlpfox.prismweave;

import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.slf4j.LoggerFactory;
import java.nio.*;
import java.util.*;
import static dev.rlpfox.prismweave.PrismWeave.id;

/** Two GPU state banks per emitter. Only the render thread owns textures and the resident set. */
public final class GpuEmitter implements AutoCloseable {
    private static final Set<GpuEmitter> RESIDENT = new HashSet<>();
    private static final Set<GpuEmitter> PLAYING = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private volatile Request admitted;
    private final ParticleCompaction compact=new ParticleCompaction();
    private TextureTarget previous;
    private int elapsed, warmTicks;
    private boolean continuous;

    static void schedule(PrismGraph.Frame frame,PrismSettings.Snapshot settings,int percent) {
        var runs=new HashMap<GpuEmitter,Request>();
        var roots=new HashMap<GpuEmitter,GpuEmitter>();
        var costs=new HashMap<GpuEmitter,ParticleResourceScheduler.Demand>();
        var stamps=new IdentityHashMap<FxTransport,FxTransport.Stamp>();
        var groups=new IdentityHashMap<FxTransport,GpuEmitter>();
        double now=(frame.level().gameTime+(double)frame.level().worldPartialTicks)/20.0;
        for (var e:PLAYING) {
            e.admitted=null;
            e.subscribers.clear();
            e.advanced=false;
            e.continuous=false;
            e.elapsed=0;
            var r=e.requested;
            if (r==null || !r.live() || !e.simulation.enabled() || !e.sprites.enabled()) continue;
            var root=e;
            if(r.binding!=null){
                var clock=r.binding.transport();
                e.stamp=stamps.computeIfAbsent(clock,c->c.advance(now,ParticleResourceScheduler.stepLimit()));
                if(!r.binding.run().covers(e.stamp.frame()))continue;
                // 把同时出现的轨道作为一组准入，避免高负载时只显示一半作品。
                root=groups.computeIfAbsent(clock,c->e);
            }
            runs.put(e,r);
            if(r.binding==null)for (var p=r;p.source!=null;p=p.upstream) root=p.source;
            roots.put(e,root);
            costs.merge(root,ParticleSimulation.demand(r.config),ParticleResourceScheduler.Demand::plus);
        }
        var tickets=new ArrayList<ParticleResourceScheduler.Ticket<GpuEmitter>>();
        for (var entry:costs.entrySet()) {
            var e=entry.getKey(); var r=runs.get(e);
            if (r!=null) tickets.add(new ParticleResourceScheduler.Ticket<>(e,e.name.toString(),
                r.origin.distanceToSqr(frame.level().cameraRenderState.pos),r==e.active,entry.getValue()));
        }
        long budget=(long)settings.get(PrismSettings.Key.PARTICLE_MEMORY)<<20;
        long lamps=ParticleBlockLights.enabled(settings)?ParticleBlockLights.RESERVE:0;
        var plan=ParticleResourceScheduler.plan(tickets,percent,budget-lamps);
        long fixed=plan.used().bytes()+lamps;
        long receivers=ParticleRenderer.LIGHTS.reserveModels(frame,settings,budget-fixed);
        boolean track=ParticleRenderer.LAYER.reserve(frame,settings,budget,fixed+receivers);
        ParticleResourceScheduler.begin(tickets.size(),plan);
        runs.forEach((e,r)-> {
            if(plan.admitted().contains(roots.get(e))){
                e.admitted=r;
                if(r.binding!=null&&r.source!=null)r.source.subscribers.add(e);
            }
            else if(r.binding!=null)r.binding.transport().waitForBudget();
        });
        // 先回收落选或已经换代的旧资源，再允许当帧分配。
        RESIDENT.removeIf(e->{
            // 编辑曲线、改名、材质换色不会改变粒子物理。复用已算好的状态，避免每次拖点都重建纹理。
            var old=e.active;var next=e.admitted;
            if(old!=null&&old!=next&&next!=null&&old.binding!=null&&next.binding!=null&&old.origin.equals(next.origin)
                    &&!old.binding.run().linked()&&!next.binding.run().linked()&&old.binding.track().patch().equals(next.binding.track().patch())
                    &&old.config.equals(next.config)&&old.binding.track().start()==next.binding.track().start()
                    &&e.stamp.frame()-next.binding.track().start()==e.warmTicks){
                e.active=next;e.cycle=e.stamp.cycle();
                var grid=e.snapshot;if(grid!=null&&grid.request==old)e.snapshot=new Snapshot(next,grid.words);
            }
            if (e.active==null || e.active!=e.admitted) { e.release(); return true; }
            if (!track && e.previous!=null) { e.previous.destroyBuffers(); e.previous=null; }
            e.continuous=track && e.previous!=null;
            return false;
        });
    }
    private static final Set<GpuEmitter> COLLIDERS = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final int[] EMPTY = new int[ParticlePhysics.GRID_WORDS];
    private record Snapshot(Request request, int[] words) {}
    private volatile Snapshot snapshot;
    private int refresh;

    // Read loaded chunks on the client tick thread, never from the render callback.
    static void captureBlocks() {
        var world = Minecraft.getInstance().level;
        if (world == null) return;
        for (var emitter : COLLIDERS) {
            Request r = emitter.requested;
            if (r == null || r!=emitter.admitted || !r.live() || !r.config.physics().collision().blocks()) continue;
            var old = emitter.snapshot;
            if (old != null && old.request == r && ++emitter.refresh < 4) continue;
            emitter.refresh = 0;
            int[] words = new int[ParticlePhysics.GRID_WORDS];
            int ox = (int)Math.floor(r.origin.x) - 8, oy = (int)Math.floor(r.origin.y) - 8, oz = (int)Math.floor(r.origin.z) - 8;
            var pos = new net.minecraft.core.BlockPos.MutableBlockPos();
            for (int z = 0; z < 16; ++z) for (int x = 0; x < 16; ++x) {
                if (!world.hasChunkAt(ox+x,oz+z)) continue;
                for (int y = 0; y < 16; ++y) {
                    pos.set(ox+x,oy+y,oz+z);
                    var state = world.getBlockState(pos);
                    if (!state.isAir() && state.isCollisionShapeFullBlock(world,pos)) {
                        int bit = x + 16*y + 256*z;
                        words[bit >>> 5] |= 1 << (bit & 31);
                    }
                }
            }
            if (r == emitter.requested) emitter.snapshot = new Snapshot(r,words);
        }
    }

    private record Request(EmitterSettings config, UeMaterial material, Vec3 origin,
                           GpuEmitter source, Request upstream, int mask, float inherit,FxTransport.Binding binding) {
        boolean live() {
            return source == null || source.requested == upstream && source.simulation.enabled() && source.sprites.enabled() && upstream.live();
        }
    }
    private final Identifier name;
    private final int order;
    private volatile GpuEmitter previewReceiver;
    private final boolean managed;
    private int frameSteps;
    private boolean frameReset, advanced;
    private volatile Request requested;
    private Request active;
    private final PrismGraph.Registration simulation, sprites;
    private final ByteBuffer constants = ByteBuffer.allocateDirect(EmitterSettings.GPU_BYTES).order(ByteOrder.nativeOrder());
    private final TextureTarget[] positions = new TextureTarget[2], velocities = new TextureTarget[2];
    private final ParticleEventPool pool = new ParticleEventPool();
    private int current;
    private final ParticleSimulation.Clock clock = new ParticleSimulation.Clock();
    private boolean closed, fallback;

    public GpuEmitter(Identifier name, int order) { this(name,order,false); }
    private GpuEmitter(Identifier name, int order, boolean managed) {
        this.managed = managed;
        this.name = name;
        this.order = order;
        simulation = PrismGraph.SIMULATION.register(name, order, this::update);
        try { sprites = PrismGraph.HDR_EFFECTS.register(name, order, this::draw); }
        catch (RuntimeException e) { simulation.close(); throw e; }
    }
    public synchronized void play(EmitterSettings config, UeMaterial material, Vec3 origin) {
        start(new Request(Objects.requireNonNull(config),Objects.requireNonNull(material),Objects.requireNonNull(origin),null,null,0,0,null));
    }
    public synchronized void play(PrismAssets.Effect effect, Vec3 origin) {
        Objects.requireNonNull(effect);
        Objects.requireNonNull(origin);
        Math.addExact(order,effect.routes().size());
        play(effect.emitter(),effect.material(),origin);
        try {
            GpuEmitter parent = this;
            int i = 0;
            for (var route : effect.routes()) {
                var childId = Identifier.fromNamespaceAndPath(name.getNamespace(),name.getPath()+"/receiver_"+i);
                var child = new GpuEmitter(childId,order+1+i++,true);
                parent.previewReceiver = child;
                child.playFrom(parent,route,effect.material());
                parent = child;
            }
        } catch (RuntimeException ex) { stop(); throw ex; }
    }
    /** Subscribe to this particular run, sharing its local origin and fixed simulation clock. */
    public synchronized void playFrom(GpuEmitter source, EventRoute route, UeMaterial material) {
        var upstream = source.requested;
        if (upstream == null || !upstream.live() || order <= source.order)
            throw new IllegalArgumentException("需要正在播放的来源，接收器的执行顺序必须在来源之后");
        int hops = 0;
        for (Request r = upstream; r != null; r = r.upstream)
            if (++hops > EventRoute.MAX_HOPS) throw new IllegalArgumentException("最多传递 4 跳");
        start(new Request(route.receiver(),Objects.requireNonNull(material),upstream.origin,source,upstream,
            route.mask(upstream.config),route.inheritVelocity(),null));
    }
    private void start(Request request) {
        if (closed) throw new IllegalStateException("发射器已经关闭");
        if (previewReceiver != null) { previewReceiver.close(); previewReceiver = null; }
        requested = request;
        PLAYING.add(this);
        if (request.config.physics().collision().blocks()) COLLIDERS.add(this); else COLLIDERS.remove(this);
        simulation.setEnabled(true);
        sprites.setEnabled(true);
    }
    public synchronized void stop() {
        requested = null;
        admitted = null;
        PLAYING.remove(this);
        if (previewReceiver != null) { previewReceiver.close(); previewReceiver = null; }
        COLLIDERS.remove(this);
        snapshot = null;
    }
    @Override public synchronized void close() {
        closed = true;
        stop();
        simulation.close();
        sprites.close();
    }
    private volatile boolean previewMode;
    boolean managedPreview() { return previewMode && requested!=null; }
    private FxTransport.Stamp stamp;
    private long cycle;
    private FxTimeline.Pose pose;
    private int restartTick;
    private final List<GpuEmitter> subscribers=new ArrayList<>();
    synchronized void studioPreview(UeMaterial material,Vec3 origin,FxTransport.Binding binding,GpuEmitter source) {
        var run=binding.run();var upstream=source==null?null:source.requested;
        if(source!=null&&(upstream==null||upstream.binding.transport()!=binding.transport()))throw new IllegalStateException("事件来源已停止");
        previewMode=true;
        start(new Request(run.config(),material,origin,source,upstream,run.mask(),run.track().patch().amount(FxPatch.Node.EVENT),binding));
    }
    private void prepareTree(int frame,FxTimeline.Pose parent){
        var t=admitted.binding.track();var next=t.pose(Math.clamp(frame-t.start(),0,t.duration()-1));
        if(parent!=null)next=new FxTimeline.Pose(next.x()+parent.x(),next.y()+parent.y(),next.z()+parent.z(),next.size(),next.gain(),next.alpha(),next.red(),next.green(),next.blue());
        if(pose!=null&&(pose.x()!=next.x()||pose.y()!=next.y()||pose.z()!=next.z()||pose.size()!=next.size()))continuous=false;
        pose=next;
        for(var child:subscribers){child.restartTick=0;child.prepareTree(frame,next);}
    }
    EffectPanel.Status previewStatus() {
        var run=requested;
        if (run==null) return EffectPanel.Status.OFF;
        if (!simulation.enabled() || !sprites.enabled()) return EffectPanel.Status.waiting("绘制暂停");
        if (run!=admitted) return EffectPanel.Status.waiting("等待资源");
        return EffectPanel.Status.live("播放中");
    }
    String toggle(Minecraft mc,String preset,String key) {
        previewMode=true;
        if (requested != null) { stop(); return "GPU 粒子已关闭"; }
        try {
            var target = PreviewControls.target(mc, 4);
            if (target == null) return PreviewControls.BLOCKED;
            var origin = target.add(0, mc.player.getLookAngle().y < -.15 ? 0 : -.8, 0);
            var effect = ParticlePresets.current().effects().get(preset);
            if (effect == null) return "粒子预设未就绪，详情见日志 PrismGraph";
            play(effect,origin);
            return (effect.emitter().mesh()==null ? "GPU 粒子" : "网格粒子") + "  ·  " + (effect.routes().size()+1) + " 级  ·  " + effect.cost().slots() + " 个槽位  ·  "+key+" 停止";
        } catch (RuntimeException e) {
            stop();
            LoggerFactory.getLogger("PrismGraph").warn("GPU 粒子读取失败", e);
            return "GPU 粒子读取失败，详情见日志 PrismGraph";
        }
    }

    static void measure(ParticleMonitor.Usage usage) {
        for(var e:RESIDENT) {
            for(int i=0;i<2;i++) usage.simulation+=ParticleMonitor.bytes(e.positions[i],16)+ParticleMonitor.bytes(e.velocities[i],16);
            usage.simulation+=ParticleMonitor.bytes(e.previous,16);
            usage.events+=e.pool.bytes();
            usage.lists+=e.compact.bytes();
        }
    }
    static void endFrame(boolean suspend) {
        if (suspend) {
            for (var e:PLAYING) e.admitted=null;
            ParticleResourceScheduler.sample(0);
            ParticleResourceScheduler.begin(0,new ParticleResourceScheduler.Plan<>(Set.of(),ParticleResourceScheduler.Demand.ZERO));
        }
        ParticleResourceScheduler.finish();
        var it = RESIDENT.iterator();
        while (it.hasNext()) {
            var emitter = it.next();
            if (suspend || emitter.active == null || !emitter.active.live() || emitter.active != emitter.requested || !emitter.simulation.enabled() || !emitter.sprites.enabled()) {
                emitter.release();
                it.remove();
            }
        }
    }
    private void release() {
        active = null;
        pool.close();
        compact.close();
        if (previous!=null) previous.destroyBuffers();
        previous=null;
        continuous=false;
        for (var bank : List.of(positions, velocities)) for (int i = 0; i < 2; i++) {
            if (bank[i] != null) bank[i].destroyBuffers();
            bank[i] = null;
        }
    }
    private void allocate(PrismGraph.Frame f, Request request) {
        release();
        RESIDENT.add(this);
        var layout=ParticleSimulation.layout(request.config);
        for (int i = 0; i < 2; i++) {
            positions[i] = ParticleEventPool.create("position "+i,layout.motion());
            velocities[i] = ParticleEventPool.create("velocity "+i,layout.motion());
        }
        pool.allocate(f,layout);

        current = 0;
        active = request;
    }
    private GpuBufferSlice parameters(PrismGraph.Frame f, int steps, boolean reset) {
        var c = active.config;
        Vec3 offset = active.origin.subtract(f.level().cameraRenderState.pos);
        if(active.binding!=null)offset=offset.add(pose.x(),pose.y(),pose.z());
        constants.clear();
        var grid = snapshot;
        var o = active.origin;
        c.writeGpu(constants,(float)offset.x,(float)offset.y,(float)offset.z,steps,reset,
            (float)(8 + o.x - Math.floor(o.x)), (float)(8 + o.y - Math.floor(o.y)),
            (float)(8 + o.z - Math.floor(o.z)), grid != null && grid.request == active ? grid.words : EMPTY);
        // Two reserved Shape components: subscription mask and launch multiplier.
        constants.putFloat(72,active.mask).putFloat(76,active.inherit);
        constants.putFloat(188,warmTicks/(float)ParticleSimulation.HZ);
        if(active.binding!=null){
            pose.apply(constants);var patch=active.binding.track().patch();
            int tick=active.binding.run().start()+warmTicks+steps;
            if(active.source!=null&&(!active.binding.track().covers(tick)||!active.upstream.binding.track().covers(tick)))constants.putFloat(72,8);
            // 工作台的发射规则不携带脚本。使用保留的头尾分量，普通脚本和旧资源布局不变。
            constants.putFloat(80+ParticlePhysics.BYTES+12,active.binding.run().publishes()?1:2);
            constants.putFloat(EmitterSettings.GPU_BYTES-ParticleEvents.BYTES-4,patch.has(FxPatch.Node.NOISE)?patch.amount(FxPatch.Node.NOISE):0);
        }
        return f.encoder().transientMemory().uploadGpu(constants.flip(), 256, GpuBuffer.USAGE_UNIFORM);
    }
    private void update(PrismGraph.Frame f) {
        if (managed) return; // 由所属资产的根发射器按时间顺序驱动。
        advanced = false;
        Request request = requested;
        if (request == null || !sprites.enabled()) return;
        if (!request.live()) {
            synchronized (this) { if (requested == request) stop(); }
            return;
        }
        if (request!=admitted) return;
        var source = request.source;
        boolean reset = request != active;
        restartTick=0;
        if(request.binding!=null){
            var binding=request.binding;
            if(source!=null)return; // 接收轨只在上游每次提交后消费一次。
            int target=stamp.frame()-binding.run().start(),limit=ParticleResourceScheduler.stepLimit();
            reset|=cycle!=stamp.cycle();boolean linked=binding.run().linked();
            var step=linked?FxTransport.linked(target,warmTicks,reset,limit):FxTransport.plan(request.config,target,warmTicks,reset,limit);
            cycle=stamp.cycle();restartTick=step.begin();prepareTree(stamp.frame(),null);
            if(step.pending())binding.transport().defer(target-step.begin()-step.count());
            if(linked){
                if(step.reset())dispatch(f,request,0,true);
                for(int i=0;i<step.count()&&requested==request;i++)dispatch(f,request,1,false);
            }else if(step.reset()||step.count()!=0)dispatch(f,request,step.count(),step.reset());
            return;
        }
        int steps;
        if (source != null) {
            if (source.active != request.upstream || !source.advanced) return;
            reset |= source.frameReset;
            steps = source.frameSteps;
        } else {
            double now = (f.level().gameTime + (double)f.level().worldPartialTicks) / 20.0;
            var batch = managedPreview() ? clock.preview(now,reset,ParticleResourceScheduler.stepLimit()) : clock.advance(now,reset);
            reset = batch.reset();
            steps = batch.steps();
        }
        if (!reset && steps == 0) return;
        // 多级链每补一步就让下游消费，不能先跑完所有上游步数再读最后一封事件。
        if (previewReceiver != null && steps>1) {
            for (int i=0; i<steps && requested==request; i++) dispatch(f,request,1,reset && i==0);
            frameSteps=steps;
            frameReset=reset;
        } else dispatch(f,request,steps,reset);
    }
    private void dispatch(PrismGraph.Frame f, Request request, int steps, boolean reset) {
        var source = request.source;
        if (request != active) { allocate(f,request); reset=true; }
        if (reset) {
            continuous=false;
            warmTicks=request.binding==null?0:restartTick;
            pool.reset(f);
            for (int i=0;i<2;i++) {
                f.encoder().clearColorTexture(positions[i].getColorTexture(),new org.joml.Vector4f(0,0,0,-1024));
                f.encoder().clearColorTexture(velocities[i].getColorTexture(),new org.joml.Vector4f());
            }
        }
        elapsed+=steps;
        var params = parameters(f, steps, reset);
        int next = 1 - current;
        var cost=ParticleSimulation.demand(request.config);
        int slots=source==null?ParticleSimulation.warmSlots(request.config,warmTicks+steps):cost.slots();
        pool.step(f,params,source==null?null:source.pool,
            positions[current].getColorTextureView(),velocities[current].getColorTextureView(),
            positions[next].getColorTextureView(),velocities[next].getColorTextureView(),compact,slots,cost.sprites(),reset);
        warmTicks=Math.min(120*ParticleSimulation.HZ,warmTicks+steps);
        current = next;
        frameSteps = steps;
        frameReset = reset;
        advanced = true;
        if(request.binding!=null)for(var receiver:subscribers){
            var child=receiver.admitted;
            if(child!=null&&child==receiver.requested&&child.upstream==request)receiver.dispatch(f,child,steps,reset);
        }
        var receiver=previewReceiver;
        if (receiver != null) {
            var child=receiver.requested;
            if (child!=null && child==receiver.admitted && child.upstream==request && child.live() && receiver.simulation.enabled() && receiver.sprites.enabled())
                receiver.dispatch(f,child,steps,reset);
        }
    }
    private void draw(PrismGraph.Frame f) {
        if (active == null || requested != active || !active.live() || !simulation.enabled()) return;
        if(active.binding!=null&&(active.binding.transport().remaining()>0||!active.binding.run().visible()||!active.binding.track().covers(stamp.frame()))){continuous=false;return;}
        var grid=ParticleSimulation.layout(active.config).motion();
        var batch=new ParticleRenderer.Batch(compact,ParticleSimulation.demand(active.config).sprites(),
            continuous?previous.getColorTextureView():null,continuous?elapsed/(float)ParticleSimulation.HZ:-1f,
            active.binding==null?-1f:(stamp.frame()-active.binding.track().start())/(float)ParticleSimulation.HZ,
            active.binding==null?null:active.binding.track());
        boolean drawn = ParticleRenderer.drawEmitter(f,active.config,active.material,parameters(f,0,false),
            positions[current].getColorTextureView(),velocities[current].getColorTextureView(),
            pool.events(positions[current].getColorTextureView()),pool.launches(velocities[current].getColorTextureView()),batch);
        if (ParticleRenderer.LAYER.time.used()) {
            if (previous==null) previous=ParticleEventPool.create("last displayed positions",grid);
            if (!continuous || elapsed>0) f.encoder().copyTextureToTexture(positions[current].getColorTexture(),previous.getColorTexture(),0,0,0,0,0,grid.width(),grid.height());
        }
        boolean missing = active.config.mesh()!=null && !drawn;
        if (missing && !fallback) LoggerFactory.getLogger("PrismMesh").warn("网格资源或动作缺失，或单发射器超过 200 万三角形，改用平面粒子：{}",active.config.mesh());
        fallback = missing;
    }
}
