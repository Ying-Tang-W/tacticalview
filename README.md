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
| `/tv blenddepth <on\|off>` | 半透明部分是否写深度。off（默认）：腿/丝带/裙子互不遮挡、云透得出来；on：云不会盖到半透明部分，但半透明会互相挡 |
| `/tv announce <on\|off>` | 每次切换动画时在聊天栏提示（日志里始终会记录） |
| `/tv reset` | 恢复默认（顺序循环、1x、从第 1 段开始） |

自检（无需 MC）：`java -cp /tmp/tv-out tacticalview.core.AnimSkinCheck <wangzhaojun.glb>`
（不带路径只跑合成数据部分；带路径会把蒙皮结果逐顶点对照核心库的参考 Skinner）。

已知限制：蒙皮在 CPU 上做，每帧重建顶点缓冲（本模型 4.2 万顶点，实测约几毫秒）；
之后可改成 `writeToBuffer` 原位更新或 GPU 蒙皮。
