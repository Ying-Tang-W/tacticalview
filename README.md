# TacticalView

Minecraft Java 版（Fabric）纯客户端写实模型渲染框架：服务端零修改，原版实体的碰撞、血量、AI、同步全部保留，
只在客户端渲染层叠加/替换视觉效果。

## 目录

```
tacticalview-core/      核心库
  src/main/java/tacticalview/core/
    math/      Mat4、Quat
    json/      零依赖 JSON 解析
    gltf/      GLB/glTF 2.0 解析（网格、蒙皮、PBR 材质引用、图片、动画）
    anim/      Pose、Animator（采样/混合/世界矩阵/关节矩阵）、Skinner（CPU 蒙皮参考实现）
    lod/       LodSelector（距离 + 滞回）
    socket/    Socket / SocketSet（枪口、手部等挂点）
    retarget/  Mixamo 骨骼映射、HumanoidPose、Retargeter（原版姿态 -> 干员骨骼）
    event/     EventBus 与公开事件
    config/    ModelDefinition（*.model.json）
    validate/  ModelStats（面数统计）、AssetValidator（资产标准检查）、ImageInfo
  src/test/java/tacticalview/core/SelfTest.java
tacticalview-content/   资产包模板（只有目录约定与配置示例）
```

## 运行自测（无需联网、无需任何依赖）

```
cd tacticalview-core
mkdir -p /tmp/tv-out
javac -d /tmp/tv-out $(find src -name '*.java')
java -cp /tmp/tv-out tacticalview.core.SelfTest      # 期望输出：ALL OK (92 checks)
```

或 `gradle selfTest`（需要本机有 Gradle）。

## 阶段路线

| 阶段 | 内容 | 状态 |
|---|---|---|
| 1 | 引擎核心：GLB 解析、骨骼动画、蒙皮、LOD、Socket、重定向、资产校验、配置、事件 | 已完成，自测通过 |
| 2 | Fabric 适配层：模组入口、资源包加载 `.glb`、GPU 上传（VBO/纹理）、PBR + 蒙皮着色器、替换原版实体渲染 | 待做 |
| 3 | 第一人称持枪：手部/武器渲染、位置微调、瞄准/开火/换弹动画状态机 | 待做 |
| 4 | 光照对接：方块光/天空光/雾/阴影；LOD 接入渲染 | 待做 |
| 5 | 特效 Socket 触发、调试面板（偏移/缩放/光照/LOD/动画预览/面数） | 待做 |

## 关于阶段 2 的说明

阶段 2 之后的代码必须针对具体的 Minecraft 版本编译。26.x 的渲染管线较 1.21.5 之前有大改，
所以适配层要在你的开发环境里（IntelliJ + JDK 25 + Fabric Loom）对着真实 API 编写和调试。
核心库与 Minecraft 完全解耦，版本升级时只需要改适配层。

## 骨骼动画角色（wangzhaojun.glb）与调试指令

模型放在 `tacticalview-fabric/src/client/resources/assets/tacticalview/models/wangzhaojun.glb`（已在 .gitignore 里，不会提交）。
进入世界后，模型出现在玩家正前方 3 格，面朝玩家，**按 GLB 里的顺序依次播放全部 7 段动画，播完回到第一段，无限循环**
（Action1 → Come_FS01 … FS05 → Idleshow → Action1 …），片段之间有 0.2 秒交叉淡入淡出。

实现：`core/mesh/SkinnedMesh*`（蒙皮烘焙 + CPU 蒙皮）、`core/anim/AnimationPlayer`（播放列表）、
`core/debug/DebugConsole`（指令解释器，与 MC 无关）、`fabric/debug/TvCommands`（/tv 注册）。

游戏内指令（序号从 1 开始，名称可用后缀如 `idleshow`，Tab 补全指令名）：

