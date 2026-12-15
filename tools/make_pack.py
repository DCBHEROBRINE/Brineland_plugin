#!/usr/bin/env python3
"""Generates the Brineland resource pack (pixel-art gun sprites, 8 skins each, item models).
Run from the repo root:  python3 tools/make_pack.py   -> writes resourcepack/
No extra libraries needed."""
import json, os, struct, zlib, random

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "resourcepack")
NS = "brineland"
SIZE = 32

def png(path, pixels, w, h):
    raw = b"".join(b"\x00" + bytes([c for px in pixels[y*w:(y+1)*w] for c in px]) for y in range(h))
    def chunk(t, d):
        c = struct.pack(">I", len(d)) + t + d
        return c + struct.pack(">I", zlib.crc32(t + d) & 0xffffffff)
    data = b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 6, 0, 0, 0)) + chunk(b"IDAT", zlib.compress(raw, 9)) + chunk(b"IEND", b"")
    os.makedirs(os.path.dirname(path), exist_ok=True)
    open(path, "wb").write(data)

# ---- parts: (x, y, w, h, key)  key: m metal, b body, d dark, g grip, a accent, l light
GUNS = {
 "pistol":  [(10,12,13,4,'m'),(23,13,3,2,'d'),(9,16,10,3,'b'),(10,19,5,8,'g'),(15,19,4,1,'d'),(18,19,1,3,'d'),(11,11,1,1,'d'),(21,11,1,1,'d'),(12,14,8,1,'a')],
 "revolver":[(17,12,12,2,'m'),(9,11,12,2,'m'),(13,13,5,5,'d'),(14,14,3,3,'a'),(9,13,5,4,'b'),(6,19,4,7,'g'),(7,17,5,3,'g'),(8,10,2,2,'d'),(13,18,4,1,'d')],
 "deagle":  [(8,10,17,5,'m'),(25,11,4,3,'d'),(8,15,14,3,'b'),(9,18,6,9,'g'),(15,18,5,1,'d'),(10,12,12,1,'a'),(9,9,2,1,'d'),(22,9,2,1,'d')],
 "mp5":     [(8,12,14,5,'b'),(22,13,8,2,'m'),(18,17,6,3,'d'),(13,17,3,9,'d'),(1,13,7,3,'g'),(0,12,2,5,'d'),(10,11,2,1,'d'),(26,12,2,1,'d'),(10,17,3,5,'g'),(9,14,12,1,'a')],
 "uzi":     [(9,12,11,6,'b'),(20,13,6,2,'m'),(11,18,3,9,'d'),(14,18,4,5,'g'),(2,13,7,1,'m'),(2,13,1,4,'m'),(2,16,7,1,'m'),(10,14,9,1,'a'),(12,11,6,1,'d')],
 "vector":  [(7,11,16,6,'b'),(23,12,7,4,'m'),(13,17,4,8,'d'),(9,17,4,8,'g'),(1,12,6,2,'m'),(1,14,2,5,'m'),(9,10,12,1,'d'),(8,13,14,2,'a'),(26,11,2,1,'d')],
 "ak47":    [(9,12,10,4,'b'),(19,12,7,4,'g'),(26,13,5,2,'m'),(29,11,1,2,'d'),(19,11,8,1,'m'),(14,16,4,5,'d'),(16,20,4,5,'d'),(10,16,3,6,'g'),(0,13,9,5,'g'),(11,13,6,1,'a')],
 "m4":      [(8,11,16,4,'b'),(22,12,6,3,'d'),(28,12,3,2,'m'),(11,8,8,3,'d'),(12,9,6,1,'a'),(14,15,3,8,'d'),(9,15,3,6,'g'),(1,13,7,4,'d'),(8,15,8,2,'m')],
 "scar":    [(8,11,17,5,'b'),(25,12,6,3,'m'),(10,9,14,2,'d'),(13,6,8,3,'m'),(13,7,1,1,'a'),(14,16,4,7,'d'),(9,16,3,7,'g'),(0,12,8,6,'d'),(12,13,10,1,'a')],
 "shotgun": [(13,12,17,2,'m'),(13,14,15,2,'d'),(19,14,6,3,'g'),(8,12,6,5,'b'),(0,12,8,6,'g'),(14,11,15,1,'a'),(9,17,3,5,'g')],
 "sniper":  [(22,13,9,2,'m'),(6,12,17,4,'b'),(10,7,12,3,'d'),(21,8,1,1,'a'),(10,8,1,1,'a'),(12,10,2,2,'m'),(18,10,2,2,'m'),(11,16,3,4,'d'),(0,12,6,7,'g'),(8,16,3,6,'g'),(26,15,1,4,'m')],
 "minigun": [(14,10,16,2,'m'),(14,13,16,2,'m'),(14,16,16,2,'m'),(12,9,3,10,'d'),(6,10,7,8,'b'),(4,18,8,2,'d'),(7,19,8,5,'a'),(8,12,4,6,'g'),(22,9,2,10,'a')],
 "knife":   [(14,13,16,3,'m'),(30,14,1,1,'m'),(12,11,2,7,'d'),(4,13,8,3,'g'),(2,12,2,5,'d'),(15,14,13,1,'l')],
}

