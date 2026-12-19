# FaceGuard 交接说明（给组员）

> 最后更新：2026-12-03。当前版本 1.0，真机验证过（荣耀 ANN-AN00 / Android 15）。
> 这份文档的目标：拿到代码的同学不用问人，就能编译、装机、改代码、跑数据。

## 0. 这个项目是什么

安卓端侧人脸实验台：CameraX 采集画面 → 通过 Binder 发到独立进程 `:engine` →
在手机上用 ONNX Runtime 跑三个模型（SCRFD 检测 / EdgeFace 识别 / MiniFASNet 活体）→
结果回传 UI 进程画框。整套东西做了双进程/单进程、流水/串行、FP32/INT8、
不同线程池和队列容量的对照实验，带 CSV 埋点和 Perfetto 打点。

不是"调云端 API"的 demo：**所有推理都在手机本地**，没有网络请求。

## 1. 环境准备

| 项 | 要求 |
|---|---|
| Android Studio | Ladybug (2024.2) 及以上，或纯命令行 + JDK 17/21 |
| SDK | compileSdk 35、Build-Tools 35（minSdk 29 = Android 10） |
| 设备 | **必须真机**（要相机；模拟器没有性能和活体） |
| 首次构建 | 需要联网（Gradle 8.9、onnxruntime-android 1.20.0、camera 1.4.1） |

`local.properties` 不要提交，Android Studio 打开工程时会自动生成。命令行构建前自己写一份：

```properties
sdk.dir=C:/Users/你的用户名/AppData/Local/Android/Sdk
```

Gradle wrapper 的 `distributionUrl` 指向华为镜像（`mirrors.huaweicloud.com`）。
如果你们网络打不开，改成 `https\://services.gradle.org/distributions/gradle-8.9-bin.zip`。

## 2. 编译与运行

```bash
# 调试包
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n com.faceguard.app/.MainActivity

# 发布包（已配置用 debug keystore 签名，演示用）
./gradlew assembleRelease
# 产物 app/build/outputs/apk/release/app-release.apk
```

无线调试（手机和电脑同一 WiFi）：

```bash
adb mdns services            # 找 _adb-tls-connect 的 端口
adb connect 手机IP:端口
adb devices                  # 确认状态 device
```

## 3. 界面怎么用

- **顶部**：盾牌标题；右上三个图标 = 切换前后镜头 / 人脸库 / 调试面板
- **状态胶囊**：左边「双进程 · engine PID」，右边「FPS · 端到端延迟」
- **底部卡片**：延迟 / 帧率 / 队列；下面一行细字 = 在途·许可·丢弃率·IPC 次数·CPU 时间
- **底部四个 chip**：线程数 / 队列容量 / 模型精度 / 采集模式，点开就是调试面板，选完点「应用参数」立即重建会话
- **长按预览**：注册人脸（先勾知情同意，同一个人对着镜头 2~3 次，库内自动取平均）
- **人脸库页**：列表 + 逐个删除；模板只存本机 SharedPreferences（v2 格式）

## 4. 代码地图

```
ipc/     AIDL 契约：IFaceEngine（submit帧/start/stop/stats）、IFaceCallback（结果/统计/引擎退出）
         FaceResult.kt / FaceBox.kt 是可空字段的数据类（Parcelable，手写）
engine/  独立进程 :engine
  EngineCore.kt    核心调度：Semaphore permits 准入、有界队列、固定线程池 fg-infer-N、
                   统计（inflight/queued/dropped/permitWait）、Trace 段 fg_frame/fg_pre/fg_det/fg_post
  EngineService.kt Service 薄壳（onBind 返回 EngineCore，进程名 :engine）
  Models.kt        Detector(SCRFD) / Recognizer(EdgeFace) / Liveness(MiniFASNet) + 五点对齐
  ImageOps.kt      YUV→ARGB、旋转、letterbox、warpAligned（五点仿射逆变换）、活体裁剪
  assets/models    6 个 onnx：scrfd_500m_kps_{fp32,int8}、edgeface_xxs_{fp32,int8}、minifasnetv2_{fp32,int8}
app/     UI 进程
  MainActivity.kt  CameraX 绑定、双/单进程、流水/串行、CSV 埋点、调试面板、人脸注册、统计展示
  EngineApi.kt     Binder 封装：bind/重连、IpcStats（调用次数/耗时/最近错误）
  Gallery.kt       人脸模板存储（名字→512维平均向量），版本号 v2
  GalleryActivity.kt 人脸库独立页
  FaceOverlayView.kt 叠框：四角括号 + 圆角细边 + 胶囊标签（命中绿/陌生人橙/假体红）
  StatusModel.kt   统计聚合（P50/P95、FPS、丢弃率）
```

关键约定：

- 检测网络输入 **640×480**、letterbox 到 640×640；输出按二维 `[N,C]` 解码（C=15：4 框 + 1 分类 + 10 关键点）
- 识别输入 112×112，五点仿射对齐后送 EdgeFace，输出 512 维
- 活体输入 80×80，人脸框外扩 1.5 倍裁剪
- 所有模型都 noCompress 打包（`androidResources { noCompress += "onnx" }`），改这个会导致加载变慢

