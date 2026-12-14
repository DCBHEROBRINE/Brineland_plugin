package me.brineland;

import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.Sign;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.sign.Side;
import org.bukkit.block.sign.SignSide;
import org.bukkit.generator.ChunkGenerator;
import org.bukkit.scheduler.BukkitRunnable;
import net.kyori.adventure.text.Component;

import java.util.*;
import java.util.concurrent.CompletableFuture;

/** The one game world: an empty "void" world holding the lobby (with the shop) and the 8 symmetric arena maps. */
public class ArenaWorld {

    static final int FLOOR_Y = 64, LOBBY_Y = 100, W = 70, D = 50;
    static final String[] NAMES = {"Dust Town", "Neon Grid", "Warehouse", "Rooftops", "Frozen Fort", "Jungle Ruins", "Space Station", "Canyon"};
    // floor, floorAlt, wall, cover1, cover2, light, accent
    static final String[][] PAL = {
            {"smooth_sandstone", "sandstone", "cut_sandstone", "spruce_planks", "terracotta", "glowstone", "orange_terracotta"},
            {"black_concrete", "gray_concrete", "black_concrete", "blue_concrete", "magenta_concrete", "sea_lantern", "cyan_concrete"},
            {"gray_concrete", "light_gray_concrete", "iron_block", "red_terracotta", "blue_terracotta", "glowstone", "yellow_terracotta"},
            {"stone_bricks", "cracked_stone_bricks", "bricks", "stone_bricks", "andesite", "sea_lantern", "smooth_stone"},
            {"snow_block", "packed_ice", "packed_ice", "spruce_planks", "blue_ice", "sea_lantern", "spruce_log"},
            {"mossy_stone_bricks", "moss_block", "mossy_cobblestone", "mossy_stone_bricks", "stone_bricks", "glowstone", "jungle_planks"},
            {"white_concrete", "light_gray_concrete", "black_concrete", "white_concrete", "gray_concrete", "sea_lantern", "light_blue_stained_glass"},
            {"red_sand", "orange_terracotta", "red_sandstone", "red_terracotta", "orange_terracotta", "glowstone", "yellow_terracotta"}};

    static class MapDef {
        String name;
        int idx, ox, oz;
        final List<Location> spawnA = new ArrayList<>(), spawnB = new ArrayList<>();
        Location center;
        boolean busy;
        int minX, maxX, minZ, maxZ, minY, maxY;
    }

    static class VoidGen extends ChunkGenerator {
        @Override
        public Location getFixedSpawnLocation(World w, Random r) {
            return new Location(w, 0.5, LOBBY_Y + 1, 0.5);
        }
    }

    record Op(int cost, Runnable run) {
    }

    final Brineland pl;
    final Npcs npcs;
    World world;
    Location lobby;
    final List<MapDef> maps = new ArrayList<>();
    final ArrayDeque<Op> ops = new ArrayDeque<>();
    final Map<String, BlockData> cache = new HashMap<>();
    boolean building;

    public ArenaWorld(Brineland pl, Npcs npcs) {
        this.pl = pl;
        this.npcs = npcs;
        Bukkit.getScheduler().runTask(pl, this::init);
    }

    // ------------------------------------------------------------ world
    void init() {
        String name = pl.getConfig().getString("arena.world", "rivals");
        WorldCreator wc = new WorldCreator(name);
        wc.environment(World.Environment.NORMAL);
        wc.generator(new VoidGen());
        world = Bukkit.createWorld(wc);
        if (world == null) {
            pl.getLogger().severe("Could not create the arena world '" + name + "'.");
            return;
        }
        lobby = new Location(world, 0.5, LOBBY_Y + 1, 0.5, 0, 0);
        world.setSpawnLocation(lobby);
        world.setDifficulty(Difficulty.NORMAL);
        world.setStorm(false);
        world.setTime(6000);
        for (int i = 0; i < 8; i++) {
            MapDef m = new MapDef();
            m.idx = i;
            m.name = NAMES[i];
            m.ox = 200 + 130 * (i % 4);
            m.oz = 200 + 110 * (i / 4);
            double zc = m.oz + D / 2.0;
            for (int k = -1; k <= 1; k++) {
                m.spawnA.add(new Location(world, m.ox + 3.5, FLOOR_Y + 1, zc + k * 6, -90, 0));
                m.spawnB.add(new Location(world, m.ox + W - 3.5, FLOOR_Y + 1, zc + k * 6, 90, 0));
            }
            m.center = new Location(world, m.ox + W / 2.0, FLOOR_Y + 12, zc, 0, 25);
            m.minX = m.ox;
            m.maxX = m.ox + W - 1;
            m.minZ = m.oz;
            m.maxZ = m.oz + D - 1;
            m.minY = FLOOR_Y - 12;
            m.maxY = FLOOR_Y + 30;
            maps.add(m);
        }
        if (!pl.d.contains("spawn") || !pl.d.getBoolean("arena.spawn-set")) {
            pl.d.set("spawn", lobby);
            pl.d.set("arena.spawn-set", true);
        }
        if (!pl.d.getBoolean("arena.built")) {
            pl.getLogger().info("Building the lobby and 8 arena maps (first start)...");
            buildAll(null);
        }
        Bukkit.getScheduler().runTaskTimer(pl, () -> {
            if (world != null) world.setTime(6000);
        }, 200, 200);
    }

