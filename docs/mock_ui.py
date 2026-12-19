"""生成 FaceGuard 界面效果图（不依赖设备，纯离线渲染）。

三张图：
  mock1_main.png   主界面：相机预览 + 识别框 + 底部指标卡 + 工具条
  mock2_sheet.png  调试面板 BottomSheet
  mock3_icon.png   应用图标三种遮罩形状 + 安全区示意
"""

import math
import os
from PIL import Image, ImageDraw, ImageFilter, ImageFont

OUT = r"D:\dev\faceguard\docs\mock"
os.makedirs(OUT, exist_ok=True)

# 与 res/values/colors.xml 同一套色板
BG = (11, 15, 20)
SURF = (19, 26, 34)
SURF2 = (28, 37, 48)
ACC = (53, 208, 186)
TEXT = (233, 238, 244)
DIM = (147, 162, 180)
OK = (61, 220, 132)
WARN = (255, 176, 32)
ERR = (255, 90, 95)
OUTLINE = (42, 53, 67)

FONT_B = r"C:\Windows\Fonts\msyhbd.ttc"
FONT_R = r"C:\Windows\Fonts\msyh.ttc"


def font(size, bold=False):
    return ImageFont.truetype(FONT_B if bold else FONT_R, size)


def text(d, x, y, s, size=30, color=TEXT, bold=False, anchor="la"):
    d.text((x, y), s, font=font(size, bold), fill=color, anchor=anchor)


def chip(d, box, label, size=28, selected=False, color=ACC):
    r = (box[3] - box[1]) // 2
    fill = color if selected else (255, 255, 255, 18)
    d.rounded_rectangle(box, radius=r, fill=fill, outline=None if selected else OUTLINE, width=2)
    text(d, (box[0] + box[2]) // 2, (box[1] + box[3]) // 2, label, size,
         BG if selected else TEXT, True, "mm")


def camera_scene(w, h):
    """合成一张“夜间相机预览”底图：暗背景 + 头发光晕 + 人物剪影。"""
    img = Image.new("RGB", (w, h), (8, 11, 15))
    d = ImageDraw.Draw(img)
    for y in range(h):
        k = y / h
        c = (int(14 + 10 * (1 - k)), int(19 + 12 * (1 - k)), int(26 + 14 * (1 - k)))
        d.line([(0, y), (w, y)], fill=c)

    glow = Image.new("RGB", (w, h), (0, 0, 0))
    gd = ImageDraw.Draw(glow)
    gd.ellipse([w * 0.18, h * 0.10, w * 0.82, h * 0.62], fill=(38, 52, 66))
    glow = glow.filter(ImageFilter.GaussianBlur(90))
    img = Image.blend(img, Image.blend(img, glow, 0.55), 0.8)

    sil = Image.new("RGBA", (w, h), (0, 0, 0, 0))
    sd = ImageDraw.Draw(sil)
    cx, cy = w // 2, int(h * 0.34)
    sd.ellipse([cx - 150, cy - 190, cx + 150, cy + 130], fill=(24, 33, 44, 255))
    sd.ellipse([cx - 250, cy + 190, cx + 250, cy + 720], fill=(22, 30, 41, 255))
    sil = sil.filter(ImageFilter.GaussianBlur(26))
    img = Image.alpha_composite(img.convert("RGBA"), sil).convert("RGB")

    d = ImageDraw.Draw(img)
    d.rectangle([0, 0, w, 210], fill=(0, 0, 0))
    grad = Image.new("RGBA", (w, 210))
    gd = ImageDraw.Draw(grad)
    for y in range(210):
        a = int(215 * (1 - y / 210) ** 1.3)
        gd.line([(0, y), (w, y)], fill=(0, 0, 0, a))
    img.paste(Image.alpha_composite(img.crop((0, 0, w, 210)).convert("RGBA"), grad).convert("RGB"), (0, 0))
    return img


