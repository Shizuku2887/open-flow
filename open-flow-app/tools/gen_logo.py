"""从白底 logo 生成 App 图标与内置 logo 资源。

用法（仓库根目录）：
    python tools/gen_logo.py [源图路径]

输出：
  app/src/main/res/drawable-nodpi/logo.png                   内置 logo（透明底，UI 用）
  app/src/main/res/drawable-nodpi/ic_launcher_foreground.png  自适应图标前景（108dp 画布，logo 占 62%）
  app/src/main/res/mipmap-*/ic_launcher.webp                  传统图标（白底方块）
  app/src/main/res/mipmap-*/ic_launcher_round.webp            圆形图标（白圆底）

要点：所有缩放都在「白底不透明图」上做，最后一步才抠白底。
先抠图再缩放在缩小时会把半透明边缘和透明黑混在一起，蓝色会明显发灰变浅。
"""

import os
import sys

from PIL import Image, ImageDraw

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RES = os.path.join(ROOT, "app", "src", "main", "res")
SRC = sys.argv[1] if len(sys.argv) > 1 else os.path.join(ROOT, "docs", "logo", "logo_white.png")

MIPMAPS = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}


def white_to_alpha(im: Image.Image) -> Image.Image:
    """把「白底上的深色图案」还原成透明底：alpha = 255 - min(r,g,b)，颜色反预乘。"""
    rgb = im.convert("RGB")
    w, h = rgb.size
    src = rgb.load()
    out = Image.new("RGBA", (w, h))
    dst = out.load()
    for y in range(h):
        for x in range(w):
            r, g, b = src[x, y]
            m = min(r, g, b)
            a = 255 - m
            if a <= 2:
                dst[x, y] = (0, 0, 0, 0)
                continue
            k = 255.0 / a
            dst[x, y] = (
                int(max(0, min(255, round((r - m) * k)))),
                int(max(0, min(255, round((g - m) * k)))),
                int(max(0, min(255, round((b - m) * k)))),
                a,
            )
    return out


def content_box(im: Image.Image) -> tuple:
    """在缩小图上找图案外接框（快），再换算回原图坐标。"""
    probe = im.convert("RGB").resize((256, 256), Image.BILINEAR)
    mask = probe.point(lambda v: 255 if v < 244 else 0).convert("L")
    box = mask.getbbox() or (0, 0, 256, 256)
    sx = im.width / 256.0
    sy = im.height / 256.0
    return (
        max(0, int(box[0] * sx)),
        max(0, int(box[1] * sy)),
        min(im.width, int(box[2] * sx)),
        min(im.height, int(box[3] * sy)),
    )


def square_crop(im: Image.Image, box: tuple, pad_ratio: float) -> Image.Image:
    """按外接框裁成正方形（留白 pad）。

    注意：图案贴边时正方形会超出原图边界，超出的部分用白底补齐——不能直接
    `crop` 越界，PIL 会用黑色填，缩完之后就是一圈黑边（第一版就是这么翻车的）。
    """
    x0, y0, x1, y1 = box
    side = max(x1 - x0, y1 - y0)
    side += 2 * int(side * pad_ratio)
    cx = (x0 + x1) // 2
    cy = (y0 + y1) // 2
    left = cx - side // 2
    top = cy - side // 2
    canvas = Image.new("RGB", (side, side), (255, 255, 255))
    crop = im.crop(
        (
            max(0, left),
            max(0, top),
            min(im.width, left + side),
            min(im.height, top + side),
        )
    )
    canvas.paste(crop, (max(0, -left), max(0, -top)))
    return canvas


def paste_scaled(canvas: Image.Image, logo: Image.Image, scale: float) -> Image.Image:
    size = max(1, int(round(canvas.width * scale)))
    resized = logo.resize((size, size), Image.LANCZOS)
    x = (canvas.width - size) // 2
    y = (canvas.height - size) // 2
    canvas.paste(resized, (x, y))
    return canvas


def save(path: str, im: Image.Image, quality: int = 96) -> None:
    os.makedirs(os.path.dirname(path), exist_ok=True)
    if path.endswith(".webp"):
        im.save(path, "WEBP", quality=quality, method=6)
    else:
        im.save(path, "PNG", optimize=True)
    print(f"  {os.path.relpath(path, ROOT)}  {im.size[0]}x{im.size[1]}")


def main() -> None:
    raw = Image.open(SRC).convert("RGB")
    box = content_box(raw)
    print(f"source {raw.size}, content box {box}")

    # 内置 logo：正方形裁切（留 2%）→ 缩到 512 → 抠白底
    logo_sq = square_crop(raw, box, 0.02)
    logo_512 = logo_sq.resize((512, 512), Image.LANCZOS)
    save(os.path.join(RES, "drawable-nodpi", "logo.png"), white_to_alpha(logo_512))

    # 自适应图标前景：白底 108dp 画布（4x = 432），logo 占 56%，落在 72dp 安全区内且留出余量
    fg_canvas = Image.new("RGB", (432, 432), (255, 255, 255))
    paste_scaled(fg_canvas, logo_sq.resize((432, 432), Image.LANCZOS), 0.56)
    save(
        os.path.join(RES, "drawable-nodpi", "ic_launcher_foreground.png"),
        white_to_alpha(fg_canvas),
    )

    for density, px in MIPMAPS.items():
        ss = px * 4
        base = logo_sq.resize((ss, ss), Image.LANCZOS)

        square = Image.new("RGB", (ss, ss), (255, 255, 255))
        paste_scaled(square, base, 0.78)
        save(
            os.path.join(RES, f"mipmap-{density}", "ic_launcher.webp"),
            square.convert("RGB").resize((px, px), Image.LANCZOS),
        )

        circle = Image.new("RGBA", (ss, ss), (0, 0, 0, 0))
        mask = Image.new("L", (ss, ss), 0)
        ImageDraw.Draw(mask).ellipse((0, 0, ss - 1, ss - 1), fill=255)
        disc = Image.new("RGBA", (ss, ss), (255, 255, 255, 255))
        disc.paste(Image.new("RGBA", (ss, ss), (255, 255, 255, 255)), (0, 0), mask)
        paste_scaled(disc, base.convert("RGBA"), 0.72)
        disc.putalpha(mask)
        save(
            os.path.join(RES, f"mipmap-{density}", "ic_launcher_round.webp"),
            disc.resize((px, px), Image.LANCZOS),
        )


if __name__ == "__main__":
    main()