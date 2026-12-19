#!/usr/bin/env bash
# 依次跑 C1–C6 对照组，每组采集 SECS 秒，最后拉回 CSV 并汇总。
#
# 用法:
#   SECS=60 tools/run_matrix.sh                 # 跑全部 6 组
#   SECS=30 tools/run_matrix.sh c1 c2           # 只跑指定组
#
# 前置: adb 已连上（无线调试），APK 已安装（./gradlew installDebug）
set -u

export MSYS_NO_PATHCONV=1
ADB="${ADB:-D:/dev/android-sdk/platform-tools/adb.exe}"
PY="${PY:-D:/dev/ml-venv/Scripts/python.exe}"
PKG=com.faceguard.app
ACT=$PKG/.MainActivity
SECS="${SECS:-60}"
OUT="${OUT:-csv}"

mkdir -p "$OUT"

# 组名 进程 线程 队列 int8 采集
#  进程: dual / single    采集: pipeline / serial
declare -A MODE=( [c1_base]=dual [c2_int8]=dual [c3_proc]=single [c4_thr1]=dual \
                  [c4_thr2]=dual [c4_thr4]=dual [c5_cap2]=dual [c5_cap8]=dual \
                  [c5_inf]=dual [c6_serial]=dual )
declare -A THR=( [c1_base]=2 [c2_int8]=2 [c3_proc]=2 [c4_thr1]=1 [c4_thr2]=2 [c4_thr4]=4 \
                 [c5_cap2]=2 [c5_cap8]=2 [c5_inf]=2 [c6_serial]=2 )
declare -A CAP=( [c1_base]=8 [c2_int8]=8 [c3_proc]=8 [c4_thr1]=8 [c4_thr2]=8 [c4_thr4]=8 \
                 [c5_cap2]=2 [c5_cap8]=8 [c5_inf]=0 [c6_serial]=8 )
declare -A INT8=( [c1_base]=false [c2_int8]=true [c3_proc]=true [c4_thr1]=true [c4_thr2]=true \
                  [c4_thr4]=true [c5_cap2]=true [c5_cap8]=true [c5_inf]=true [c6_serial]=true )
declare -A CAPT=( [c1_base]=pipeline [c2_int8]=pipeline [c3_proc]=pipeline [c4_thr1]=pipeline \
                  [c4_thr2]=pipeline [c4_thr4]=pipeline [c5_cap2]=pipeline [c5_cap8]=pipeline \
                  [c5_inf]=pipeline [c6_serial]=serial )

GROUPS=("$@")
if [ ${#GROUPS[@]} -eq 0 ]; then
  GROUPS=(c1_base c2_int8 c3_proc c4_thr1 c4_thr2 c4_thr4 c5_cap2 c5_cap8 c5_inf c6_serial)
fi

"$ADB" wait-for-device || { echo "设备未连接"; exit 1; }
"$ADB" shell pm grant $PKG android.permission.CAMERA >/dev/null 2>&1
"$ADB" shell svc power stayon true >/dev/null 2>&1

for g in "${GROUPS[@]}"; do
  echo "=== $g (threads=${THR[$g]} queue=${CAP[$g]} int8=${INT8[$g]} mode=${MODE[$g]} capture=${CAPT[$g]})"
  "$ADB" shell am force-stop $PKG
  "$ADB" shell am start -n "$ACT" \
    --es config "$g" \
    --ei seconds $((SECS + 5)) \
    --ei threads "${THR[$g]}" \
    --ei queue "${CAP[$g]}" \
    --ez int8 "${INT8[$g]}" \
    --es mode "${MODE[$g]}" \
    --es capture "${CAPT[$g]}" >/dev/null
  sleep "$((SECS + 8))"
  "$ADB" shell am force-stop $PKG
  sleep 1
done

echo "=== 拉取 CSV"
TMP=$(mktemp -d)
"$ADB" pull /sdcard/Android/data/$PKG/files/csv/. "$TMP" >/dev/null 2>&1
cp "$TMP"/*.csv "$OUT"/ 2>/dev/null
rm -rf "$TMP"
ls -1 "$OUT"/*.csv | tail -20

echo "=== 汇总"
PYTHONIOENCODING=utf-8 "$PY" tools/analyze_csv.py "$OUT" --json out/matrix.json --markdown out/matrix.md