    public boolean ready() {
        return world != null && !maps.isEmpty();
    }

    public boolean isArenaWorld(World w) {
        return w != null && world != null && w.equals(world);
    }

    // ------------------------------------------------------------ build queue
    BlockData bd(String s) {
        BlockData d = cache.get(s);
        if (d == null) {
            try {
                d = Bukkit.createBlockData(s);
            } catch (Exception e) {
                pl.getLogger().warning("Bad block data: " + s);
                d = Bukkit.createBlockData("minecraft:stone");
            }
            cache.put(s, d);
        }
        return d;
    }

    void fill(int x1, int y1, int z1, int x2, int y2, int z2, String mat) {
        final int ax = Math.min(x1, x2), bx = Math.max(x1, x2), ay = Math.min(y1, y2), by = Math.max(y1, y2);
        final int az = Math.min(z1, z2), bz = Math.max(z1, z2);
        final BlockData d = bd(mat);
        final World w = world;
        ops.add(new Op((bx - ax + 1) * (by - ay + 1) * (bz - az + 1), () -> {
            for (int x = ax; x <= bx; x++)
                for (int y = ay; y <= by; y++)
                    for (int z = az; z <= bz; z++) w.getBlockAt(x, y, z).setBlockData(d, false);
        }));
    }

    void sign(int x, int y, int z, String facing, String... lines) {
        final BlockData d = bd("oak_wall_sign[facing=" + facing + "]");
        final World w = world;
        ops.add(new Op(2, () -> {
            Block b = w.getBlockAt(x, y, z);
            b.setBlockData(d, false);
            BlockState st = b.getState();
            if (st instanceof Sign sg) {
                SignSide sd = sg.getSide(Side.FRONT);
                for (int i = 0; i < lines.length && i < 4; i++) sd.line(i, Component.text(lines[i]));
                sg.setWaxed(true);
                sg.update(true, false);
            }
        }));
    }

    void later(Runnable r) {
        ops.add(new Op(1, r));
    }

    void run(Runnable done) {
        new BukkitRunnable() {
            public void run() {
                int budget = 6000;
                while (budget > 0 && !ops.isEmpty()) {
                    Op o = ops.poll();
                    o.run().run();
                    budget -= o.cost();
                }
                if (ops.isEmpty()) {
                    cancel();
                    done.run();
                }
            }
        }.runTaskTimer(pl, 1L, 1L);
    }

    void preload(int minX, int minZ, int maxX, int maxZ, Runnable then) {
        List<CompletableFuture<Chunk>> fs = new ArrayList<>();
        for (int cx = minX >> 4; cx <= maxX >> 4; cx++)
            for (int cz = minZ >> 4; cz <= maxZ >> 4; cz++) {
                world.addPluginChunkTicket(cx, cz, pl);
                fs.add(world.getChunkAtAsync(cx, cz));
            }
        CompletableFuture.allOf(fs.toArray(new CompletableFuture[0])).thenRun(() -> Bukkit.getScheduler().runTask(pl, then));
    }

    // ------------------------------------------------------------ build everything
    public void buildAll(org.bukkit.command.CommandSender who) {
        if (!ready() || building) return;
        building = true;
        buildStep(-1, who);
    }

