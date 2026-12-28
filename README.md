![PrismWeave · RLPFox](docs/prismweave.svg)

# 棱光 PrismWeave

在 Minecraft 世界里制作粒子特效。把剑光、火花和余光放到不同轨道上，调整它们出现的时间，再隐藏界面，绕着作品看一圈。

**作者：RLPFox** · Minecraft Java 版 **26.3** · **NeoForge** 客户端 · **Java 25** · [MIT 许可](LICENSE)

[查看发布版本](https://github.com/ruinslib-rlpfox/MC-Engine-VFX-Integration/releases) · [安装与试玩](#安装与试玩) · [升级旧版](#升级旧版) · [创作指南](#创作指南) · [反馈问题](https://github.com/ruinslib-rlpfox/MC-Engine-VFX-Integration/issues)

## 安装与试玩

1. 在启动器里选择 Minecraft Java 版 **26.3**，安装对应的 [NeoForge](https://neoforged.net/)（加载模组的底座）。本项目构建使用 `26.3.0.51-beta`。
2. 在发布页展开 **Assets**，下载 `PrismWeave-版本号.jar`，放进该游戏实例的 `mods` 文件夹。只在客户端安装，**不要解压 JAR，也不要把 ZIP 放进 mods**。
3. 进世界后面向空地，按 **Shift + F9** 看「星雨花火」。再按一次关闭。想直接挑选其他预览，按 **V** 打开特效开关。

### 看一遍「弦月剑光」

按 **J** 或输入 `/prismweave` → **独立特效 → 特效工作台**。如果已有工程，先保存，再点 **工程 → 动态素材 → 弦月剑光**。蓝色弧刃每三秒旋转一周。想看另一种材质，试试同一菜单下的「潮汐玻璃」。

在工作台按 **空格** 暂停或继续，按 **N** 切换时间轴和节点，按 **Tab** 隐藏或显示界面。选样例会替换当前预览，可以按 **Ctrl + Z** 撤销。

| 在世界里想做什么 | 默认快捷键或命令 |
| --- | --- |
| 看潮汐剑、剑阵或星潮鳐的游动动画 | `F6` 或 `Shift + F6` |
| 播放粒子快照或实时喷泉 | `F9` 或 `F10` |
| 并排查看两份模型和它们的动画 | `/prismweave model` |
| 切换世界光影，不改变素材播放 | `F8` |
| 查看模型与粒子统计、调整粒子性能 | `F7` 查看，`K` 调整 |
| 停止粒子预览，保留独立模型 | `Shift + K` |

## 升级旧版

从 **r158 或更早版本** 升级到 **r159** 时，先退出游戏、备份 `config`，把旧版棱光 JAR 移出 `mods`。新版的模组 ID（游戏识别模组用的名字）是 `prismweave`。新旧版的 ID 不同，**不能靠游戏自动去重**。

- **工程和设置**：`config/prismweave/` 下的模型库、时间轴和组合包不用搬。若没有新配置，棱光会读取旧的 `config/prism-fx.properties`。改动并保存设置后写入 `config/prismweave.properties`，保留旧文件。
- **命令和按键**：原来的 `/prismfx` 仍可用。自定义按键可能恢复默认值，可到「选项 → 控制 → 按键绑定」搜索「棱光」重设。
- **自己做过资源包**：如果覆盖了旧版内置资源，把包内 `assets/github_ue_unrealcra_gith/` 改为 `assets/prismweave/`，并把相关 JSON 里的 `github_ue_unrealcra_gith:` 改为 `prismweave:`。仅使用内置样例时无需操作。旧工具生成的独立贴图包与对应工程应配套使用。
- **开发扩展**：Java 包名改为 `dev.rlpfox.prismweave`，入口类为 `PrismWeave`。更新引用和模组依赖后重新编译。JAR 内的配套脚本现在位于 `prismweave-import/`。

## 创作指南

| 想做的作品 | 从哪里开始 |
| --- | --- |
| 多段连续特效 | [时间轴与多轨编排](tools/多轨特效与材质转换.md)：设置轨道、关键帧与播放时机 |
| 随时间变化的材质 | [节点与动态材质](tools/节点与动态材质.md)：用连线控制颜色、发光和纹理变化 |
| 双模型动作对照 | [模型预览](tools/双模型预览.md)：导入 GLB，比较动画、挂点与外观 |
| 回放已记录的粒子 | [粒子快照](tools/素材预览.md)：将逐帧数据转换为预览表格 |

**游戏内预览不需要 Python、Unity 或虚幻引擎。** 离线工具只转换文档列出的数据和参数，不包含编辑器，不会在 Minecraft 里运行完整的引擎工程。预览用的剑和模型不会变成背包物品。

## 常见问题

- **按 J 没反应？** 先在世界内输入 `/prismweave`。如果能打开，请检查按键冲突；如果找不到命令，确认启动的是装有棱光的 NeoForge 实例。
- **预览被挡住或看不见？** 离墙远一点，面向空地重开。若仍没有画面，暂时关闭其他光影再试。
- **掉帧或预览停止？** 按 `Shift + K` 停止粒子，再按 `K` 降低粒子负载。连续严重掉帧会触发保护，等待 5 秒再手动开启。
- **要反馈问题？** 请附上游戏、NeoForge 和模组版本、显卡型号、复现步骤及是否启用其他光影。崩溃时附上 `crash-reports/` 中最新的报告或 `logs/latest.log`，上传前遮掉个人信息。

## 从源码构建

安装 JDK 25 和支持它的 Gradle（9.1 或以上，需兼容 ModDevGradle 2.0.148）。在开发环境中打开包含 `build.gradle` 的工程根目录，运行 `build` 任务。首次构建需要联网下载依赖，成品在 `build/libs/`。`check` 包含 Java 回归测试，不需要外部角色模型。

<details>
<summary>检查离线工具与打包发布</summary>

使用 Python 3.10 或更新版本，执行 `python -m pip install Pillow PyYAML`。图形窗口需要 Tk，读取支持的 UE 编辑器玻璃资源需要 Node.js 18 或更新版本。在工程根目录运行：

```text
python tests/test_fx_material.py
python tests/test_dynamic_bridge.py
python -m unittest discover -s tests -p test_clipboard.py
python -m unittest discover -s tests -p test_release.py
```

构建 JAR 后，按同一版本号生成两个不同用途的 ZIP：

```text
python tools/package_source.py --jar
python tools/package_fx_kit.py
```

| 文件 | 用途 |
| --- | --- |
| `build/libs/PrismWeave-版本号.jar` | 玩家安装的客户端模组 |
| `dist/PrismWeave-版本号-source.zip` | 含首页、源码、资源和测试的公开工程 |
| `dist/PrismWeave-版本号-tools.zip` | 可选的离线转换工具与样例，解压后看「先读我」 |

[源码打包脚本](tools/package_source.py) 按清单核对 JAR 名称、版本、署名、许可、类和资源。省略 `--jar` 只导出源码。工具包不会覆盖已有文件。首次公开时，检查解压后的源码包（含 `.gitignore`），只上传确认可公开的内容，不要把整个开发目录、私人素材或历史构建同步到仓库。

</details>

## 许可与归属

棱光 PrismWeave 由 **RLPFox** 开发。本次公开版按 [MIT 许可证](LICENSE) 发布。修改、商用或再分发时请保留版权及许可声明，分发时一并保留[第三方说明](THIRD_PARTY_NOTICES.md)。导入作品、游戏、编辑器、品牌和以往版本不因此获得授权。

发布前请确认贡献者同意授权，核对新增素材的来源和再分发权限，包括模型中嵌入的贴图和字体。变更二进制样例时，先审核内容再更新文件指纹，并复查[模组工具清单](tools/jar-files.txt)。

本项目为非官方 Minecraft 模组，不隶属于 Mojang 或 Microsoft，也未获其官方认可。