| 指令 | 作用 |
|---|---|
| `/tv status` `/tv list` | 当前动画/时间/模式、全部动画与时长 |
| `/tv play <序号\|名称>` `next` `prev` `restart` | 切换动画（之后仍按顺序往下播） |
| `/tv pause` `resume` `seek <秒>` `speed <x>` | 暂停/继续/跳转/变速 |
| `/tv mode <playlist\|loop\|once>` | 顺序循环（默认）/ 只循环当前 / 播一遍后停住 |
| `/tv fade <秒>` | 切换时的淡入淡出，0 = 硬切 |
| `/tv pose <anim\|rest>` | 动画姿态 / 静息姿态 |
| `/tv scale <x>` `yaw <度>` `offset <x y z>` `here` | 缩放、朝向微调、位置偏移、重新放到面前 |
| `/tv light <方块> <天空>` `emissive <x>` | 光照等级 0~15、自发光倍率 |
| `/tv blenddepth <on\|off>` | 半透明是否写深度（默认 on = 不闪但挡后面；off = 能透出后面的腿/云，但会叠层跳变） |
| `/tv announce <on\|off>` | 每次切换动画时在聊天栏提示（日志里始终会记录） |
| `/tv reset` | 恢复默认（顺序循环、1x、从第 1 段开始） |

## 半透明与绘制顺序（这几个坑都踩过）

- **"整份模型完全不透明、飘带像塑料"的根因是贴图 alpha 没读进来**。判定"这个部件透不透"用的是
  `ImageIO.read`，它在游戏里会失败（Knot 类加载器下拿不到 AWT 编解码插件，或者临时文件不可写），
  失败后被吞成 `img == null`，于是每个部件都判成不透 —— 日志里只有一行 `PBR translucent parts: 0`，
  画面看起来却"很干净"。**贴图解码一律用 `NativeImage`**，不要用 `ImageIO`：连 1x1 纯色贴图也别用
  `ImageIO.write`，它同样会抛 `Can't create cache file!`，一抛就整份模型上传失败、模型直接不显示。
- **模型画在半透明地形之前**。原版 `executeClassicTransparency` 内部顺序是
  「实体半透明 → 半透明地形（水/玻璃/冰）→ 云 → 天气 → 世界边界」。模型必须插在**半透明地形之前**：
  玻璃和水是"更近的一层"，靠混合盖在已有画面上；如果模型画在它们之后，玻璃已经写进深度，
  模型里位于玻璃后面的部分会被深度测试整片剔掉——"透过玻璃看不见人"。
- **半透明部件的绘制次序是固定的**（身体 → 衣服 → 飘带，同层按材质下标），**不按距离排序**。
  距离逐帧变，部件先后会在两帧之间整体互换，重叠处的混合结果跟着跳；更麻烦的是距离按**部件包围盒中心**
  算：飘带这种长拖尾中心远在身后，会被当成"远"的先画，可它拖在身前的三角形先写了深度，
  后面画的腿就被整片剔掉——"透过飘带看不见腿"。改成固定层序后，谁在前面交给深度测试（正确），
  谁先参与混合交给层序（稳定），腿就能透出来了。
- **半透明写深度 vs 不写深度**（`/tv blenddepth on|off`，默认 on）：
  - **on**：每个像素只保留最前面那一层，画面最"实"、最干净；代价是被它挡住、并且画在它之后的
    东西透不出来——**云就是"之后"画的**，所以"透过飘带看不见云"。
  - **off**：只做深度测试，后面的东西都能透出来（腿、云），但同一像素会叠多层，裙摆会发灰、发糊。
  - 实测（Idleshow、速度 0.05、无雨、854x480）：帧间抖动像素 on 1897 / off 1492，
    平坦区突变 on 1118 / off 699 —— 在这一版"固定层序 + 按部件混合"的结构下，不写深度反而更稳，
    因为混合结果完全由固定次序决定，不依赖三角形内部顺序。想要"能透"就 off，想要"干净"就 on。
- **飘带末端那两块淡青色三角片是模型自带的**：Greenstreamers 的贴图在网格用到的那条 v 带里
  有一大片恒定 alpha≈0.37 的区域，网格又是粗三角，所以渲染出来就是边缘硬、颜色平的淡青片。
  不透明模式下它们被 `alpha < 0.5` 剔掉看不见，一旦开透明就会露出来。渲染器侧没有可改的，只能改资产。

自检（无需 MC）：`java -cp /tmp/tv-out tacticalview.core.AnimSkinCheck <wangzhaojun.glb>`
（不带路径只跑合成数据部分；带路径会把蒙皮结果逐顶点对照核心库的参考 Skinner）。

已知限制：蒙皮在 CPU 上做，每帧重建顶点缓冲（本模型 4.2 万顶点，实测约几毫秒）；
之后可改成 `writeToBuffer` 原位更新或 GPU 蒙皮。