    void buildStep(int idx, org.bukkit.command.CommandSender who) {
        if (idx >= maps.size()) {
            building = false;
            pl.d.set("arena.built", true);
            pl.getLogger().info("Arena world ready.");
            if (who != null) who.sendMessage(Brineland.P + "All arena maps and the lobby are built.");
            return;
        }
        Runnable next = () -> buildStep(idx + 1, who);
        if (idx == -1) {
            preload(-34, -34, 34, 34, () -> {
                buildLobby();
                run(() -> {
                    createLobbyNpcs();
                    if (who != null) who.sendMessage(Brineland.P + "Lobby built.");
                    next.run();
                });
            });
        } else {
            MapDef m = maps.get(idx);
            preload(m.ox - 2, m.oz - 2, m.ox + W + 2, m.oz + D + 2, () -> {
                buildMap(m);
                run(() -> {
                    if (who != null) who.sendMessage(Brineland.P + "Built map " + (idx + 1) + "/8: " + m.name);
                    next.run();
                });
            });
        }
    }

    public void buildOne(int idx, org.bukkit.command.CommandSender who) {
        if (!ready() || building || idx < 0 || idx >= maps.size()) return;
        building = true;
        MapDef m = maps.get(idx);
        preload(m.ox - 2, m.oz - 2, m.ox + W + 2, m.oz + D + 2, () -> {
            buildMap(m);
            run(() -> {
                building = false;
                if (who != null) who.sendMessage(Brineland.P + "Rebuilt " + m.name + ".");
            });
        });
    }

    // ------------------------------------------------------------ lobby
    void buildLobby() {
        final int Y = LOBBY_Y;
        fill(-32, Y - 3, -32, 32, Y - 1, 32, "stone_bricks");
        for (int tx = -30; tx < 30; tx += 5)
            for (int tz = -30; tz < 30; tz += 5)
                fill(tx, Y, tz, tx + 4, Y, tz + 4, ((tx / 5 + tz / 5) & 1) == 0 ? "smooth_quartz" : "white_concrete");
        fill(-32, Y, -32, 32, Y, -31, "black_concrete");
        fill(-32, Y, 31, 32, Y, 32, "black_concrete");
        fill(-32, Y, -32, -31, Y, 32, "black_concrete");
        fill(31, Y, -32, 32, Y, 32, "black_concrete");
        String glass = "light_blue_stained_glass";
        fill(-32, Y + 1, -32, 32, Y + 7, -32, glass);
        fill(-32, Y + 1, 32, 32, Y + 7, 32, glass);
        fill(-32, Y + 1, -32, -32, Y + 7, 32, glass);
        fill(32, Y + 1, -32, 32, Y + 7, 32, glass);
        // neon lines
        fill(-30, Y, 0, 30, Y, 0, "cyan_concrete");
        fill(0, Y, -30, 0, Y, 30, "cyan_concrete");
        fill(-3, Y, -3, 3, Y, 3, "chiseled_quartz_block");
        fill(-1, Y, -1, 1, Y, 1, "sea_lantern");
        // pillars
        for (int sx = -1; sx <= 1; sx += 2)
            for (int sz = -1; sz <= 1; sz += 2) {
                int px = sx * 12, pz = sz * 8;
                fill(px, Y + 1, pz, px, Y + 8, pz, "quartz_pillar");
                fill(px, Y + 9, pz, px, Y + 9, pz, "sea_lantern");
            }
        // shop booths (south) : weapons, skins, repair
        String[] titles = {"WEAPONS", "SKINS", "REPAIR"};
        int[] xs = {-14, 0, 14};
        for (int i = 0; i < 3; i++) {
            int x = xs[i];
            fill(x - 4, Y + 1, 19, x + 4, Y + 4, 19, "black_concrete");
            fill(x - 4, Y + 1, 15, x - 4, Y + 4, 19, "black_concrete");
            fill(x + 4, Y + 1, 15, x + 4, Y + 4, 19, "black_concrete");
            fill(x - 4, Y + 5, 14, x + 4, Y + 5, 19, "cyan_concrete");
            fill(x - 3, Y + 1, 15, x + 3, Y + 1, 15, "dark_oak_planks");
            fill(x - 3, Y + 2, 15, x + 3, Y + 2, 15, "dark_oak_slab[type=bottom]");
            fill(x - 3, Y, 16, x + 3, Y, 18, "polished_andesite");
            fill(x - 3, Y + 4, 15, x + 3, Y + 4, 15, "sea_lantern");
            sign(x, Y + 3, 18, "north", "", titles[i], "", "");
        }
        // queue area (north)
        fill(-12, Y + 1, -26, 12, Y + 6, -26, "black_concrete");
        fill(-12, Y + 7, -26, 12, Y + 7, -26, "sea_lantern");
        String[] pads = {"red_concrete", "blue_concrete", "lime_concrete"};
        String[] labels = {"1 v 1", "2 v 2", "3 v 3"};
        for (int i = 0; i < 3; i++) {
            int x = -14 + 14 * i;
            fill(x - 2, Y, -18, x + 2, Y, -14, pads[i]);
            fill(x - 1, Y, -17, x + 1, Y, -15, "white_concrete");
            sign(x, Y + 3, -25, "south", "", labels[i], "step on the pad", "to queue");
        }
        sign(0, Y + 5, -25, "south", "R I V A L S", "Pick a mode", "", "");
    }

