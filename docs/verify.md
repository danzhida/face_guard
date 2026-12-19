# 怎么验证

分三层：模型侧（现在就能跑）、工程侧（不需要手机）、真机侧（需要手机连上）。
前两层我已经跑过，结论在最后。

## 一、模型侧：一条命令，31 项检查

```bash
D:/dev/ml-venv/Scripts/python.exe D:/dev/work/verify_all.py
```

它会做 7 组检查，任何一项不符合就打印 FAIL 并以非 0 退出：

| 组 | 检查内容 | 判据 |
|---|---|---|
| 1 | 六个模型文件存在且大小合理 | >100KB，且与 assets 里的一致 |
| 2 | ONNX 输入/输出形状 | SCRFD 输出必须是二维 `[N,C]`（Kotlin 按此解码） |
| 3 | 检测 fp32 vs int8 | 单人图各 1 框、office1 各 17 框，IoU > 0.8 |
| 4 | 活体 | 真人 > 0.5、假体 < 0.5，int8 与 fp32 差 < 0.15 |
| 5 | 识别嵌入 | fp32 与 int8 余弦 > 0.80 |
| 6 | APK | 存在、含 6 模型、只含 arm64-v8a、dex 有 BUILD_TAG、manifest 声明 `:engine` 服务 |
| 7 | assets 与 variants 字节一致 | 大小逐个相等 |

结果会同时写 `D:\dev\work\out\verify.json`。

手工复核的期望值（同一批模型、同一批样图）：

| 样图 | 检测框 | 活体 real_score | int8 余弦 |
|---|---|---|---|
| image_T1（真人） | 1 | ≈ 1.000 | ≈ 0.915 |
| image_F1（假体） | 1 | ≈ 0.016 | ≈ 0.909 |
| image_F2（假体） | 1 | ≈ 0.000 | ≈ 0.909 |
| office1（17 人） | 17 | — | — |

也可以单独复现某张图：

```bash
cd D:/dev/work && D:/dev/ml-venv/Scripts/python.exe -c "
import cv2, pipeline as p
img = cv2.imread(r'D:/dev/models/samples/image_F1.jpg')
d = p.Detector().detect(img)[0]
print('box', d['bbox'], 'score', round(d['score'],3))
print('real', round(p.Liveness().predict(img, d['bbox'])['real_score'], 3))"
```

期望输出 `real ≈ 0.016`（假体）。把 `image_F1` 换成 `image_T1` 应得到 `≈ 1.0`。

## 二、工程侧：构建与产物

```bash
export JAVA_HOME="C:/Program Files/Microsoft/jdk-21.0.11.10-hotspot"
export ANDROID_HOME=D:/dev/android-sdk
export GRADLE_USER_HOME=D:/dev/gradle-home
cd D:/dev/faceguard && ./gradlew assembleDebug
```

```bash
D:/dev/android-sdk/build-tools/35.0.0/aapt2.exe dump badging \
  app/build/outputs/apk/debug/app-debug.apk | head -5
```

期望：`package: name='com.faceguard.app'`、`minSdkVersion:'29'`、`targetSdkVersion:'35'`、`uses-permission: ...CAMERA`。

```bash
unzip -l app/build/outputs/apk/debug/app-debug.apk | grep -E "onnx|lib/"
```

期望：6 个 `.onnx` + 4 个 `lib/arm64-v8a/*`，总大小约 38–40MB。

## 三、真机侧：三步验收

**第 1 步：装得上、跑得起来**

```bash
adb devices                                  # 应看到 192.168.x.x:port  device
adb install -r -g app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n com.faceguard.app/.MainActivity
```

手机上应出现前摄预览 + 顶部两行下拉 + 底部统计条。把脸对准镜头，应出现绿框 `REAL 1.00`；
用手机里的照片对着镜头，应出现红框 `FAKE 0.xx`。

**第 2 步：数据落得下来**

```bash
adb shell ls /sdcard/Android/data/com.faceguard.app/files/csv/
adb pull /sdcard/Android/data/com.faceguard.app/files/csv/. ./csv/
head -3 csv/run_*_*.csv
```

每行 11 列：`seq,captureMs,enqueueMs,startMs,endMs,detMs,postMs,e2eMs,faces,queue,worker`。

**第 3 步：数字说得通**

```bash
D:/dev/ml-venv/Scripts/python.exe tools/analyze_csv.py csv/
```

判定标准：

| 指标 | 合理范围 | 不达标说明 |
|---|---|---|
| `faces` | 绝大多数帧 ≥ 1 | 永远是 0 → 解码/预处理有问题（先看 statsJson 里的 `cand/keep`） |
| `e2e50` | < 150 ms（INT8 双进程 2 线程） | 明显更大 → 锁屏降频或没走 INT8 |
| `drop%` | < 5%（队列 8） | 队列 2 时应明显更高，否则背压没生效 |
| `worker` | C4 线程 1/2/4 分别只出现 1/2/4 个值 | 出现更多 → ORT 内部线程没锁到 1 |
| `queue` | 队列 2 时 > 0 且伴随丢帧 | 恒为 0 → 信号量/队列没起作用 |

## 四、当前结果

- 模型侧 31 项 **全部 PASS**（脚本输出见 `D:\dev\work\out\verify.json`）
- 工程侧 `assembleDebug` 通过，APK 40,156,429 字节，包名/权限/模型/ABI 均符合预期
- 真机侧 **未验证**：手机没连上（`adb devices` 为空），需要你在手机上开无线调试并给配对码

## 五、常见误判

- 屏幕上出现段首黑块、字间小圆点是 Word/编辑器显示标记，不是报告里的字符（docx 已扫描，`numPr=0`、特殊码位 0）。
- APK 大小不变不代表没重新编译：dex 按页对齐会吸收几 KB 差异，看 `BUILD_TAG` 与 `kotlin-classes` 时间戳更可靠。
- 检测 `detMs` 在锁屏时能到 900ms，解锁后 40ms 左右；测数据必须保持屏幕点亮。