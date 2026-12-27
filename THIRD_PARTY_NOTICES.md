# 棱光 PrismWeave｜第三方说明与授权边界

`LICENSE` 的 MIT 授权适用于本次公开发行中贡献者有权授权的代码、着色器、文档、工具、原创样例和测试数据。保留版权和许可声明即可按许可使用、修改、再发布或商用。MIT 不授予第三方商标、品牌、游戏本体、编辑器、他人作品或本地文件的权利。

## 外部依赖（不随本项目重新分发）

下表列出直接使用的主要外部项目，用于说明运行条件，并非替它们重新授权。具体条款以安装版本随附的许可为准。如要另行打包这些依赖，需要单独核对许可和声明义务。

| 用途 | 项目与条款 |
| --- | --- |
| 游戏及加载 | [Minecraft 使用协议](https://www.minecraft.net/eula)、[使用准则](https://www.minecraft.net/usage-guidelines)；[NeoForge](https://github.com/neoforged/NeoForge)（LGPL-2.1 系列）。本项目为非官方模组，与 Mojang 或 Microsoft 不存在官方合作或认可关系。 |
| 构建 | JDK 25（发行商条款）、[Gradle](https://gradle.org/)（Apache-2.0）、[ModDevGradle](https://github.com/neoforged/ModDevGradle)（按插件版本许可）。 |
| 游戏或加载环境提供 | Mojang 的游戏和渲染接口、Brigadier（MIT）、Gson 与 Guava（Apache-2.0）、JOML、SLF4J 和 Mixin（MIT）；不从游戏提取类或资源随包发布。 |
| 可选转换 | Python（PSF）、Tk、Pillow（HPND）、PyYAML（MIT）、Node.js（包含 MIT 等许可的组件）。离屏验证可选 ModernGL、glcontext 和系统图形库，字体由测试者提供。 |
| 可选编辑器 | [Unity 条款](https://unity.com/legal)与 [Unreal Engine 条款](https://www.unrealengine.com/eula/unreal)；Unity 导出脚本还会调用 Newtonsoft.Json（MIT）。仅提供对接脚本，不提供引擎、编辑器、SDK、资产库或它们的再分发权。 |

## 包内样例从哪里来

- `tools/make_showcase.py` 直接构造弦月剑光和潮汐玻璃，`tools/make_relay.py` 组合项目内的校准节点与发射器。使用引擎格式名是为了标识输入格式，不表示示例来自引擎商店。
- `tools/manta.py`、`tools/tideblade.py` 是星潮鳐与潮刃的建模脚本；`tests/glb_samples.py` 从星潮鳐生成两份模型。`tests/make_fixture.py` 仅将随项目提供的 `sea_glass.png` 与内置星潮鳐组合为材质回归样本。测试小包只含资源包说明和同一张图。
- 不收录私有角色模型、用户的引擎资产包、由这些资产生成的贴图或工程、个人导入记录、旧版演示图、历史安装程序或旧版解码器。旧版本不因这次发行自动改用 MIT。
- 本地导入、转换、烘焙、保存、录像或导出不会改变输入作品的权属。公开转换结果前应确认有权再分发，包括贴图、字体、音频及模型内部嵌入的内容。不得把未获授权的素材作为测试数据提交。