def icon_camera(d, cx, cy, s=30, color=TEXT):
    w = 3
    d.rounded_rectangle([cx - s, cy - s * 0.66, cx + s, cy + s * 0.72], radius=s * 0.28, outline=color, width=w)
    d.ellipse([cx - s * 0.42, cy - s * 0.18, cx + s * 0.42, cy + s * 0.66], outline=color, width=w)
    d.rounded_rectangle([cx - s * 0.34, cy - s * 0.86, cx + s * 0.10, cy - s * 0.6], radius=s * 0.12, outline=color, width=w)


def icon_people(d, cx, cy, s=26, color=TEXT):
    w = 3
    d.ellipse([cx - s * 0.62, cy - s * 0.92, cx - s * 0.06, cy - s * 0.36], outline=color, width=w)
    d.arc([cx - s * 0.80, cy - s * 0.44, cx + s * 0.08, cy + s * 0.62], 200, 340, fill=color, width=w)
    d.ellipse([cx + s * 0.10, cy - s * 0.78, cx + s * 0.62, cy - s * 0.26], outline=color, width=w)
    d.arc([cx + s * 0.04, cy - s * 0.30, cx + s * 0.92, cy + s * 0.66], 200, 340, fill=color, width=w)


def icon_gear(d, cx, cy, s=26, color=TEXT):
    w = 3
    d.ellipse([cx - s * 0.42, cy - s * 0.42, cx + s * 0.42, cy + s * 0.42], outline=color, width=w)
    for i in range(8):
        a = math.radians(i * 45)
        d.line([(cx + math.cos(a) * s * 0.62, cy + math.sin(a) * s * 0.62),
                (cx + math.cos(a) * s * 0.95, cy + math.sin(a) * s * 0.95)], fill=color, width=w)


def shield(d, cx, cy, w, h, color=ACC, fill=None, lw=6):
    pts = [
        (cx, cy - h / 2),
        (cx + w / 2, cy - h / 2 + h * 0.16),
        (cx + w / 2, cy + h * 0.06),
        (cx + w * 0.30, cy + h * 0.36),
        (cx, cy + h / 2),
        (cx - w * 0.30, cy + h * 0.36),
        (cx - w / 2, cy + h * 0.06),
        (cx - w / 2, cy - h / 2 + h * 0.16),
    ]
    if fill:
        d.polygon(pts, fill=fill)
    d.line(pts + [pts[0]], fill=color, width=lw, joint="curve")


def face_mark(d, cx, cy, s, color=TEXT, lw=5):
    d.ellipse([cx - s * 0.44, cy - s * 0.62, cx + s * 0.44, cy + s * 0.26], outline=color, width=lw)
    d.arc([cx - s * 0.78, cy - s * 0.10, cx + s * 0.78, cy + s * 1.10], 200, 340, fill=color, width=lw)


