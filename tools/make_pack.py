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

 "tec9":    [(11,12,12,4,'b'),(23,13,5,2,'m'),(17,16,3,8,'d'),(11,16,4,6,'g'),(24,12,4,1,'d'),(12,14,10,1,'a'),(13,11,2,1,'d')],
 "silenced":[(10,12,12,4,'m'),(22,12,9,3,'d'),(9,16,10,3,'b'),(10,19,5,8,'g'),(15,19,4,1,'d'),(18,19,1,3,'d'),(12,14,8,1,'a'),(11,11,1,1,'d'),(20,11,1,1,'d')],
 "dbs":     [(12,11,18,2,'m'),(12,13,18,2,'m'),(8,11,5,6,'b'),(0,12,8,6,'g'),(9,17,3,5,'g'),(13,10,16,1,'d'),(14,15,15,1,'d'),(9,12,2,1,'a')],
 "p90":     [(6,11,20,6,'b'),(26,12,5,3,'m'),(8,8,14,3,'d'),(10,9,10,1,'a'),(11,17,3,2,'d'),(7,17,6,3,'g'),(2,12,4,5,'d'),(14,17,8,2,'g')],
 "famas":   [(6,11,22,5,'b'),(28,12,3,3,'m'),(10,7,10,4,'d'),(11,8,8,1,'a'),(14,16,3,7,'d'),(9,16,4,6,'g'),(0,12,6,6,'d'),(8,16,6,2,'m')],
 "lmg":     [(7,11,16,6,'b'),(23,12,8,3,'m'),(9,7,10,4,'d'),(12,17,8,8,'d'),(13,18,6,6,'a'),(1,12,6,5,'g'),(8,17,3,6,'g'),(25,15,1,5,'m')],
 "kar98":   [(11,12,19,2,'m'),(6,12,6,4,'b'),(0,13,8,6,'g'),(11,14,12,2,'g'),(20,11,1,1,'d'),(14,10,6,2,'d'),(15,9,4,1,'a'),(9,16,3,5,'g'),(10,15,2,2,'m')],
 "railgun": [(10,11,20,5,'b'),(18,9,12,2,'a'),(18,16,12,2,'a'),(8,10,4,8,'d'),(14,12,14,3,'m'),(0,12,8,5,'g'),(10,16,3,6,'g'),(22,12,1,3,'l'),(25,12,1,3,'l')],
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

 "ocean":   pal((60,170,200),(30,110,160),(15,60,100),(20,50,80),(170,255,255),(255,255,255),(5,25,50)),
 "toxic":   pal((130,230,40),(80,160,20),(40,80,10),(30,50,15),(230,255,60),(200,255,120),(10,25,0)),
 "sakura":  pal((255,170,200),(230,120,160),(150,70,100),(255,235,240),(255,255,255),(255,220,235),(90,30,60)),
 "carbon":  pal((50,52,58),(30,32,36),(14,15,18),(22,24,28),(200,40,40),(110,115,125),(0,0,0)),
 "magma":   pal((255,120,20),(140,35,10),(50,12,6),(25,12,10),(255,230,60),(255,200,80),(10,0,0)),
 "shadow":  pal((70,70,80),(40,40,48),(20,20,26),(30,30,36),(140,140,255),(120,120,140),(0,0,5)),
 "galaxy":  pal((60,40,140),(35,25,95),(15,10,50),(20,14,64),(120,200,255),(230,200,255),(6,3,25)),
 "rainbow": pal((255,255,255),(255,255,255),(90,90,110),(60,60,80),(255,255,255),(255,255,255),(20,20,30)),
 "dragon":  pal((222,62,22),(152,32,16),(62,10,10),(30,10,10),(255,205,0),(255,145,0),(20,0,0)),
}

def shade(c, f): return tuple(max(0, min(255, int(v*f))) for v in c)