    void createLobbyNpcs() {
        for (int id : pl.d.getIntegerList("arena.npcs")) {
            Npcs.Npc old = npcs.npcs.get(id);
            if (old != null) npcs.delete(old);
        }
        List<Integer> ids = new ArrayList<>();
        Object[][] defs = {
                {"&6&lWeapon Dealer", -14.0, 17.5, 180.0f, "shop weapons"},
                {"&b&lSkin Dealer", 0.0, 17.5, 180.0f, "shop skins"},
                {"&a&lArmorer", 14.0, 17.5, 180.0f, "shop repair"},
                {"&c&lMatchmaker", 0.0, -22.0, 0.0f, "queue"}};
        for (Object[] df : defs) {
            Location l = new Location(world, (double) df[1] + 0.5, LOBBY_Y + 1, (double) df[2], (float) df[3], 0);
            Npcs.Npc n = npcs.make((String) df[0], l, Npcs.defType());
            n.cmds.add("p|" + df[4]);
            n.look = true;
            ids.add(n.id);
        }
        npcs.save();
        pl.d.set("arena.npcs", ids);
    }

    // ------------------------------------------------------------ maps
    final class L {
        final MapDef m;
        final String[] pal;

        L(MapDef m) {
            this.m = m;
            this.pal = PAL[m.idx];
        }

        void f(int x1, int y1, int z1, int x2, int y2, int z2, String s) {
            fill(m.ox + x1, FLOOR_Y + y1, m.oz + z1, m.ox + x2, FLOOR_Y + y2, m.oz + z2, s);
        }

        /** place and also place the 180-degree rotated copy, so both teams get a fair map. */
        void fm(int x1, int y1, int z1, int x2, int y2, int z2, String s) {
            f(x1, y1, z1, x2, y2, z2, s);
            f(W - 1 - x2, y1, D - 1 - z2, W - 1 - x1, y2, D - 1 - z1, s);
        }
    }