# ---- skins: palette + optional per-pixel pattern
def pal(m,b,d,g,a,l,o): return dict(m=m,b=b,d=d,g=g,a=a,l=l,o=o)
SKINS = {
 "default": pal((150,155,165),(95,100,110),(55,58,66),(115,78,46),(230,170,60),(215,220,230),(18,18,22)),
 "gold":    pal((255,215,0),(214,176,56),(150,110,20),(110,70,25),(255,250,200),(255,255,190),(70,45,5)),
 "neon":    pal((34,40,60),(22,26,40),(10,12,22),(28,34,52),(0,255,255),(255,0,200),(0,190,255)),
 "crimson": pal((205,40,40),(142,20,26),(72,10,16),(42,20,20),(255,205,60),(255,125,125),(40,0,5)),
 "frost":   pal((205,238,255),(132,188,232),(72,112,172),(232,246,255),(255,255,255),(255,255,255),(30,60,110)),
 "camo":    pal((112,132,80),(88,110,64),(48,64,38),(92,72,46),(200,190,90),(170,190,120),(18,26,14)),
 "void":    pal((92,42,152),(52,22,98),(26,10,52),(36,16,72),(205,105,255),(255,205,255),(12,4,30)),
 "dragon":  pal((222,62,22),(152,32,16),(62,10,10),(30,10,10),(255,205,0),(255,145,0),(20,0,0)),
}

def shade(c, f): return tuple(max(0, min(255, int(v*f))) for v in c)

