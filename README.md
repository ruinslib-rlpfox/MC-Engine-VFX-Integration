# 棱光 PrismWeave

Minecraft Java 版 26.3 的非官方客户端模组。可以在游戏中编排多轨粒子特效、连接材质节点、预览模型与动画。附带的转换脚本支持部分 Unity 和虚幻引擎数据，不包含编辑器，也不能运行任意引擎工程。

## 第一次使用

1. 在 Minecraft 26.3 客户端安装 NeoForge（加载模组用的底座）。本版构建使用 `26.3.0.51-beta` 和 Java 25。
2. 把模组 **JAR** 放进该实例的 `mods` 文件夹，若有旧版棱光请先移出。源码 ZIP 和工具包不要放进 `mods`。
3. 进入世界按 **J**，或输入 `/prismfx`。打开「独立特效 → 特效工作台」，先保存现有工程，再选「工程 → 动态素材」中的弦月剑光或潮汐玻璃。按 **N** 切换节点与时间轴，按 **Tab** 隐藏界面。

游戏内预览不需要 Python、Unity 或虚幻引擎。想自己转换素材，请从解压后的 `tools` 目录开始：

- [节点连线和动态材质](tools/节点与动态材质.md) · [时间轴和多轨转换](tools/多轨特效与材质转换.md)
- [模型预览](tools/双模型预览.md) · [粒子快照](tools/素材预览.md)

## 从源码构建

将源码包解压到新目录。在包含本说明的目录操作。安装 JDK 25 和支持该版本 JDK 的 Gradle（9.1 或以上，需兼容 ModDevGradle 2.0.148），让 Gradle 能找到 JDK。首次构建需要联网下载依赖。源码包不捆绑 Gradle、游戏、加载器或编辑器。

- 在支持 Gradle 的开发环境中打开本目录，运行 `build` 任务；模组在 `build/libs/`。`check` 任务包含构建脚本列出的 Java 回归检查，默认不需要外部角色模型。
- 如需测试离线助手，使用 Python 3.10 或更新版本，安装 `python -m pip install Pillow PyYAML`。图形窗口还需要 Tk；读取支持的 UE 编辑器玻璃资源需 Node.js 18 或更新版本。

```text
python tests/test_fx_material.py
python tests/test_dynamic_bridge.py
python -m unittest discover -s tests -p test_clipboard.py
python -m unittest discover -s tests -p test_release.py
python tools/package_fx_kit.py dist/PrismWeave-tools.zip
```

前四条命令依次检查材质转换、动态样例、节点文本和发布包。最后一条命令生成可选工具包，输出文件必须不存在。

## 开源与再发布

本次公开版按 [MIT 许可证](LICENSE) 提供。可修改、再发布、商用；复制或分发软件及其实质性部分时保留原版权与许可声明。对外分发请一并保留[第三方说明](THIRD_PARTY_NOTICES.md)。MIT 不是对游戏、编辑器、品牌、自己导入的作品或以往版本的授权。本项目不隶属于 Mojang 或 Microsoft，也未获其官方认可。

1. **核对权利。** 首发前确认 `LICENSE` 中的署名与实际权利人安排一致，并确认每位贡献者愿意将其贡献按 MIT 发布。提交新素材时记录来源、作者、许可及是否允许修改和再分发；不明确的先移出公开范围。模型内嵌的图、字体和转换后的文件也要检查。
2. **核对清单。** [模组工具清单](tools/jar-files.txt) 每行一个相对于 `tools` 的路径，不使用通配符。[源码打包脚本](tools/package_source.py) 另列出构建文件、源码、资源、文档与测试。不递归拷贝目录。二进制样例内容发生变化时先重新核对来源，再更新文件指纹。清单不能替代对代码和文本改动的人工审查。
3. **构建后一起校验。** 在工程根目录运行以下命令，用实际构建出的 JAR 路径替换示例路径。脚本核对模组版本、MIT 标记、许可全文、声明、类文件名和资源，再生成 `dist/PrismWeave-1.0.0-r154-source.zip`。不指定 `--jar` 时只导出源码，不检查模组。

   ```text
   python tools/package_source.py --jar build/libs/github_ue_unrealcra_gith-1.0.0-r154.jar
   ```

4. **首次公开请用空仓库。** 解压源码 ZIP，检查后只上传其中的工程内容（包含 `.gitignore`），不要直接公开原工作目录、旧仓库或历史分支。将同版本模组和源码包作为发布附件；以后每次更新都重复以上检查。源码包只提供本次发布范围内的代码和样例，不含历史构建、私人素材和旧版演示程序。