    void buildMap(MapDef m) {
        L l = new L(m);
        String floor = l.pal[0], alt = l.pal[1], wall = l.pal[2], c1 = l.pal[3], c2 = l.pal[4], light = l.pal[5], acc = l.pal[6];
        // clear + floor
        l.f(-3, 0, -3, W + 2, 24, D + 2, "air");
        l.f(0, -2, 0, W - 1, -1, D - 1, "stone");
        for (int tx = 0; tx < W; tx += 5)
            for (int tz = 0; tz < D; tz += 5)
                l.f(tx, 0, tz, Math.min(tx + 4, W - 1), 0, Math.min(tz + 4, D - 1), ((tx / 5 + tz / 5) & 1) == 0 ? floor : alt);
        // outer walls
        l.f(0, 1, 0, W - 1, 11, 0, wall);
        l.f(0, 1, D - 1, W - 1, 11, D - 1, wall);
        l.f(0, 1, 0, 0, 11, D - 1, wall);
        l.f(W - 1, 1, 0, W - 1, 11, D - 1, wall);
        for (int x = 8; x < W; x += 12) {
            l.f(x, 6, 0, x, 8, 0, light);
            l.f(x, 6, D - 1, x, 8, D - 1, light);
        }
        for (int z = 8; z < D; z += 12) {
            l.f(0, 6, z, 0, 8, z, light);
            l.f(W - 1, 6, z, W - 1, 8, z, light);
        }
        // spawn pads
        l.fm(1, 0, D / 2 - 9, 7, 0, D / 2 + 8, acc.contains("glass") ? "light_blue_concrete" : acc);
        l.fm(1, 1, D / 2 - 9, 1, 1, D / 2 - 9, light);
        l.fm(1, 1, D / 2 + 8, 1, 1, D / 2 + 8, light);
        // cover pieces
        Random r = new Random(7000 + m.idx * 31L);
        for (int i = 0; i < 15; i++) {
            int x = 11 + r.nextInt(17), z = 3 + r.nextInt(D - 7);
            switch (r.nextInt(5)) {
                case 0:
                    l.fm(x, 1, z, x + 1, 2, z + 1, c1);
                    l.fm(x, 3, z, x + 1, 3, z + 1, c2);
                    break;
                case 1: {
                    int len = 4 + r.nextInt(4);
                    if (r.nextBoolean()) l.fm(x, 1, z, x + len, 3, z, c2);
                    else l.fm(x, 1, z, x, 3, Math.min(z + len, D - 3), c2);
                    break;
                }
                case 2:
                    l.fm(x, 1, z, x, 5, z, c1);
                    l.fm(x, 6, z, x, 6, z, light);
                    break;
                case 3:
                    l.fm(x, 1, z, x + 3, 1, z + 1, c2);
                    break;
                default:
                    l.fm(x, 1, z, x + 2, 2, z + 2, c1);
                    l.fm(x + 1, 3, z + 1, x + 1, 3, z + 1, acc.contains("glass") ? c2 : acc);
                    break;
            }
        }
        // centre piece
        int cx = W / 2, cz = D / 2;
        switch (m.idx) {
            case 0: // adobe house
                l.f(cx - 6, 1, cz - 4, cx + 5, 4, cz + 3, c2);
                l.f(cx - 5, 1, cz - 3, cx + 4, 4, cz + 2, "air");
                l.f(cx - 6, 1, cz - 1, cx - 6, 3, cz, "air");
                l.f(cx + 5, 1, cz - 1, cx + 5, 3, cz, "air");
                l.f(cx - 1, 1, cz - 4, cx, 3, cz - 4, "air");
                l.f(cx - 1, 1, cz + 3, cx, 3, cz + 3, "air");
                l.f(cx - 4, 3, cz - 4, cx - 3, 3, cz - 4, "air");
                l.f(cx + 2, 3, cz + 3, cx + 3, 3, cz + 3, "air");
                l.f(cx - 6, 5, cz - 4, cx + 5, 5, cz + 3, c1);
                l.f(cx - 3, 1, cz - 1, cx - 3, 1, cz - 1, c1);
                l.f(cx + 2, 1, cz, cx + 2, 2, cz, c1);
                break;
            case 1: // neon plus
                l.f(cx - 8, 1, cz - 8, cx + 7, 1, cz + 7, acc);
                l.f(cx - 8, 2, cz - 8, cx + 7, 3, cz - 8, c1);
                l.f(cx - 8, 2, cz + 7, cx + 7, 3, cz + 7, c1);
                l.f(cx - 8, 2, cz - 7, cx - 8, 3, cz + 6, c2);
                l.f(cx + 7, 2, cz - 7, cx + 7, 3, cz + 6, c2);
                l.f(cx - 8, 2, cz - 2, cx - 8, 3, cz + 1, "air");
                l.f(cx + 7, 2, cz - 2, cx + 7, 3, cz + 1, "air");
                l.f(cx - 2, 2, cz - 8, cx + 1, 3, cz - 8, "air");
                l.f(cx - 2, 2, cz + 7, cx + 1, 3, cz + 7, "air");
                l.f(cx - 1, 2, cz - 1, cx, 5, cz, light);
                break;
            case 2: // containers
                l.f(cx - 9, 1, cz - 6, cx + 8, 3, cz - 4, c1);
                l.f(cx - 9, 1, cz + 3, cx + 8, 3, cz + 5, c2);
                l.f(cx - 11, 1, cz - 6, cx - 10, 1, cz - 4, c1);
                l.f(cx - 13, 1, cz - 6, cx - 12, 1, cz - 4, c1);
                l.f(cx - 11, 2, cz - 6, cx - 10, 2, cz - 4, c1);
                l.f(cx + 9, 1, cz + 3, cx + 10, 1, cz + 5, c2);
                l.f(cx + 11, 1, cz + 3, cx + 12, 1, cz + 5, c2);
                l.f(cx + 9, 2, cz + 3, cx + 10, 2, cz + 5, c2);
                l.f(cx - 2, 1, cz - 1, cx + 1, 1, cz, "iron_block");
                break;
            case 3: // rooftop plateau
                l.f(cx - 9, 1, cz - 6, cx + 8, 3, cz + 5, c1);
                l.f(cx - 9, 4, cz - 6, cx + 8, 4, cz - 6, c2);
                l.f(cx - 9, 4, cz + 5, cx + 8, 4, cz + 5, c2);
                l.f(cx - 9, 4, cz - 5, cx - 9, 4, cz + 4, c2);
                l.f(cx + 8, 4, cz - 5, cx + 8, 4, cz + 4, c2);
                l.f(cx - 12, 1, cz - 2, cx - 10, 1, cz + 1, c1);
                l.f(cx - 11, 2, cz - 2, cx - 10, 2, cz + 1, c1);
                l.f(cx - 10, 3, cz - 2, cx - 10, 3, cz + 1, c1);
                l.f(cx + 9, 1, cz - 2, cx + 11, 1, cz + 1, c1);
                l.f(cx + 9, 2, cz - 2, cx + 10, 2, cz + 1, c1);
                l.f(cx + 9, 3, cz - 2, cx + 9, 3, cz + 1, c1);
                l.f(cx - 8, 4, cz - 1, cx - 8, 4, cz, light);
                break;
            case 4: // ice bunker
                l.f(cx - 7, 1, cz - 5, cx + 6, 3, cz + 4, c2);
                l.f(cx - 6, 1, cz - 4, cx + 5, 3, cz + 3, "air");
                for (int s = 0; s < 4; s++) {
                    int dx = s < 2 ? (s == 0 ? -7 : 6) : 0, dz = s < 2 ? 0 : (s == 2 ? -5 : 4);
                    l.f(cx + dx - (s < 2 ? 0 : 1), 1, cz + dz - (s < 2 ? 1 : 0), cx + dx + (s < 2 ? 0 : 1), 2, cz + dz + (s < 2 ? 1 : 0), "air");
                }
                l.f(cx - 1, 1, cz - 1, cx, 6, cz, wall);
                l.f(cx - 1, 7, cz - 1, cx, 7, cz, light);
                break;
            case 5: // stepped temple
                for (int s = 0; s < 4; s++) l.f(cx - 8 + s * 2, 1 + s, cz - 6 + s * 2 - (s == 3 ? 0 : 0), cx + 7 - s * 2, 1 + s, cz + 5 - s * 2 + 0, s % 2 == 0 ? c1 : c2);
                l.f(cx - 1, 5, cz - 1, cx, 5, cz, light);
                l.f(cx - 8, 1, cz - 1, cx - 7, 1, cz, "air");
                break;
            case 6: // reactor
                l.f(cx - 4, 1, cz - 4, cx + 3, 5, cz + 3, acc);
                l.f(cx - 3, 1, cz - 3, cx + 2, 5, cz + 2, "air");
                l.f(cx - 1, 1, cz - 1, cx, 5, cz, light);
                l.f(cx - 4, 1, cz - 1, cx - 4, 3, cz, "air");
                l.f(cx + 3, 1, cz - 1, cx + 3, 3, cz, "air");
                l.f(cx - 1, 1, cz - 4, cx, 3, cz - 4, "air");
                l.f(cx - 1, 1, cz + 3, cx, 3, cz + 3, "air");
                l.f(cx - 8, 1, cz - 8, cx - 8, 4, cz - 8, c1);
                l.f(cx + 7, 1, cz + 7, cx + 7, 4, cz + 7, c1);
                l.f(cx - 8, 1, cz + 7, cx - 8, 4, cz + 7, c1);
                l.f(cx + 7, 1, cz - 8, cx + 7, 4, cz - 8, c1);
                break;
            default: // canyon trench with bridges
                l.f(cx - 5, -6, 0, cx + 4, 0, D - 1, "air");
                l.f(cx - 5, -7, 0, cx + 4, -7, D - 1, alt);
                for (int z = cz - 14; z <= cz + 14; z += 14) l.f(cx - 5, 0, z - 1, cx + 4, 0, z + 1, c1);
                for (int i = 0; i < 6; i++) l.fm(cx - 5, -6, 2 + i, cx - 4, -6 + i, 2 + i, c2);
                l.f(cx - 5, 1, cz - 1, cx - 5, 3, cz, c2);
                l.f(cx + 4, 1, cz - 1, cx + 4, 3, cz, c2);
                break;
        }
    }
}