def mock_main():
    w, h = 1080, 2400
    img = camera_scene(w, h)
    d = ImageDraw.Draw(img, "RGBA")

    # 顶栏
    shield(d, 92, 108, 62, 74, ACC, fill=None, lw=6)
    text(d, 148, 86, "FaceGuard", 46, TEXT, True)
    text(d, 150, 142, "端侧人脸识别 · 双进程推理", 26, DIM, False)
    icon_camera(d, 830, 118, 30)
    icon_people(d, 910, 118, 26)
    icon_gear(d, 990, 118, 26)

    # 状态胶囊
    chip(d, (48, 232, 470, 300), "● 双进程 · engine 20340", 26, False, ACC)
    chip(d, (500, 232, 900, 300), "24 FPS · 148 ms", 26, False)

    # 识别框
    bx0, by0, bx1, by1 = 355, 700, 725, 1180
    d.rounded_rectangle([bx0, by0, bx1, by1], radius=26, outline=OK, width=6)
    for (px, py, dx, dy) in [(bx0, by0, 1, 1), (bx1, by0, -1, 1), (bx0, by1, 1, -1), (bx1, by1, -1, -1)]:
        d.line([(px, py), (px + dx * 46, py)], fill=OK, width=10)
        d.line([(px, py), (px, py + dy * 46)], fill=OK, width=10)
    d.rounded_rectangle([bx0, by0 - 62, bx0 + 330, by0 - 4], radius=29, fill=OK)
    text(d, bx0 + 26, by0 - 33, "李兴霖", 30, (6, 32, 28), True, "lm")
    text(d, bx0 + 300, by0 - 33, "0.86", 28, (6, 32, 28), False, "rm")

    # 小人脸（未识别）
    d.rounded_rectangle([760, 1290, 940, 1470], radius=20, outline=WARN, width=5)
    d.rounded_rectangle([760, 1232, 940, 1284], radius=24, fill=WARN)
    text(d, 850, 1258, "陌生人", 24, (40, 26, 0), True, "mm")

    # 底部指标卡
    d.rounded_rectangle([40, 1620, 1040, 1980], radius=34, fill=SURF + (238,), outline=OUTLINE, width=2)
    text(d, 76, 1652, "当前会话", 26, DIM)
    text(d, 964, 1652, "P50 148 · P95 186", 26, DIM, False, "ra")
    cols = [("延迟", "148", "ms", 76), ("帧率", "18.9", "fps", 400), ("队列", "7/8", "", 700)]
    for name, val, unit, x in cols:
        text(d, x, 1704, name, 28, DIM)
        text(d, x, 1748, val, 78, TEXT, True)
        if unit:
            text(d, x + 6 + int(font(78, True).getlength(val)), 1798, unit, 30, DIM)
    d.line([(72, 1862), (1008, 1862)], fill=OUTLINE, width=2)
    text(d, 76, 1892, "在途 3 · 许可 5 · 丢弃 4.2% · 处理 P50 143 ms", 26, DIM)

    # 底部工具条
    tools = [("线程 2", 48, 280), ("队列 8", 300, 532), ("精度 FP32", 552, 812), ("采集 流水", 832, 1032)]
    for label, x0, x1 in tools:
        chip(d, (x0, 2040, x1, 2112), label, 26, False)
    text(d, 540, 2170, "工具箱：点按可打开调试面板", 24, DIM, False, "ma")
    return img


