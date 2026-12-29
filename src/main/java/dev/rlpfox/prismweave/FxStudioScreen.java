package dev.rlpfox.prismweave;

import com.google.gson.*;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import net.neoforged.fml.loading.FMLPaths;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.*;
import java.util.*;
import static com.mojang.blaze3d.platform.InputConstants.*;
import static dev.rlpfox.prismweave.FxLayout.*;
import static dev.rlpfox.prismweave.FxWorkbench.*;
import static dev.rlpfox.prismweave.FxTimeline.*;
import dev.rlpfox.prismweave.FxTimeline.Key;

/** 多轨编辑。中间直接显示游戏世界，所有发射器共用预览锚点和时间轴。 */
final class FxStudioScreen extends PanelInputScreen {
    private enum Dialog { NONE,FILES,SAMPLES,EDIT,IMPORT,CONFLICT,QUIT,ERROR,CLIP,INPUT,CHANNEL,MATERIAL,MAT_EDIT,BIND,PROJECT,REMOVE }
    private enum Input { START,DURATION,LENGTH,NAME,FRAME,VALUE,KEYTIME,SCALAR,NODE }
    private final FxCanvas canvas=new FxCanvas();
    private boolean board;
    private FxPatch.Node editing;
    private void canvas(boolean events){
        board=true;hidden=false;timeline=true;canvas.events=events;canvas.home(width,height);
        message(events?"把出生、碰撞或死亡拖到另一轨左侧  /  右键输入断开":"拖标题移动 · 拖端口连线 · 右键输入断线 · 点数值编辑",MINT);
    }
    private void patch(FxCanvas.Change change){
        if(change==null)return;
        int i=change.id();var p=session.project();var t=p.tracks().get(i);
        if(t.patch().equals(change.patch())){select(i);return;}
        session.commit(p.replace(i,t.patch(change.patch())),i);
        if(change.layout()){autosave=15;version=session.revision;cost=cost();return;}
        boolean preview=playing();changed();if(preview&&!playing())return;
        var g=change.patch();
        if(canvas.events){
            if(g.source()>=0)message("已接入第 "+(g.source()+1)+" 轨 · "+FxCanvas.TRIGGERS[g.event().ordinal()]+" · 取代连续生成",MINT);
            else message(g.has(FxPatch.Node.SPAWN)?"已断开事件，恢复连续生成":"已断开事件，生成端未连接",AMBER);
        }else if(!g.bound())message("材质链断开，暂用柔光 · 从材质连到滤镜再接输出",AMBER);
        else message("连线已更新  /  Ctrl+Z 撤销",MINT);
    }
    private int matPage,scalar;
    private String[] matActions;
    private List<String> matReport;
    private final Screen parent;
    private final FxSession session=new FxSession();
    private final Path folder=FMLPaths.CONFIGDIR.get().resolve("prismweave/projects/timeline");
    private final Path draft=folder.resolve("draft.fx.json"),recovery=folder.resolve("recovery.fx.json");
    private final List<GpuEmitter> emitters=new ArrayList<>();
    private FxTransport clock;
    private Object level;
    private ParticlePresets.Data generation;
    private Vec3 anchor;
    private Dialog dialog=Dialog.NONE;
    private Input field;
    private FxLayout layout;
    private FxStrip strip,dragStrip;
    private FxCurve curve;
    private boolean curveMode;
    private Track drag;
    private String dragMode="";
    private int dragFrame,dragKey;
    private Document incoming;
    private FxTimeline projectIn;
    private FxMaterial materialIn;
    private FxSession.Merge merge;
    private Channel channel=Channel.GAIN;
    private int cursor,zoom=1,snap=1,speed=100;
    private int conflict,group,scroll,editIndex,version=-1;
    private String notice="工程 → 三轨示范  /  拖标尺定位  /  点参数编辑选中轨",problem="";
    private boolean timeline=true,hidden,compare,closed,openingSaved;
    private int tint=DIM,autosave;
    private Peak peak=session.network().peak;
    private ParticleSimulation.Cost cost=cost();
    FxStudioScreen(Screen parent){super(Component.literal("棱光 · 多轨特效工作台"));this.parent=parent;}
    @Override public boolean isPauseScreen(){return false;}
    @Override public void extractBackground(GuiGraphicsExtractor g,int x,int y,float partial){}
    @Override protected void init(){super.init();layout=null;clearDrag();canvas.cancel();if(board)canvas.home(width,height);}
    private ParticleSimulation.Cost cost(){return ParticleSimulation.cost(compile(session.doc().values()),List.of());}
    boolean playing(){return clock!=null;}
    private boolean running(){return playing()&&!clock.paused();}
    private int frame(){return playing()?clock.frame():cursor;}
    private int local(){int f=frame();if(!session.track().covers(f))throw new IllegalArgumentException("请先把播放头移到选中片段内");return f-session.track().start();}
    private void message(String s,int color){notice=s;tint=color;}
    private void error(Exception ex){
        problem=Objects.toString(ex.getMessage(),"参数不完整，请检查文件格式").replace('\n',' ');
        if(ex instanceof NumberFormatException||ex instanceof ArithmeticException)problem="数值格式不正确，帧号和时长需要整数";
        if(dialog==Dialog.EDIT||dialog==Dialog.INPUT){message(problem,WARN);return;}
        dialog=Dialog.ERROR;
    }
    void stopPreview(){for(var e:emitters)e.stop();clock=null;cursor=0;compare=false;version=-1;}
    private void texture(UeMaterial m){
        if(m.texture()!=null&&minecraft.getResourceManager().getResource(Identifier.parse(m.texture())).isEmpty())
            throw new IllegalArgumentException("未找到 "+m.texture()+"。请启用随材质生成的资源包，再重新预览");
    }
    private void play(boolean original,int at,boolean pause){
        if(minecraft.level==null||minecraft.player==null){message("进入世界后才能预览",WARN);return;}
        if(ParticleResourceScheduler.guard.cooling(System.nanoTime())){message("粒子保护冷却中，请稍后重试",WARN);return;}
        var data=ParticlePresets.current();var star=data.effects().get("star_rain");
        if(star==null){message("缺少星雨材质，请检查资源包并重载",WARN);return;}
        var p=session.project();var network=original?new FxNetwork(p,true):session.network();var budget=network.peak;
        if(budget.tracks()==0){stopPreview();message("没有可播放轨道，请连接生成端口或取消静音",AMBER);return;}
        var candidates=new ArrayList<UeMaterial>();var tracks=network.runs;
        for(var run:tracks){var mat=network.material(run,star.material());texture(mat);candidates.add(mat);}
        if(level!=minecraft.level||anchor==null){
            var target=PreviewControls.target(minecraft,4);
            if(target==null){message(PreviewControls.BLOCKED,WARN);return;}
            var pos=target.add(0,minecraft.player.getLookAngle().y<-.15?0:-.75,0);
            if(!minecraft.level.getBlockState(net.minecraft.core.BlockPos.containing(pos)).isAir())pos=target;
            if(!minecraft.level.getBlockState(net.minecraft.core.BlockPos.containing(pos)).isAir()){message("找不到空位，请退出后对准开阔处",WARN);return;}
            anchor=pos;level=minecraft.level;
        }
        while(emitters.size()<tracks.size())emitters.add(new GpuEmitter(PrismWeave.id("fx_studio_preview_"+emitters.size()),90+emitters.size()));
        var transport=new FxTransport(p,at,pause,speed);
        var byId=new HashMap<Integer,GpuEmitter>();
        for(int i=0;i<emitters.size();i++){
            if(i<tracks.size()){
                var run=tracks.get(i);var emitter=emitters.get(i);byId.put(run.id(),emitter);
                emitter.studioPreview(candidates.get(i),anchor,new FxTransport.Binding(transport,run),byId.get(run.parent()));
            }
            else emitters.get(i).stop();
        }
        clock=transport;generation=data;compare=original;version=session.revision;peak=budget;
        message(original?"对比来源参数 · 保留当前材质和关键帧":"空格暂停或继续  /  左右逐帧  /  Tab 看景",MINT);
    }
    private void seek(int f){
        cursor=Math.clamp(f,0,session.project().length()-1);
        if(playing())clock.seek(cursor);else play(false,cursor,true);
    }
    private void hold(){if(playing())clock.pause(true);}
    @Override public void tick(){
        if(playing()&&(minecraft.level!=level||minecraft.player==null||generation!=ParticlePresets.current())){
            stopPreview();anchor=null;message("场景或资源已变化，请重新预览",AMBER);
        }
        if(autosave>0&&--autosave==0)backup();
    }
    private void backup(){
        try{FxProjectIO.save(recovery,session.project(),false);}
        catch(Exception ex){message("恢复稿写入失败，请手动保存："+ex.getMessage(),WARN);}
    }
    private void changed(){
        endInput();dialog=Dialog.NONE;cost=cost();peak=session.network().peak;autosave=15;cursor=Math.min(frame(),session.project().length()-1);
        if(playing()){
            boolean paused=!running();int at=cursor;stopPreview();cursor=at;
            try{play(false,at,paused);}catch(RuntimeException ex){message("已修改，预览暂停："+ex.getMessage(),WARN);}
        }else message("已更新，第 "+(session.index()+1)+" 轨  /  可撤销",MINT);
    }
    private void commit(Document d){session.commit(d);changed();}
    private void replace(Track t){session.replace(t);changed();}
    private void select(int i){session.select(i);scroll=0;cost=cost();}
    private void history(boolean forward){
        var before=session.network();
        if(!session.history(forward)){message(forward?"没有可重做的修改":"没有可撤销的修改",DIM);return;}
        if(session.network()==before){
            autosave=15;version=session.revision;cost=cost();
            message(forward?"已重做排版":"已撤销排版",MINT);
        }else changed();
    }
    private void saveDraft()throws IOException{
        session.save(draft);autosave=0;dialog=Dialog.NONE;
        message("已保存  /  config/prismweave/projects/timeline/draft.fx.json",MINT);backup();
    }
    private void adjust(int i,int dir){
        var f=FIELDS[group][i];var next=session.doc().copy();
        var value=dir==0?new BigDecimal(inputValue()):FxSession.get(next.values(),f.path()).getAsBigDecimal().add(new BigDecimal(f.step()).multiply(BigDecimal.valueOf(dir)));
        FxSession.put(next.values(),f.path(),new JsonPrimitive(value));commit(next);
    }
    private void ember(){
        var next=session.doc().copy();var v=next.values();v.addProperty("rate",48);v.addProperty("lifetime",.75);
        v.add("startColor",array(2,.46f,.08f,1));v.add("endColor",array(.65f,.06f,.01f,0));
        if(v.has("deathBurst"))next.toggle("deathBurst");commit(next);group=4;scroll=0;
    }
    private void review(Path file)throws IOException{
        var result=FxProjectIO.read(file);openingSaved=file.equals(draft);incoming=result.emitter();projectIn=result.project();materialIn=result.material();
        if(materialIn!=null){texture(materialIn.compile());matReport=materialIn.report();dialog=Dialog.BIND;}
        else if(projectIn!=null)dialog=Dialog.PROJECT;
        else dialog=Dialog.IMPORT;
    }
    private void continueMerge(){if(conflict<merge.conflicts().size()){dialog=Dialog.CONFLICT;return;}commit(merge.draft());message("重导已合并，修改可一次撤销",MINT);}
    @Override public void onFilesDrop(List<Path> files){
        if(canvas.busy()||dragStrip!=null||dialog!=Dialog.NONE&&dialog!=Dialog.FILES&&dialog!=Dialog.MATERIAL)return;
        try{if(files.size()!=1)throw new IOException("一次只拖入一个工程、发射器或材质 JSON");review(files.getFirst());}
        catch(Exception ex){error(ex);}layout=null;
    }
    private void cancel(){endInput();dialog=Dialog.NONE;incoming=null;merge=null;projectIn=null;materialIn=null;problem="";layout=null;}
    private void exit(){minecraft.gui.setScreen(parent);}
    @Override public void onClose(){
        if(canvas.busy())canvas.cancel();else if(dragStrip!=null)clearDrag();else if(hidden)hidden=false;else if(dialog!=Dialog.NONE)cancel();else if(board)board=false;else if(session.dirty())dialog=Dialog.QUIT;else exit();layout=null;
    }
    @Override public void removed(){if(!closed){closed=true;for(var e:emitters)e.close();clock=null;if(autosave>0)backup();}super.removed();}
    private void prompt(Input kind){
        hold();field=kind;problem="";dialog=Dialog.INPUT;
        switch(kind){
            case NAME -> beginInput("轨道名",session.track().name(),Format.TEXT,40);
            case VALUE,SCALAR,NODE -> beginInput("数值","",Format.DECIMAL,14);
            default -> beginInput("帧数","",Format.INTEGER,14);
        }
    }
    private void materialPage(int page){
        var mat=session.track().material();if(mat==null)throw new IllegalArgumentException("请先绑定材质");
        matPage=page;var actions=new ArrayList<String>();int count=mat.compile().texture()==null?6:FxMaterial.CONTROLS.size();
        for(int id=page*6;id<Math.min(count,page*6+6);id++)actions.add("scalar"+id+":"+FxMaterial.CONTROLS.get(id).label()+" "+FxStrip.value(mat.value(id)));
        if(page>0)actions.add("matBack:上一页");if((page+1)*6<count)actions.add("matNext:下一页");actions.add("material:返回材质");actions.add("cancel:关闭");
        matActions=actions.toArray(String[]::new);dialog=Dialog.MAT_EDIT;
    }
    private void applyInput()throws IOException{
        String input=inputValue();
        var t=session.track();int n=field==Input.NAME||field==Input.VALUE||field==Input.SCALAR||field==Input.NODE?0:Integer.parseInt(input);
        switch(field){
            case NODE -> replace(t.patch(t.patch().amount(editing,Float.parseFloat(input))));
            case SCALAR -> {replace(t.bind(t.material().edit(scalar,Float.parseFloat(input))));materialPage(matPage);}
            case NAME -> replace(t.named(input.strip()));
            case START -> replace(t.span(n,t.duration()));
            case DURATION -> replace(t.span(t.start(),n));
            case LENGTH -> {session.commit(session.project().duration(n),session.index());changed();}
            case FRAME -> {if(n<0||n>=session.project().length())throw new IllegalArgumentException("定位超出工程");seek(n);cancel();}
            case VALUE -> {int f=local();var old=t.at(channel,f);replace(t.key(channel,f,new Key(channel,f,Float.parseFloat(input),old==null?Ease.LINEAR:old.ease())));}
            case KEYTIME -> {int f=local();var k=t.at(channel,f);if(k==null)throw new IllegalArgumentException("当前位置没有关键帧");replace(t.key(channel,f,new Key(channel,n,k.value(),k.ease())));seek(t.start()+n);}
        }
    }
    private void open(FxTimeline p){
        for(var t:p.tracks())if(t.material()!=null)texture(t.material().compile());
        session.commit(p,0);stopPreview();board=false;timeline=true;curveMode=false;zoom=1;changed();
    }
    private void act(String cmd){
        if(cmd.isEmpty())return;layout=null;
        try{
            var parts=cmd.split(":");int i=parts.length>1?Integer.parseInt(parts[1]):0;
            var t=session.track();var p=session.project();int index=session.index();
            switch(parts[0]){
                case "board","events" -> canvas(cmd.equals("events"));
                case "backStrip" -> {board=false;timeline=true;}
                case "focus" -> {select(i);canvas(false);}
                case "focusView" -> {canvas.focus();message(canvas.events?"已定位选中轨道":"已居中，保留节点排版",MINT);}
                case "arrange" -> {
                    var next=p;
                    for(int id=0;id<p.tracks().size();id++)if(canvas.events||id==index){
                        var item=p.tracks().get(id);var g=item.patch();var positions=new HashMap<>(g.positions());
                        if(positions.keySet().removeIf(node->(node==FxPatch.Node.EVENT)==canvas.events))
                            next=next.replace(id,item.patch(new FxPatch(g.wires(),positions,g.amounts(),g.source(),g.event())));
                    }
                    if(next!=p){session.commit(next,index);autosave=15;version=session.revision;}
                    canvas(canvas.events);
                }
                case "amount","inherit" -> {
                    if(parts[0].equals("inherit")){select(i);editing=FxPatch.Node.EVENT;}else editing=FxPatch.Node.values()[i];
                    prompt(Input.NODE);
                }
                case "prevTrack","nextTrack" -> select(Math.floorMod(index+(cmd.equals("prevTrack")?-1:1),p.tracks().size()));
                case "params" -> {board=false;timeline=false;group=i;scroll=0;}
                case "timeline" -> {timeline=!timeline;scroll=0;}
                case "samples" -> dialog=Dialog.SAMPLES;
                case "glassSample","slashSample" -> {
                    String path=cmd.equals("glassSample")?"tide/bound.fx.json":"slash.fx.json";
                    try(var file=FxStudioScreen.class.getResourceAsStream("/prismweave-import/"+path)){
                        if(file==null)throw new IOException("缺少材质示例");
                        open(FxProjectIO.decode(parse(file,FxProjectIO.LIMIT_BYTES)));play(false,36,false);
                    }
                }
                case "linked" -> {
                    try(var file=FxStudioScreen.class.getResourceAsStream("/prismweave-import/relay.fx.json")){
                        if(file==null)throw new IOException("缺少事件联动示例");
                        open(FxProjectIO.decode(parse(file,FxProjectIO.LIMIT_BYTES)));play(false,0,false);canvas(true);
                    }
                }
                case "track" -> select(i);
                case "add" -> {session.append(Track.of(blank(),p.length()));changed();}
                case "duplicate" -> {session.append(t.named(t.name().substring(0,Math.min(36,t.name().length()))+" 副本").document(t.doc().copy()));changed();}
                case "delete" -> dialog=Dialog.REMOVE;
                case "remove" -> {session.commit(p.remove(index),Math.max(0,index-1));changed();}
                case "mute" -> replace(t.flags(!t.mute(),t.solo()));
                case "solo" -> replace(t.flags(false,!t.solo()));
                case "clip" -> {hold();dialog=Dialog.CLIP;}
                case "before","after" -> {int dest=Math.clamp(index+(cmd.equals("before")?-1:1),0,p.tracks().size()-1);session.commit(p.move(index,dest),dest);changed();}
                case "start" -> prompt(Input.START);
                case "duration" -> prompt(Input.DURATION);
                case "length" -> prompt(Input.LENGTH);
                case "rename" -> prompt(Input.NAME);
                case "goto" -> prompt(Input.FRAME);
                case "keyTime" -> {if(t.at(channel,local())==null)throw new IllegalArgumentException("请先选中关键帧");prompt(Input.KEYTIME);}
                case "keyValue" -> {local();prompt(Input.VALUE);}
                case "enter" -> applyInput();
                case "curve" -> {
                    curveMode=!curveMode;
                    if(curveMode){hold();if(!t.covers(frame()))seek(t.start());message("双击曲线区加点  /  拖点调时间与数值  /  K 增删",MINT);}
                }
                case "channel" -> dialog=Dialog.CHANNEL;
                case "ch" -> {channel=Channel.values()[i];cancel();}
                case "key","ease" -> {
                    hold();int f=local();var k=t.at(channel,f);
                    if(cmd.equals("key"))replace(t.key(channel,f,k==null?new Key(channel,f,t.sample(channel,f),Ease.LINEAR):null));
                    else if(k!=null)replace(t.key(channel,f,new Key(channel,f,k.value(),Ease.values()[(k.ease().ordinal()+1)%Ease.values().length])));
                    else message("请先点打关键帧，再切换保持、线性或缓入缓出",AMBER);
                }
                case "prev","next" -> {
                    int f=frame(),dest=cmd.equals("prev")?t.start():t.end()-1;
                    for(var k:t.keys())if(k.channel()==channel){int pos=t.start()+k.frame();if(cmd.equals("prev")&&pos<f)dest=Math.max(dest,pos);if(cmd.equals("next")&&pos>f)dest=Math.min(dest,pos);}seek(dest);
                }
                case "loop" -> {session.commit(p.flipLoop(),index);changed();}
                case "speed" -> {speed=speed==200?25:speed*2;if(playing())clock.speed(speed);}
                case "zoom" -> zoom=zoom==64?1:zoom*2;
                case "snap" -> snap=switch(snap){case 1->3;case 3->6;case 6->15;case 15->30;default->1;};
                case "group" -> {group=i;scroll=0;}
                case "play" -> play(false,0,false);
                case "pause" -> {if(playing())clock.pause(!clock.paused());else play(false,cursor,false);}
                case "compare" -> play(!compare,frame(),playing()&&!running());
                case "stop" -> {stopPreview();peak=session.network().peak;message("已停止，播放头回到起点",DIM);}
                case "close" -> onClose();
                case "cancel" -> cancel();
                case "view" -> hidden=!hidden;
                case "files" -> dialog=Dialog.FILES;
                case "draft" -> review(Files.exists(draft)?draft:folder.resolveSibling("r139").resolve("draft.fx.json"));
                case "recover" -> review(Files.exists(recovery)?recovery:folder.resolveSibling("r139").resolve("recovery.fx.json"));
                case "save" -> saveDraft();
                case "saveExit" -> {saveDraft();exit();}
                case "leave" -> {FxProjectIO.save(recovery,p,false);autosave=0;exit();}
                case "export","single" -> {
                    boolean one=cmd.equals("single");var name=(one?"particles-":"sequence-")+System.currentTimeMillis()+".json";
                    if(one)FxWorkbench.save(folder.resolve(name),session.doc(),true);else FxProjectIO.save(folder.resolve(name),p,true);
                    dialog=Dialog.NONE;message("已导出  /  timeline/"+name,MINT);
                }
                case "star" -> commit(star());
                case "blank" -> commit(blank());
                case "ember" -> ember();
                case "demo" -> {open(FxTimeline.demo());play(false,0,false);}
                case "crossfire" -> {
                    try(var file=FxStudioScreen.class.getResourceAsStream("/prismweave-import/crossfire.fx.json")){
                        if(file==null)throw new IOException("未找到双源示例");
                        open(FxProjectIO.decode(parse(file,FxProjectIO.LIMIT_BYTES)));select(1);channel=Channel.X;play(false,0,false);
                    }
                }
                case "accept" -> replace(t.document(incoming).named(Track.of(incoming,t.duration()).name()));
                case "append" -> {session.append(Track.of(incoming,p.length()));timeline=true;changed();}
                case "load" -> {open(projectIn);if(openingSaved){session.markOpened();autosave=0;}}
                case "material" -> {matReport=t.material()==null?List.of("当前使用默认星雨材质"):t.material().report();dialog=Dialog.MATERIAL;}
                case "glow" -> {replace(t.bind(FxMaterial.glow()));materialPage(0);}
                case "matEdit" -> materialPage(0);
                case "matNext" -> materialPage(matPage+1);
                case "matBack" -> materialPage(matPage-1);
                case "scalar" -> {scalar=i;prompt(Input.SCALAR);}
                case "matExport" -> {
                    var name="material-"+System.currentTimeMillis()+".fxmat.json";
                    Files.createDirectories(folder);Files.writeString(folder.resolve(name),t.material().encode()+"\n",StandardOpenOption.CREATE_NEW);
                    cancel();message("材质已另存至 timeline/"+name,MINT);
                }
                case "bind" -> replace(t.bind(materialIn));
                case "unbind" -> replace(t.bind(null));
                case "merge" -> {merge=session.merge(incoming);conflict=0;continueMerge();}
                case "local","new" -> {merge.choose(merge.conflicts().get(conflict++),cmd.equals("new"));continueMerge();}
                case "undo","redo" -> history(cmd.equals("redo"));
                case "up" -> scroll=Math.max(0,scroll-1);
                case "down" -> scroll++;
                case "plus","minus" -> adjust(i,parts[0].equals("plus")?1:-1);
                case "edit" -> {editIndex=i;problem="";dialog=Dialog.EDIT;beginInput(FIELDS[group][i].label(),"",Format.DECIMAL,14);}
                case "apply" -> adjust(editIndex,0);
                case "reset" -> {
                    String path=FIELDS[group][editIndex].path();var old=FxSession.get(session.doc().source().base(),path);
                    if(old==null)old=FxSession.get(star().values(),path);
                    var next=session.doc().copy();FxSession.put(next.values(),path,old);commit(next);
                }
                case "toggle" -> {var next=session.doc().copy();next.toggle(option(group));scroll=0;commit(next);}
            }
        }catch(Exception ex){error(ex);}
    }
    private void drawDialog(FxLayout ui){
        var t=session.track();var p=session.project();
        switch(dialog){
            case FILES -> ui.modal("工程   /   多轨创作",List.of("拖入粒子、时间轴或材质 JSON，先看报告再决定。","导出整组保留时间轴；单轨仅导出当前发射规则。","config/prismweave/projects/timeline/"),"draft:打开已保存","recover:恢复稿","crossfire:双源示例","export:导出整组","single:导出单轨","demo:三轨示范","star:重置星雨","blank:空白光点","ember:余烬配方","linked:联动示例","samples:动态素材","cancel:返回");
            case SAMPLES -> ui.modal("棱光原创  /  实时节点",List.of("弦月剑光：冰蓝弧刃，三秒旋转一周。","潮汐玻璃：青紫波纹沿菱形切面流动。","选择后替换预览，可用 Ctrl+Z 返回。"),"slashSample:弦月剑光","glassSample:潮汐玻璃","cancel:返回");
            case REMOVE -> ui.modal("删除轨道",List.of("确认移除「"+t.name()+"」及其关键帧？","至少保留一条轨道。"),"cancel:返回","remove:删除");
            case CLIP -> ui.modal("片段   /   "+t.name(),List.of("60 帧 = 1 秒   /   起点 "+t.start()+"   时长 "+t.duration()+"   总长 "+p.length(),"拖动片段调整起点，拖右边缘调整长度。","拖橙色关键帧移动，切换通道可编辑其他曲线。"),"start:起点帧","duration:时长帧数","length:总长帧数","rename:改名","before:轨道上移","after:轨道下移","keyTime:移关键帧","goto:跳到帧","cancel:返回");
            case INPUT -> {
                String title=switch(field){case START->"片段起点 · 帧";case DURATION->"片段时长 · 帧数";case LENGTH->"工程总长 · 帧数";case NAME->"修改轨道名";case FRAME->"跳到工程帧";case VALUE->channel.title+" · 关键帧值";case KEYTIME->"关键帧位置 · 相对片段起点";case NODE->editing.title+(editing==FxPatch.Node.EVENT?" · 速度继承倍率":"")+" · 当前 "+FxStrip.value(t.patch().amount(editing));case SCALAR->FxMaterial.CONTROLS.get(scalar).label()+" · 当前 "+FxStrip.value(t.material().value(scalar));};
                String hint=switch(field){case NAME->"最多 40 个字符";case VALUE->"范围 "+channel.min+" 到 "+channel.max+"，在当前位置新增或修改";case KEYTIME->"范围 0 到 "+(t.duration()-1);case NODE->"范围 "+(editing==FxPatch.Node.EVENT?"-8":"0")+" 到 "+editing.max+"  /  接线后生效";case SCALAR->"仅修改当前轨道；输入后按回车，Ctrl+Z 可撤销";default->"60 帧 = 1 秒  /  起点 "+t.start()+"  时长 "+t.duration()+"  总长 "+p.length();};
                ui.inputModal(title,hint,problem.isEmpty()?"回车确认  /  Esc 取消":"! "+problem,"enter:确认","cancel:返回");
            }
            case CHANNEL -> {
                var ids=new ArrayList<String>();for(var c:Channel.values())ids.add("ch"+c.ordinal()+":"+c.title);
                ids.add("cancel:返回");ui.modal("动画通道",List.of("材质通道是节点倍率，接通对应节点后生效。","方向是整轨视觉偏移，单位为格；不移动碰撞场。"),ids.toArray(String[]::new));
            }
            case MATERIAL -> {
                var lines=new ArrayList<>(matReport);lines.add(0,"拖入材质 JSON 绑定到本轨，其他轨道不变。");
                if(t.material()==null)ui.modal("材质   /   "+t.name(),lines,"glow:新建柔光","cancel:返回");
                else ui.modal("材质   /   "+t.name(),lines,"matEdit:编辑参数","matExport:另存材质","unbind:还原默认","cancel:返回");
            }
            case MAT_EDIT -> ui.modal("材质参数   /   "+t.material().name(),List.of("点数值修改；节点图可以覆盖默认光照和透明度。",matPage==2?"每秒帧数为 0 时按粒子寿命播放。":"改动只影响这条轨道，不修改导入文件。"),matActions);
            case BIND -> ui.modal("绑定到   /   "+t.name(),matReport,"bind:确认绑定","cancel:取消");
            case PROJECT -> ui.modal("打开时间轴",List.of(projectIn.tracks().size()+" 条轨道   /   "+FxStrip.time(projectIn.length())+" 秒   /   "+(projectIn.loop()?"循环":"单次"),"将替换当前工程，可撤销。"),"load:打开工程","cancel:返回");
            case QUIT -> ui.modal("草稿还有修改",List.of("保存会更新正式稿。仅留恢复稿不会改动正式稿。"),"saveExit:保存退出","leave:仅留恢复稿","cancel:继续编辑");
            case ERROR -> {
                var lines=new ArrayList<String>();String rest=problem;
                for(int i=0;i<7&&!rest.isEmpty();i++){
                    String s=font.plainSubstrByWidth(rest,Math.min(400,width-16)-30);if(s.isEmpty())break;
                    lines.add(s);rest=rest.substring(s.length());
                }
                ui.modal("请检查   /   "+(playing()?"保留原预览":"返回后可继续编辑"),lines,"cancel:知道了");
            }
            case EDIT -> {
                var f=FIELDS[group][editIndex];String key=f.path();var orig=FxSession.get(session.doc().source().base(),key);
                ui.inputModal(GROUPS[group]+"   /   "+f.label(),"当前  "+number(FxSession.get(session.doc().values(),key))+"    来源  "+number(orig),problem.isEmpty()?"回车确认  /  Esc 取消  /  还原仅修改这一项":"! "+problem,"apply:确认","reset:还原此项","cancel:返回");
            }
            case IMPORT -> {
                var lines=new ArrayList<>(incoming.source().report());lines.add("替换保留本轨的时长、关键帧与材质。");
                if(incoming.source().engine().equals(session.doc().source().engine())&&incoming.values().equals(incoming.source().base())&&incoming.muted().isEmpty())
                    ui.modal("导入   /   "+incoming.source().name(),lines,"append:新增轨道","accept:替换本轨","merge:同源重导","cancel:取消");
                else ui.modal("导入   /   "+incoming.source().name(),lines,"append:新增轨道","accept:替换本轨","cancel:取消");
            }
            case CONFLICT -> {
                var c=merge.conflicts().get(conflict);
                ui.modal("重导冲突  "+(conflict+1)+" / "+merge.conflicts().size()+"    "+c.path(),List.of("上次来源   "+c.original(),"我的修改   "+c.local(),"新来源      "+c.incoming(),"全部选择后一次生效，取消则全部放弃。"),"local:保留我的","new:采用新值","cancel:取消");
            }
            default -> {}
        }
    }
    @Override public void extractRenderState(GuiGraphicsExtractor g,int mx,int my,float partial){
        FxLayout ui=new FxLayout(width,height);scroll=Math.clamp(scroll,0,ui.maxScroll(group,session.doc()));
        if(dialog==Dialog.NONE){
            int f=frame();String status=!playing()?"未播放":clock.waiting()?"等待资源":clock.remaining()>0?"定位中 · 还差 "+clock.remaining()+" 帧":running()?"播放中":"暂停";
            status=FxStrip.time(f)+"s  ·  "+status+(compare?"  ·  来源":"  #"+(playing()?version:session.revision));
            if(board&&!hidden)canvas.draw(ui,session,mx,my,running(),status,notice,tint);
            else if(timeline&&!hidden){
                if(dragStrip==null){
                    strip=new FxStrip(width,height,session.project().length(),f,zoom,session.index(),session.project().tracks().size(),curveMode);
                    curve=curveMode?new FxCurve(strip,height,session.track(),channel):null;
                }
                strip.draw(ui,session,f,channel,zoom,snap,speed,running(),status,notice,tint,peak,drag,curve);
            }else ui.main(session,group,scroll,status,notice,tint,hidden,compare,cost);
        }else drawDialog(ui);
        for(var b:ui.boxes){
            int x=b.x(),y=b.y();boolean hot=!b.action().isEmpty()&&!b.action().equals("pan")&&!b.action().startsWith("card:")&&b.contains(mx,my);
            if(b.fill()!=0)g.fill(x,y,x+b.w(),y+b.h(),b.fill());
            if(hot){g.fill(x,y,x+b.w(),y+b.h(),0x335de4df);g.fill(x,y+b.h()-1,x+b.w(),y+b.h(),TEXT);}
            if(b.label().isEmpty())continue;
            int w=b.w()-(b.centered()?4:0);String s=b.label();
            if(font.width(s)>w)s=font.plainSubstrByWidth(s,Math.max(0,w-font.width("…")))+"…";
            g.text(font,s,b.centered()?x+(b.w()-font.width(s))/2:x,y+(b.h()-8)/2,b.ink(),b.ink()!=DARK);
        }
        var box=ui.inputBox;
        if(box!=null)drawInput(g,box.x(),box.y(),box.w(),mx,my,partial);
        layout=ui;
    }
    private void clearDrag(){dragStrip=null;drag=null;dragMode="";}
    private void beginDrag(String action,double x){
        hold();dragStrip=strip;dragFrame=strip.frame(x,snap);dragMode="seek";
        if(action.startsWith("lane:")){
            select(Integer.parseInt(action.substring(5)));var t=session.track();
            if(Math.abs(strip.px(t.end())-x)<=4)dragMode="trim";
            else if(t.covers(strip.frame(x,1)))dragMode="move";
            for(var k:t.keys())if(k.channel()==channel&&Math.abs(strip.px(t.start()+k.frame())-x)<=3){dragMode="key";dragKey=k.frame();seek(t.start()+dragKey);return;}
        }
        if(dragMode.equals("seek"))seek(dragFrame);
    }
    @Override public boolean mouseClicked(MouseButtonEvent e,boolean twice){
        if(layout==null)return true;
        if(layout.inputBox!=null&&super.mouseClicked(e,twice))return true;
        String action=layout.hit(e.x(),e.y());
        try{
            if(board&&!hidden&&dialog==Dialog.NONE&&(action.equals("pan")||action.startsWith("card:")||action.startsWith("jack:"))){
                if(e.button()==MOUSE_BUTTON_LEFT||e.button()==MOUSE_BUTTON_RIGHT)patch(canvas.press(action,(int)e.x(),(int)e.y(),e.button()==MOUSE_BUTTON_RIGHT));
                return true;
            }
            if(e.button()!=MOUSE_BUTTON_LEFT||canvas.busy())return true;
            if(action.equals("curveArea")&&curve!=null){
                hold();var t=session.track();int k=curve.closest(t,e.x(),e.y());
                if(k>=0){dragStrip=strip;dragMode="curveKey";dragKey=k;seek(t.start()+k);}
                else if(twice){
                    int f=strip.frame(e.x(),snap);if(!t.covers(f))throw new IllegalArgumentException("请在当前片段范围内添加关键帧");
                    int pos=f-t.start();var old=t.at(channel,pos);
                    replace(t.key(channel,pos,new Key(channel,pos,curve.value(e.y()),old==null?Ease.LINEAR:old.ease())));seek(f);
                }else beginDrag("seek",e.x());
            }else if(action.equals("seek")||action.startsWith("lane:"))beginDrag(action,e.x());
            else if(action.matches("ch[0-9]{1,2}"))act("ch:"+action.substring(2));
            else if(action.startsWith("scalar"))act("scalar:"+action.substring(6));
            else act(action);
        }catch(Exception ex){clearDrag();error(ex);}return true;
    }
    @Override public boolean mouseDragged(MouseButtonEvent e,double dx,double dy){
        if(isDragging())return super.mouseDragged(e,dx,dy);
        if(canvas.busy()){canvas.drag((int)e.x(),(int)e.y());return true;}
        if(dragStrip==null)return true;
        int f=dragStrip.frame(e.x(),snap);var t=session.track();drag=null;
        try{
            switch(dragMode){
                case "seek" -> seek(f);
                case "move" -> drag=t.span(Math.clamp(t.start()+f-dragFrame,0,session.project().length()-t.duration()),t.duration());
                case "trim" -> drag=t.span(t.start(),Math.max(1,f+1-t.start()));
                case "key","curveKey" -> {
                    var k=t.at(channel,dragKey);int local=Math.clamp(f-t.start(),0,t.duration()-1);
                    float val=dragMode.equals("curveKey")?curve.value(e.y()):k.value();
                    drag=t.key(channel,dragKey,new Key(channel,local,val,k.ease()));
                    message(channel.title+"  "+FxStrip.value(val)+"   /   第 "+(local+t.start())+" 帧  ·  松开确认，Esc 取消",AMBER);return true;
                }
            }
            if(drag!=null)message("起点 "+drag.start()+"  /  时长 "+drag.duration()+"  /  指针 "+f+" 帧  ·  松开确认，Esc 取消",AMBER);
        }catch(IllegalArgumentException ex){message(ex.getMessage(),WARN);}return true;
    }
    @Override public boolean mouseReleased(MouseButtonEvent e){
        if(isDragging())return super.mouseReleased(e);
        if(canvas.busy()){
            if(e.button()!=MOUSE_BUTTON_LEFT)return true;
            try{patch(canvas.release(layout==null?"":layout.hit(e.x(),e.y()),(int)e.x(),(int)e.y()));}
            catch(IllegalArgumentException ex){message(ex.getMessage(),WARN);}
            catch(Exception ex){error(ex);}layout=null;return true;
        }
        if(dragStrip!=null){
            var next=drag;boolean key=dragMode.equals("key")||dragMode.equals("curveKey");int f=dragStrip.frame(e.x(),snap);clearDrag();
            try{if(next!=null&&!next.equals(session.track())){replace(next);if(key)seek(Math.clamp(f,next.start(),next.end()-1));}}
            catch(Exception ex){error(ex);}layout=null;
        }return true;
    }
    @Override public boolean mouseScrolled(double x,double y,double dx,double dy){
        if(dialog==Dialog.NONE&&!hidden&&dy!=0&&dragStrip==null){
            if(board)canvas.zoom(x,y,dy);
            else if(timeline)select(Math.clamp(session.index()+(dy>0?-1:1),0,session.project().tracks().size()-1));else act(dy>0?"up":"down");
        }return true;
    }
    @Override public boolean keyPressed(KeyEvent e){
        int k=e.key();if(k==KEY_ESCAPE){onClose();return true;}
        if(dragStrip!=null||canvas.busy())return true;
        if(dialog==Dialog.EDIT||dialog==Dialog.INPUT){
            if(k==KEY_RETURN||k==KEY_NUMPADENTER)act(dialog==Dialog.INPUT?"enter":"apply");
            else inputKey(e);
        }else if(dialog==Dialog.NONE){
            if((e.modifiers()&MOD_CONTROL)!=0){if(k==KEY_Z)act("undo");if(k==KEY_Y)act("redo");if(k==KEY_S)act("save");if(k==KEY_D)act("duplicate");}
            else if(k==KEY_N&&!hidden)act(board?"backStrip":"board");
            else if(k==KEY_SPACE)act("pause");else if(k==KEY_TAB)act("view");
            else if(k==KEY_LEFT||k==KEY_RIGHT||k==KEY_HOME||k==KEY_END){
                try{seek(k==KEY_HOME?0:k==KEY_END?session.project().length()-1:frame()+(k==KEY_LEFT?-1:1));}catch(Exception ex){error(ex);}
            }else if(k==KEY_K)act("key");
        }
        return true;
    }
}