## 5. 性能现状（基准，供优化对照）

真机 ANN-AN00，640×480，单人画面，每组跑 25–40 秒：

| 组 | 配置 | FPS | 丢弃率 | 端到端 P50 | 检测 P50 | 后处理 P50 |
|---|---|---|---|---|---|---|
| c1_base | 双进程/FP32/2线程/8队列/流水 | 20.9 | 41.6% | 563 ms | 116 ms | 383 ms |
| c2_int8 | 同上但 INT8 | 21.0 | 22.7% | 431 ms | 95 ms | — |
| c3_single | 单进程 | 23.6 | 42.6% | 530 ms | 116 ms | — |
| c4_thr1 | 1 线程 | 19.3 | 63.1% | 1080 ms | 111 ms | — |
| c4_thr4 | 4 线程 | 18.9 | 25.1% | 450 ms | 194 ms | — |
| c5_cap2 | 队列 2 | 20.8 | 45.9% | 148 ms | — | — |
| c5_capinf | 队列无界 | 25.2 | 0% | 5230 ms | — | — |
| c6_serial | 串行采集 | 6.7 | 0% | 139 ms | — | — |

（原始 CSV 在 `data/csv_run1/`，汇总在 `data/out/matrix.md`）

**注意**：各组 faces 均值在 0.59–1.0 之间波动（人脸检测有时漏检），
跨组比较请优先看 det/post 分项和丢弃率，不要只比 e2e。

## 6. 优化方向（按投入产出排序）

1. **检测是最大头**（FP32 中位 116 ms）：试 NNAPI/QNN EP、XNNPACK 多线程；
   或降到 320×320 输入（SCRFD-500M 原生支持），精度损失需评估
2. **后处理 ~100 ms**：`ImageOps` 每帧新建 Bitmap/float 数组，改成复用 buffer；
   YUV→ARGB 换 GPU（RenderEffect/OpenGL）或让 CameraX 直接出 RGBA
3. **识别不必每帧**：改成「检测每帧 + 识别每 3 帧 + 简单跟踪」，可省 30–50 ms
4. **活体每 2–3 帧一次**，裁剪固定在检测框上
5. **队列/线程调参**：实测 4 线程反而更抖（CPU 大核调度），2 线程 8 队列是比较稳的点
6. **端到端链路**：`ImageAnalysis` 用 `STRATEGY_KEEP_ONLY_LATEST` 之外，再确认 ImageProxy
   的 close 时机（现在在 submit 之后立刻 close，复制发生在 submit 内部）

## 7. 已知问题 / 坑

- **人脸库版本**：`Gallery.kt` 里 `ver=2`。如果动了 `warpAligned` 或对齐参数，必须把 ver 升到 3，
  否则旧模板（按旧对齐算的）会导致"所有人都是同一个人"的误判（踩过一次，commit 01d507f）
- **识别阈值**默认 0.45，侧脸/低头时分数掉到 0.3 左右；注册时尽量正脸
- **注册只取画面里最大的脸**：多人同框会注册错人，演示时注意
- **单进程模式**（`mode=single`）是进程内直接调 EngineCore，用于对照，不要删
- **无线 adb 端口每次重启都变**，脚本里不要写死
- **屏幕常亮**：长时间跑矩阵时设置里关掉省电，否则息屏会 INSTALL_FAILED_ABORTED / 掉帧
- CSV 写在 `Android/data/com.faceguard.app/files/csv/run_<config>_<时间>.csv`

## 8. lab/ 脚本

| 脚本 | 用途 | 依赖 |
|---|---|---|
| `lab/verify_all.py` | 模型侧 31 项自检（形状/量化一致性/APK 检查） | onnx, onnxruntime, numpy, opencv-python |
| `lab/convert_models.py` | PyTorch→ONNX 导出 | torch, onnx |
| `lab/quantize_int8.py` / `tune_edgeface_int8.py` | 静态量化与校准 | onnxruntime |
| `lab/run_matrix.py` | adb 自动跑 8 组配置并拉 CSV | 纯标准库 + adb |
| `lab/analyze_csv.py` | CSV 汇总成表 | 纯标准库 |
| `lab/bench.py` / `eval_*.py` | 桌面侧模型延迟/精度评估 | numpy/onnxruntime |

脚本里默认路径写的是 `D:/dev/work`，换机器先改开头的 `ROOT/WORK` 常量。

## 9. 协作约定

- commit message：`feat|fix|perf|docs|test: 中文描述`，一次一件事
- 改完跑 `./gradlew assembleDebug` + 真机冒烟（打开 → 出框 → 点开面板 → 应用参数）
- 动对齐/模型输入尺寸，先跑 `lab/` 里的自检，再跑一次识别对比（同人 >0.9、不同人 <0.3）
- 分支：直接在 `main` 上小步提交，大改开 `feat/xxx`

## 10. 交付物位置

- 源码：本仓库
- 可安装包：`dist/FaceGuard-1.0.apk`（40 MB，release，签名用的是 `~/.android/debug.keystore`）
- 数据：`data/csv_run1/`（原始）、`data/out/`（汇总）
- 实验报告/PPT：在组内共享盘（这份代码包不含）