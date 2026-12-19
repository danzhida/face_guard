# FaceGuard — Android 端侧人脸检测/识别/活体 实验台

综合实验工程：三模型（SCRFD-500M-KPS 检测、EdgeFace-XXS 识别、MiniFASNetV2 活体）在手机上
按双进程 Binder + 有界队列 + 信号量调度运行，并支持六组系统级对照实验与 Perfetto 取证。

> **接手开发请先读 [`docs/HANDOFF.md`](docs/HANDOFF.md)**（环境、构建、代码地图、性能基线、优化方向、踩坑）。

> 说明：原 `G:\dev` 工程在某次磁盘操作后丢失，本目录是按原设计重建的版本，
> 模型侧数据（体积/延迟/精度/不同量化方案）来自 `D:\dev\work\out\` 的复现实验。

## 一、目录结构

```
faceguard/
├── ipc/        AIDL 契约（IFaceEngine、IFaceCallback、FaceResult、FaceBox）
├── engine/     推理引擎库（独立进程 :engine）
│   ├── EngineCore.kt    信号量准入 + 有界队列 + 固定线程池 + 统计
│   ├── EngineService.kt 独立进程里的 Service 薄壳
│   ├── Models.kt        三个 ONNX 模型封装（Detector/Recognizer/Liveness）
│   ├── ImageOps.kt      YUV→ARGB、旋转、letterbox、五点对齐、活体裁剪
│   └── assets/models/   fp32 与 int8 各三份
├── app/        CameraX 采集 + 叠框 + 底部参数面板 + 人脸库页 + CSV 导出
├── lab/        桌面侧脚本：模型导出/量化/自检、矩阵跑批、CSV 汇总
├── data/       六组实验原始 CSV 与汇总结果
└── tools/      analyze_csv.py、run_matrix.sh（旧路径，保留兼容）
```

## 二、构建

```bash
export JAVA_HOME="C:/Program Files/Microsoft/jdk-21.0.11.10-hotspot"
export ANDROID_HOME=D:/dev/android-sdk
export GRADLE_USER_HOME=D:/dev/gradle-home

./gradlew assembleDebug        # 产物 app/build/outputs/apk/debug/app-debug.apk
./gradlew assembleRelease      # 发布包（debug keystore 签名，演示用）
./gradlew installDebug         # 无线调试连上后可直接装
```

- Gradle 8.9（wrapper 的 distributionUrl 指向华为镜像，services.gradle.org 在本机证书校验失败）
- AGP 8.7.3 / Kotlin 2.0.21 / compileSdk 35 / minSdk 29
- 只打 `arm64-v8a`（onnxruntime-android 全 ABI 会让 APK 从 40MB 涨到 95MB）

## 三、运行

主界面：顶部三图标（切镜头 / 人脸库 / 调试面板），两颗状态胶囊（进程/引擎 PID、FPS/延迟），
底部深色卡片（延迟/帧率/队列 + 在途·许可·丢弃率·IPC 细字）和四个参数 chip。
点 chip 或齿轮打开底部面板：进程模式（双/单）、采集策略（流水/串行）、模型精度（INT8/FP32）、
线程池（1/2/4）、队列容量（2/8/无界）、识别阈值滑条，「应用参数」即时重建会话。
长按预览注册人脸；顶栏人形图标进入人脸库管理页。

自动化跑批（脚本控制配置、自动停止并落 CSV）：

```bash
SECS=60 tools/run_matrix.sh            # 跑全部 10 个配置
SECS=30 tools/run_matrix.sh c1_base    # 只跑一组
```

单组也可手打：

```bash
adb shell am start -n com.faceguard.app/.MainActivity \
  --es config c1_base --ei seconds 65 --ei threads 2 --ei queue 8 \
  --ez int8 false --es mode dual --es capture pipeline
```

## 四、时间戳与 CSV

每帧四个时间点（`SystemClock.elapsedRealtime()`，毫秒）：

| 字段 | 含义 |
|---|---|
| captureMs | CameraX 回调拿到帧 |
| enqueueMs | 交给引擎（Binder 调用前） |
| startMs | 引擎 worker 开始处理 |
| endMs | 引擎处理结束 |

`detMs` 检测耗时、`postMs` 识别+活体、`e2e = endMs - captureMs`、`queue = startMs - enqueueMs`。
被信号量拒绝的帧 `faces=-1, detMs=-1`，只计入丢帧率。

CSV 落在 `Android/data/com.faceguard.app/files/csv/run_<组名>_<yyyymmdd_hhmmss>.csv`，
`tools/analyze_csv.py` 按组名合并统计 P50/P95 与丢帧率。

## 五、六组对照

| 组 | 变量 | 固定 |
|---|---|---|
| C1 基线 | FP32、双进程、2 线程、队列 8、流水 | 其余不变 |
| C2 量化 | FP32 vs INT8 | 同上 |
| C3 进程 | 单进程 vs 双进程 | INT8、2 线程、队列 8 |
| C4 线程 | 1 / 2 / 4 线程 | INT8、双进程、队列 8 |
| C5 背压 | 队列 2 / 8 / 无界 | INT8、2 线程、流水 |
| C6 采集 | 流水（丢旧帧）vs 串行（阻塞） | INT8、2 线程、队列 8 |

每组只改一个变量，其余保持一致；每组建议 ≥60 秒、≥1000 帧。

## 六、Perfetto

App 内置 `Trace.beginSection`：`fg_copy_yuv`、`fg_binder_analyze`、`fg_detect`、`fg_recognize`、`fg_liveness`。

```bash
adb shell perfetto -o /data/misc/perfetto-traces/trace.pftrace -t 15s \
  -a com.faceguard.app sched freq idle am wm gfx view binder_driver
adb pull /data/misc/perfetto-traces/trace.pftrace
```

## 七、已知限制与踩坑

- 荣耀 MagicOS 安装 APK 需要解锁后在弹窗点“允许”，`adb install` 会被 `INSTALL_FAILED_ABORTED` 拒绝。
- 屏幕熄灭时相机出黑帧、且大核降频，锁屏下检测约 900ms、解锁 40ms，测数据必须保持屏幕常亮。
- SCRFD 的 ONNX 输出是二维 `[N,C]`（不是三维 `[1,N,C]`），解码必须按最后一维分类，否则静默丢光候选。
- MiniFASNet 输入是 0..255 的 BGR，不能除 255；EdgeFace 输入是 RGB 且 `(x-127.5)/127.5`。
- ORT 会话固定 1 线程，并行度只由引擎线程池决定，否则 C4 变量不干净。