def pixel_color(skin, key, x, y, base):
    if skin == "camo" and key in "bm":
        n = ((x*7 + y*13) ^ (x*y)) % 5
        return [base, shade(base,0.7), (98,86,52), shade(base,1.2), (60,78,46)][n]
    if skin == "dragon" and key in "bm":
        return shade(base, 0.82) if ((x//2 + y//2) % 2) else base
    if skin == "void" and key in "bmd":
        if (x*31 + y*17) % 29 == 0: return (240,200,255)
        return shade(base, 0.9 + ((x+y) % 4) * 0.06)
    if skin == "frost" and key in "bm":
        return (255,255,255) if (x*11 + y*5) % 17 == 0 else base
    if skin == "gold" and key in "bm":
        return shade(base, 1.12) if y % 4 == 0 else base
    return base

def render(parts, skin):
    p = SKINS[skin]
    grid = [[None]*SIZE for _ in range(SIZE)]
    for (x,y,w,h,k) in parts:
        for yy in range(y, y+h):
            for xx in range(x, x+w):
                if 0 <= xx < SIZE and 0 <= yy < SIZE:
                    grid[yy][xx] = k
    # top-light highlight: first row of every metal/body run is lighter, last row darker
    out = [(0,0,0,0)]*(SIZE*SIZE)
    for yy in range(SIZE):
        for xx in range(SIZE):
            k = grid[yy][xx]
            if k is None: continue
            c = pixel_color(skin, k, xx, yy, p[k])
            if yy > 0 and grid[yy-1][xx] != k and k in "bmg": c = shade(c, 1.25)
            if yy < SIZE-1 and grid[yy+1][xx] != k and k in "bm": c = shade(c, 0.78)
            out[yy*SIZE+xx] = c + (255,)
    # outline
    res = list(out)
    for yy in range(SIZE):
        for xx in range(SIZE):
            if grid[yy][xx] is not None: continue
            for dx,dy in ((1,0),(-1,0),(0,1),(0,-1)):
                nx, ny = xx+dx, yy+dy
                if 0 <= nx < SIZE and 0 <= ny < SIZE and grid[ny][nx] is not None:
                    res[yy*SIZE+xx] = p['o'] + (255,)
                    break
    return res

def write_json(path, obj):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    json.dump(obj, open(path, "w"), indent=1)

DISPLAY = {
 "gui": {"rotation":[0,0,0],"translation":[0,0,0],"scale":[1,1,1]},
 "ground": {"rotation":[0,0,0],"translation":[0,2,0],"scale":[0.6,0.6,0.6]},
 "fixed": {"rotation":[0,0,0],"translation":[0,0,0],"scale":[1,1,1]},
 "thirdperson_righthand": {"rotation":[0,-90,0],"translation":[0,3,1],"scale":[0.85,0.85,0.85]},
 "thirdperson_lefthand": {"rotation":[0,90,0],"translation":[0,3,1],"scale":[0.85,0.85,0.85]},
 "firstperson_righthand": {"rotation":[0,-90,0],"translation":[1.13,3.2,1.13],"scale":[0.95,0.95,0.95]},
 "firstperson_lefthand": {"rotation":[0,90,0],"translation":[1.13,3.2,1.13],"scale":[0.95,0.95,0.95]},
}

def add_item(name, pixels):
    png(f"{ROOT}/assets/{NS}/textures/item/{name}.png", pixels, SIZE, SIZE)
    write_json(f"{ROOT}/assets/{NS}/models/item/{name}.json",
               {"parent":"minecraft:item/generated","textures":{"layer0":f"{NS}:item/{name}"},"display":DISPLAY})
    write_json(f"{ROOT}/assets/{NS}/items/{name}.json",
               {"model":{"type":"minecraft:model","model":f"{NS}:item/{name}"}})

def icon(name, draw):
    px = [(0,0,0,0)]*(SIZE*SIZE)
    draw(px)
    png(f"{ROOT}/assets/{NS}/textures/item/{name}.png", px, SIZE, SIZE)
    write_json(f"{ROOT}/assets/{NS}/models/item/{name}.json",
               {"parent":"minecraft:item/generated","textures":{"layer0":f"{NS}:item/{name}"}})
    write_json(f"{ROOT}/assets/{NS}/items/{name}.json",
               {"model":{"type":"minecraft:model","model":f"{NS}:item/{name}"}})

def rect(px,x,y,w,h,c):
    for yy in range(y,y+h):
        for xx in range(x,x+w):
            if 0<=xx<SIZE and 0<=yy<SIZE: px[yy*SIZE+xx]=c+(255,)

def circle(px,cx,cy,r,c):
    for yy in range(SIZE):
        for xx in range(SIZE):
            if (xx-cx)**2+(yy-cy)**2 <= r*r: px[yy*SIZE+xx]=c+(255,)

def main():
    count = 0
    for gun, parts in GUNS.items():
        for skin in SKINS:
            add_item(f"{gun}_{skin}", render(parts, skin)); count += 1
    # ui icons
    def ui_queue(px):
        circle(px,16,16,12,(18,18,22)); circle(px,16,16,10,(220,60,60)); circle(px,16,16,6,(255,255,255)); circle(px,16,16,2,(220,60,60))
        rect(px,15,2,2,6,(255,255,255)); rect(px,15,24,2,6,(255,255,255)); rect(px,2,15,6,2,(255,255,255)); rect(px,24,15,6,2,(255,255,255))
    def ui_shop(px):
        circle(px,16,16,12,(18,18,22)); circle(px,16,16,10,(255,200,40)); rect(px,12,9,8,3,(120,80,10)); rect(px,10,12,12,12,(150,100,15)); rect(px,14,16,4,4,(255,230,120))
    def ui_stats(px):
        circle(px,16,16,12,(18,18,22)); circle(px,16,16,10,(60,150,230)); rect(px,9,19,4,6,(255,255,255)); rect(px,14,14,4,11,(255,255,255)); rect(px,19,9,4,16,(255,255,255))
    icon("ui_queue", ui_queue); icon("ui_shop", ui_shop); icon("ui_stats", ui_stats)
    # pack meta
    write_json(f"{ROOT}/pack.mcmeta", {"pack": {"description": "Brineland Rivals - guns and skins", "min_format": [84, 0], "max_format": 110}})
    px = [(0,0,0,0)]*(64*64)
    for yy in range(64):
        for xx in range(64):
            px[yy*64+xx] = (18+yy, 20, 40+xx//2, 255)
    for (x,y,w,h,k) in GUNS["ak47"]:
        for yy in range(y, y+h):
            for xx in range(x, x+w):
                px[(yy*2)*64+xx*2] = SKINS["gold"][k] + (255,)
    png(f"{ROOT}/pack.png", px, 64, 64)
    print(f"Generated {count} gun textures + icons into {os.path.normpath(ROOT)}")

if __name__ == "__main__":
    main()