def pixel_color(skin, key, x, y, base):
    if skin == "camo" and key in "bm":
        n = ((x*7 + y*13) ^ (x*y)) % 5
        return [base, shade(base,0.7), (98,86,52), shade(base,1.2), (60,78,46)][n]
    if skin == "ocean" and key in "bm":
        return shade(base, 0.85 + 0.25 * (1 + __import__("math").sin((x + y * 2) / 2.2)) / 2)
    if skin == "toxic" and key in "bm":
        return (210,255,90) if (x * 13 + y * 7) % 19 == 0 else base
    if skin == "sakura" and key in "bm":
        return (255,255,255) if (x * 7 + y * 11) % 23 == 0 else base
    if skin == "carbon" and key in "bmd":
        return shade(base, 1.45) if ((x + y) % 2 == 0 and (x // 2 + y // 2) % 2 == 0) else base
    if skin == "magma" and key in "bm":
        return (255,230,70) if (x * 5 + y * 9) % 13 == 0 or (x - y) % 11 == 0 else base
    if skin == "shadow" and key in "bm":
        return shade(base, 0.8 + ((x * 3 + y) % 5) * 0.05)
    if skin == "galaxy" and key in "bmd":
        if (x * 29 + y * 13) % 31 == 0: return (255,255,255)
        return shade(base, 0.8 + ((x + y) % 6) * 0.07)
    if skin == "rainbow" and key in "bmg":
        import colorsys
        r, g2, b2 = colorsys.hsv_to_rgb(((x * 9 + y * 4) % 100) / 100.0, 0.85, 1.0)
        return (int(r * 255), int(g2 * 255), int(b2 * 255))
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

    # ---- GUI panes
    def pane(c1, c2):
        def d(px):
            rect(px,0,0,SIZE,SIZE,c1)
            rect(px,0,0,SIZE,1,c2); rect(px,0,SIZE-1,SIZE,1,c2); rect(px,0,0,1,SIZE,c2); rect(px,SIZE-1,0,1,SIZE,c2)
            rect(px,2,2,SIZE-4,SIZE-4,tuple(min(255,v+6) for v in c1))
        return d
    icon("ui_pane", pane((16,17,24),(30,34,48)))
    icon("ui_pane_edge", pane((10,11,16),(0,200,230)))
    icon("ui_pane_gold", pane((18,15,10),(230,170,40)))
    # ---- menu icons
    def ui_weapons(px):
        circle(px,16,16,13,(18,18,22)); circle(px,16,16,11,(200,60,50))
        for (x,y,w,h,k) in GUNS["ak47"]:
            rect(px,4+x*3//4,9+y*3//4,max(1,w*3//4),max(1,h*3//4),(240,240,240))
    def ui_skins(px):
        circle(px,16,16,13,(18,18,22)); circle(px,16,16,11,(120,60,200))
        for i,c in enumerate([(255,80,80),(255,200,60),(80,220,100),(70,160,255)]):
            circle(px,11+(i%2)*10,11+(i//2)*10,4,c)
    def ui_acc(px):
        circle(px,16,16,13,(18,18,22)); circle(px,16,16,11,(230,90,170))
        circle(px,15,16,6,(80,220,120)); circle(px,19,13,3,(255,240,80)); rect(px,20,13,5,2,(255,170,40)); rect(px,12,22,2,5,(60,170,90)); rect(px,16,22,2,5,(60,170,90))
    def ui_map(px):
        circle(px,16,16,13,(18,18,22)); rect(px,7,8,18,16,(230,210,150)); rect(px,7,8,18,1,(120,90,40)); rect(px,7,23,18,1,(120,90,40))
        rect(px,10,12,5,4,(90,170,80)); rect(px,16,15,6,5,(80,140,210)); rect(px,12,19,4,2,(200,80,60)); rect(px,20,11,2,2,(255,50,50))
    def ui_coin(px):
        circle(px,16,16,13,(120,80,0)); circle(px,16,16,11,(255,205,40)); circle(px,16,16,8,(255,235,120)); rect(px,14,10,4,12,(200,140,10)); rect(px,12,12,8,2,(200,140,10)); rect(px,12,18,8,2,(200,140,10))
    def ui_back(px):
        circle(px,16,16,13,(18,18,22)); circle(px,16,16,11,(60,90,140)); rect(px,10,15,13,3,(255,255,255)); rect(px,10,13,2,7,(255,255,255)); rect(px,12,11,2,11,(255,255,255)); rect(px,14,9,2,15,(255,255,255))
    def ui_remove(px):
        circle(px,16,16,13,(18,18,22)); circle(px,16,16,11,(200,50,50))
        for i in range(-7,8): rect(px,16+i,16+i,2,2,(255,255,255)); rect(px,16+i,16-i,2,2,(255,255,255))
    def ui_practice(px):
        circle(px,16,16,13,(18,18,22)); circle(px,16,16,11,(255,255,255)); circle(px,16,16,8,(230,50,50)); circle(px,16,16,5,(255,255,255)); circle(px,16,16,2,(230,50,50))
    for n_,f_ in (("ui_weapons",ui_weapons),("ui_skins",ui_skins),("ui_acc",ui_acc),("ui_map",ui_map),("ui_coin",ui_coin),("ui_back",ui_back),("ui_remove",ui_remove),("ui_practice",ui_practice)):
        icon(n_, f_)
    # ---- one icon per arena map
    themes = [((235,190,110),(200,110,60)),((20,20,30),(0,220,255)),((110,110,120),(240,200,40)),((120,60,50),(220,160,90)),((200,230,250),(90,170,230)),((50,110,50),(150,200,90)),((230,235,245),(80,150,255)),((190,90,50),(240,170,80))]
    for i,(c1,c2) in enumerate(themes):
        def mk(c1=c1,c2=c2):
            def d(px):
                circle(px,16,16,13,(15,15,20)); rect(px,5,6,22,20,c1); rect(px,5,6,22,2,c2); rect(px,5,24,22,2,c2)
                rect(px,8,12,6,5,c2); rect(px,17,16,7,6,tuple(v//2 for v in c2)); rect(px,12,20,5,3,c2)
            return d
        icon(f"ui_map_{i}", mk())
    # ---- accessory icons
    pc = {"red":(220,50,50),"blue":(60,110,230),"green":(60,190,80),"cyan":(60,210,220),"gray":(150,150,160)}
    for nm,c in pc.items():
        def mp(c=c):
            def d(px):
                circle(px,16,16,13,(18,18,22)); circle(px,15,17,7,c); circle(px,19,12,4,c); rect(px,21,12,5,2,(255,180,40)); rect(px,22,11,1,1,(255,255,255)); rect(px,10,22,2,6,tuple(v//2 for v in c)); rect(px,14,23,2,5,tuple(v//2 for v in c))
            return d
        icon(f"acc_parrot_{nm}", mp())
    tc = {"heart":(255,90,140),"flame":(255,150,30),"end_rod":(230,240,255),"note":(120,230,90),"cloud":(235,235,240),"crit":(255,230,120),"soul_fire_flame":(80,200,255),"snowflake":(190,230,255)}
    for nm,c in tc.items():
        def mt(c=c):
            def d(px):
                circle(px,16,16,13,(18,18,22))
                for (x,y,r) in ((16,16,4),(9,10,2),(23,11,2),(10,23,2),(22,22,3)): circle(px,x,y,r,c)
                rect(px,15,8,2,16,tuple(min(255,v+30) for v in c)); rect(px,8,15,16,2,tuple(min(255,v+30) for v in c))
            return d
        icon(f"acc_trail_{nm}", mt())
    # ---- sky: prettier sun, moon and clouds (vanilla resource-pack paths)
    import math
    env = f"{ROOT}/assets/minecraft/textures/environment"
    sun = [(0,0,0,0)]*(32*32)
    for y in range(32):
        for x in range(32):
            d = math.hypot(x-15.5, y-15.5)
            if d <= 8: sun[y*32+x] = (255, int(235-d*4), int(130-d*6), 255)
            elif d <= 15.5: sun[y*32+x] = (255, 170, 70, int(190*(1-(d-8)/7.5)**2))
    png(f"{env}/sun.png", sun, 32, 32)
    moon = [(0,0,0,0)]*(128*64)
    for ph in range(8):
        ox, oy = (ph%4)*32, (ph//4)*32
        for y in range(32):
            for x in range(32):
                d = math.hypot(x-15.5, y-15.5)
                if d > 12: 
                    if d <= 15: moon[(oy+y)*128+ox+x] = (150,190,255,int(120*(1-(d-12)/3)))
                    continue
                lit = True
                if ph == 4: lit = False
                elif ph != 0:
                    shift = [0,5,10,15,0,-15,-10,-5][ph]
                    lit = math.hypot(x-15.5+shift, y-15.5) > 11 if ph in (1,2,3) else math.hypot(x-15.5+shift, y-15.5) <= 11
                    lit = (math.hypot(x-15.5-shift*1.0, y-15.5) > 11.5) if ph in (1,2,3) else (math.hypot(x-15.5-shift*1.0, y-15.5) > 11.5)
                crater = ((x*7+y*13) % 29 == 0) or ((x-9)**2+(y-12)**2 < 6) or ((x-20)**2+(y-19)**2 < 8)
                c = (205,215,235) if crater else (238,243,255)
                moon[(oy+y)*128+ox+x] = c+(255,) if lit else (30,38,70,255)
    png(f"{env}/moon_phases.png", moon, 128, 64)
    rr = random.Random(7)
    grid = [[rr.random() for _ in range(17)] for _ in range(17)]
    def noise(x,y):
        gx, gy = x/16.0, y/16.0
        x0, y0 = int(gx), int(gy); fx, fy = gx-x0, gy-y0
        fx = fx*fx*(3-2*fx); fy = fy*fy*(3-2*fy)
        a = grid[y0%16][x0%16]; b = grid[y0%16][(x0+1)%16]; c = grid[(y0+1)%16][x0%16]; d = grid[(y0+1)%16][(x0+1)%16]
        return a*(1-fx)*(1-fy)+b*fx*(1-fy)+c*(1-fx)*fy+d*fx*fy
    clouds = []
    for y in range(256):
        for x in range(256):
            v = noise(x,y)*0.65 + noise(x*2,y*2)*0.35
            clouds.append((255,255,255,255) if v > 0.52 else (255,255,255,0))
    png(f"{env}/clouds.png", clouds, 256, 256)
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