def mock_sheet():
    w, h = 1080, 2400
    base = camera_scene(w, h).filter(ImageFilter.GaussianBlur(6))
    dark = Image.new("RGBA", (w, h), (0, 0, 0, 120))
    img = Image.alpha_composite(base.convert("RGBA"), dark)
    d = ImageDraw.Draw(img, "RGBA")

    top = 1000
    d.rounded_rectangle([0, top, w, h], radius=44, fill=SURF + (252,))
    d.rounded_rectangle([w // 2 - 60, top + 22, w // 2 + 60, top + 34], radius=6, fill=OUTLINE)
    text(d, 56, top + 66, "调试面板", 44, TEXT, True)
    text(d, 56, top + 128, "参数改动立即生效，推理进程会重建线程池", 25, DIM)
    d.line([(0, top + 186), (w, top + 186)], fill=OUTLINE, width=2)

    rows = [
        ("推理线程数", ["1", "2", "4"], 1),
        ("队列容量", ["2", "8", "无界"], 1),
        ("模型精度", ["FP32", "INT8"], 0),
        ("进程模式", ["单进程", "双进程"], 1),
        ("采集模式", ["流水", "串行"], 0),
    ]
    y = top + 220
    for name, opts, sel in rows:
        text(d, 56, y, name, 30, DIM)
        x = 380
        for i, o in enumerate(opts):
            wbox = 120 if len(o) <= 2 else 168
            chip(d, (x, y - 14, x + wbox, y + 44), o, 26, i == sel)
            x += wbox + 18
        y += 96

    text(d, 56, y + 8, "识别阈值", 30, DIM)
    text(d, 980, y + 6, "0.45", 34, ACC, True, "ra")
    ty = y + 74
    d.rounded_rectangle([56, ty, 1024, ty + 10], radius=5, fill=SURF2)
    tx = 56 + int((1024 - 56) * 0.32)
    d.rounded_rectangle([56, ty, tx, ty + 10], radius=5, fill=ACC)
    d.ellipse([tx - 22, ty - 17, tx + 22, ty + 27], fill=ACC)
    y = ty + 70

    d.rounded_rectangle([56, y, 524, y + 92], radius=46, fill=ACC)
    text(d, 290, y + 46, "应用参数", 32, (6, 32, 28), True, "mm")
    d.rounded_rectangle([556, y, 1024, y + 92], radius=46, outline=OUTLINE, width=3)
    text(d, 790, y + 46, "关闭", 32, TEXT, True, "mm")
    return img.convert("RGB")


def mock_icon():
    w, h = 1400, 780
    img = Image.new("RGB", (w, h), (16, 21, 28))
    d = ImageDraw.Draw(img, "RGBA")
    text(d, 40, 30, "FaceGuard 应用图标 · Adaptive Icon（108dp 画布 / 72dp 安全区）", 34, TEXT, True)

    centers = [(260, 400, "circle"), (700, 400, "squircle"), (1140, 400, "rounded")]
    size = 300
    for cx, cy, kind in centers:
        layer = Image.new("RGBA", (size, size), (0, 0, 0, 0))
        ld = ImageDraw.Draw(layer)
        ld.rounded_rectangle([0, 0, size, size], radius=0, fill=(18, 40, 44, 255))
        for i in range(size):
            k = i / size
            ld.line([(0, i), (size, i)], fill=(int(14 + 26 * (1 - k)), int(34 + 34 * (1 - k)), int(40 + 30 * (1 - k)), 255))
        shield(ld, size // 2, size // 2 - 6, 190, 220, ACC, fill=(10, 26, 30, 255), lw=10)
        face_mark(ld, size // 2, size // 2 - 10, 96, TEXT, 9)

        mask = Image.new("L", (size, size), 0)
        md = ImageDraw.Draw(mask)
        if kind == "circle":
            md.ellipse([0, 0, size, size], fill=255)
        elif kind == "squircle":
            md.rounded_rectangle([0, 0, size, size], radius=int(size * 0.30), fill=255)
        else:
            md.rounded_rectangle([0, 0, size, size], radius=int(size * 0.13), fill=255)
        out = Image.new("RGBA", (size, size), (0, 0, 0, 0))
        out.paste(layer, (0, 0), mask)
        img.paste(out, (cx - size // 2, cy - size // 2), out)

    # 安全区示意
    cx, cy = 260, 640
    d.rounded_rectangle([cx - 108, cy - 108, cx + 108, cy + 108], radius=26, outline=DIM, width=2)
    text(d, cx, cy + 130, "72dp 安全区（内容不得越界）", 22, DIM, False, "mm")

    text(d, 470, 560, "图形语言：盾牌＝安全边界，人脸轮廓＝识别对象，", 26, DIM)
    text(d, 470, 604, "青色 #35D0BA 与界面主色一致；adaptive icon 需分", 26, DIM)
    text(d, 470, 648, "前景/背景两层，系统遮罩由桌面决定。", 26, DIM)
    return img


if __name__ == "__main__":
    mock_main().save(os.path.join(OUT, "mock1_main.png"))
    mock_sheet().save(os.path.join(OUT, "mock2_sheet.png"))
    mock_icon().save(os.path.join(OUT, "mock3_icon.png"))
    for n in ("mock1_main.png", "mock2_sheet.png", "mock3_icon.png"):
        p = os.path.join(OUT, n)
        print(n, os.path.getsize(p))