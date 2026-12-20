package me.brineland;

import net.kyori.adventure.text.Component;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.Sign;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.sign.Side;
import org.bukkit.block.sign.SignSide;
import org.bukkit.generator.ChunkGenerator;
import org.bukkit.scheduler.BukkitRunnable;

import java.util.*;
import java.util.concurrent.CompletableFuture;

/** The one game world: an empty "void" world holding the dark lobby (with its rooms) and the 8 symmetric arena maps. */
public class ArenaWorld {

    static final int FLOOR_Y = 64, LOBBY_Y = 100, W = 70, D = 50;
    static final long LOBBY_TIME = 18000;
    static final String[] NAMES = {"Dust Town", "Neon Grid", "Warehouse", "Rooftops", "Frozen Fort", "Jungle Ruins", "Space Station", "Canyon"};
    /** the sky each map is played under (set per player, so the lobby can stay dark) */
    static final long[] TIMES = {12600, 18000, 4500, 13200, 22800, 6000, 18000, 11800};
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

    /** Lobby queue pads: x, z, team size. Every mode has a LEFT pad (red) and a RIGHT pad (blue); 1v1 is in the middle. */
    static final int[][] PADS = {{0, -38, 1},
            {-14, -38, 2}, {-26, -38, 3}, {-38, -38, 4},
            {14, -38, 2}, {26, -38, 3}, {38, -38, 4}};

    static class MapDef {
        String name;
        int idx, ox, oz;
        long time;
        final List<Location> spawnA = new ArrayList<>(), spawnB = new ArrayList<>();
        Location center;
        boolean busy;
        int minX, maxX, minZ, maxZ, minY, maxY;
    }

    static class VoidGen extends ChunkGenerator {
        @Override
        public Location getFixedSpawnLocation(World w, Random r) {
            return new Location(w, 0.5, LOBBY_Y + 1, 12.5);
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
        lobby = new Location(world, 0.5, LOBBY_Y + 1, 12.5, 180, 0);
        world.setSpawnLocation(lobby);
        world.setDifficulty(Difficulty.NORMAL);
        world.setStorm(false);
        world.setTime(18000);
        for (int i = 0; i < 8; i++) {
            MapDef m = new MapDef();
            m.idx = i;
            m.name = NAMES[i];
            m.time = TIMES[i];
            m.ox = 200 + 130 * (i % 4);
            m.oz = 200 + 110 * (i / 4);
            double zc = m.oz + D / 2.0;
            for (int k = 0; k < 4; k++) {
                m.spawnA.add(new Location(world, m.ox + 3.5, FLOOR_Y + 1, zc + (k - 1.5) * 5, -90, 0));
                m.spawnB.add(new Location(world, m.ox + W - 3.5, FLOOR_Y + 1, zc + (k - 1.5) * 5, 90, 0));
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
        pl.d.set("spawn", lobby);
        pl.d.set("arena.spawn-set", true);
        if (pl.d.getInt("arena.version", 0) < 2) {
            pl.getLogger().info("Building the dark lobby and 8 arena maps (this takes a minute)...");
            buildAll(null);
        }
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
            pl.d.set("arena.version", 2);
            pl.getLogger().info("Arena world ready.");
            if (who != null) who.sendMessage(Brineland.P + "The lobby and all 8 maps are built.");
            return;
        }
        Runnable next = () -> buildStep(idx + 1, who);
        if (idx == -1) {
            preload(-66, -66, 66, 66, () -> {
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
    /** A room with a floor, walls, roof and a doorway. wallSide: which wall has the doorway (N,S,E,W). */
    void room(int x1, int z1, int x2, int z2, int h, String floor, String neon, char doorSide) {
        final int Y = LOBBY_Y;
        fill(x1, Y - 2, z1, x2, Y - 1, z2, "stone_bricks");
        fill(x1, Y, z1, x2, Y, z2, floor);
        fill(x1 + 1, Y, z1 + 1, x2 - 1, Y, z1 + 1, neon);
        fill(x1 + 1, Y, z2 - 1, x2 - 1, Y, z2 - 1, neon);
        fill(x1 + 1, Y, z1 + 1, x1 + 1, Y, z2 - 1, neon);
        fill(x2 - 1, Y, z1 + 1, x2 - 1, Y, z2 - 1, neon);
        fill(x1, Y + 1, z1, x2, Y + h, z1, "black_concrete");
        fill(x1, Y + 1, z2, x2, Y + h, z2, "black_concrete");
        fill(x1, Y + 1, z1, x1, Y + h, z2, "black_concrete");
        fill(x2, Y + 1, z1, x2, Y + h, z2, "black_concrete");
        fill(x1, Y + h + 1, z1, x2, Y + h + 1, z2, "black_concrete");
        fill(x1, Y + h, z1, x2, Y + h, z1, neon);
        fill(x1, Y + h, z2, x2, Y + h, z2, neon);
        fill(x1, Y + h, z1, x1, Y + h, z2, neon);
        fill(x2, Y + h, z1, x2, Y + h, z2, neon);
        for (int x = x1 + 4; x < x2 - 2; x += 6)
            for (int z = z1 + 4; z < z2 - 2; z += 6) fill(x, Y + h, z, x, Y + h, z, "sea_lantern");
        int cx = (x1 + x2) / 2, cz = (z1 + z2) / 2;
        switch (doorSide) {
            case 'E': fill(x2, Y + 1, cz - 3, x2, Y + 5, cz + 3, "air"); fill(x2, Y + 6, cz - 3, x2, Y + 6, cz + 3, neon); break;
            case 'W': fill(x1, Y + 1, cz - 3, x1, Y + 5, cz + 3, "air"); fill(x1, Y + 6, cz - 3, x1, Y + 6, cz + 3, neon); break;
            case 'N': fill(cx - 3, Y + 1, z1, cx + 3, Y + 5, z1, "air"); fill(cx - 3, Y + 6, z1, cx + 3, Y + 6, z1, neon); break;
            default: fill(cx - 3, Y + 1, z2, cx + 3, Y + 5, z2, "air"); fill(cx - 3, Y + 6, z2, cx + 3, Y + 6, z2, neon); break;
        }
    }

    void buildLobby() {
        final int Y = LOBBY_Y;
        // ---- dark floor with checker tiles and neon lines
        fill(-64, Y - 3, -64, 64, Y - 1, 64, "deepslate_bricks");
        for (int tx = -60; tx < 60; tx += 5)
            for (int tz = -60; tz < 60; tz += 5)
                fill(tx, Y, tz, tx + 4, Y, tz + 4, ((tx / 5 + tz / 5) & 1) == 0 ? "polished_deepslate" : "deepslate_tiles");
        fill(-60, Y, 0, 60, Y, 0, "cyan_concrete");
        fill(0, Y, -60, 0, Y, 60, "cyan_concrete");
        for (int x = -55; x <= 55; x += 10)
            for (int z = -55; z <= 55; z += 10) fill(x, Y, z, x, Y, z, "sea_lantern");
        // ---- tall dark outer wall with glowing trim
        String wall = "black_concrete";
        fill(-64, Y, -64, 64, Y + 18, -64, wall);
        fill(-64, Y, 64, 64, Y + 18, 64, wall);
        fill(-64, Y, -64, -64, Y + 18, 64, wall);
        fill(64, Y, -64, 64, Y + 18, 64, wall);
        fill(-64, Y + 1, -64, 64, Y + 1, -64, "cyan_concrete");
        fill(-64, Y + 1, 64, 64, Y + 1, 64, "cyan_concrete");
        fill(-64, Y + 1, -64, -64, Y + 1, 64, "cyan_concrete");
        fill(64, Y + 1, -64, 64, Y + 1, 64, "cyan_concrete");
        fill(-64, Y + 17, -64, 64, Y + 18, -64, "magenta_concrete");
        fill(-64, Y + 17, 64, 64, Y + 18, 64, "magenta_concrete");
        fill(-64, Y + 17, -64, -64, Y + 18, 64, "magenta_concrete");
        fill(64, Y + 17, -64, 64, Y + 18, 64, "magenta_concrete");
        for (int i = -56; i <= 56; i += 8) {
            fill(i, Y + 7, -64, i + 3, Y + 12, -64, "black_stained_glass");
            fill(i, Y + 7, 64, i + 3, Y + 12, 64, "black_stained_glass");
            fill(-64, Y + 7, i, -64, Y + 12, i + 3, "black_stained_glass");
            fill(64, Y + 7, i, 64, Y + 12, i + 3, "black_stained_glass");
        }
        // ---- central hub: neon ring, monument, pillars
        fill(-16, Y, -16, 16, Y, 16, "polished_blackstone");
        fill(-16, Y, -16, 16, Y, -16, "magenta_concrete");
        fill(-16, Y, 16, 16, Y, 16, "magenta_concrete");
        fill(-16, Y, -16, -16, Y, 16, "magenta_concrete");
        fill(16, Y, -16, 16, Y, 16, "magenta_concrete");
        fill(-12, Y, -12, 12, Y, 12, "gilded_blackstone");
        fill(-11, Y, -11, 11, Y, 11, "polished_blackstone");
        fill(-3, Y, -3, 3, Y, 3, "chiseled_polished_blackstone");
        fill(-2, Y + 1, -2, 2, Y + 1, 2, "black_concrete");
        fill(-1, Y + 2, -1, 1, Y + 9, 1, "black_concrete");
        fill(0, Y + 2, 0, 0, Y + 9, 0, "cyan_concrete");
        fill(-1, Y + 10, -1, 1, Y + 10, 1, "sea_lantern");
        fill(0, Y + 11, 0, 0, Y + 14, 0, "end_rod[facing=up]");
        fill(-2, Y + 1, 0, -2, Y + 3, 0, "magenta_concrete");
        fill(2, Y + 1, 0, 2, Y + 3, 0, "magenta_concrete");
        fill(0, Y + 1, -2, 0, Y + 3, -2, "magenta_concrete");
        fill(0, Y + 1, 2, 0, Y + 3, 2, "magenta_concrete");
        for (int sx = -1; sx <= 1; sx += 2)
            for (int sz = -1; sz <= 1; sz += 2) {
                int px = sx * 13, pz = sz * 13;
                fill(px, Y + 1, pz, px, Y + 9, pz, "polished_blackstone");
                fill(px, Y + 3, pz, px, Y + 3, pz, "cyan_concrete");
                fill(px, Y + 6, pz, px, Y + 6, pz, "cyan_concrete");
                fill(px, Y + 10, pz, px, Y + 10, pz, "sea_lantern");
            }
        // ---- WEAPONS ROOM (west) red
        room(-60, -15, -32, 15, 9, "polished_blackstone", "red_concrete", 'E');
        fill(-56, Y + 1, -4, -56, Y + 2, 4, "dark_oak_planks");
        fill(-55, Y + 1, -4, -55, Y + 1, 4, "dark_oak_planks");
        fill(-55, Y + 2, -4, -55, Y + 2, 4, "dark_oak_slab[type=bottom]");
        fill(-59, Y + 1, -13, -59, Y + 6, 13, "iron_bars[north=true,south=true]");
        fill(-60, Y + 1, -13, -60, Y + 6, 13, "red_concrete");
        for (int z = -12; z <= 12; z += 6) fill(-58, Y + 1, z, -58, Y + 2, z, "polished_blackstone");
        for (int z = -12; z <= 12; z += 6) fill(-58, Y + 3, z, -58, Y + 3, z, "sea_lantern");
        fill(-55, Y + 3, -2, -55, Y + 5, 2, "black_concrete");
        sign(-54, Y + 4, 0, "east", "", "WEAPONS", "buy guns here", "");
        // ---- SKINS ROOM (east) magenta
        room(32, -15, 60, 15, 9, "polished_blackstone", "magenta_concrete", 'W');
        fill(56, Y + 1, -4, 56, Y + 2, 4, "dark_oak_planks");
        fill(55, Y + 1, -4, 55, Y + 1, 4, "dark_oak_planks");
        fill(55, Y + 2, -4, 55, Y + 2, 4, "dark_oak_slab[type=bottom]");
        fill(60, Y + 1, -13, 60, Y + 6, 13, "magenta_concrete");
        fill(59, Y + 1, -13, 59, Y + 6, 13, "tinted_glass");
        for (int z = -12; z <= 12; z += 6) fill(58, Y + 1, z, 58, Y + 3, z, "amethyst_block");
        for (int z = -12; z <= 12; z += 6) fill(58, Y + 4, z, 58, Y + 4, z, "sea_lantern");
        fill(55, Y + 3, -2, 55, Y + 5, 2, "black_concrete");
        sign(54, Y + 4, 0, "west", "", "SKINS", "paint your guns", "");
        // ---- ACCESSORY ROOM (south) gold / pink
        room(-15, 32, 15, 60, 9, "polished_blackstone", "pink_concrete", 'N');
        fill(-4, Y + 1, 56, 4, Y + 2, 56, "dark_oak_planks");
        fill(-4, Y + 1, 55, 4, Y + 1, 55, "dark_oak_planks");
        fill(-4, Y + 2, 55, 4, Y + 2, 55, "dark_oak_slab[type=bottom]");
        fill(-13, Y + 1, 60, 13, Y + 6, 60, "pink_concrete");
        for (int x = -12; x <= 12; x += 6) {
            fill(x, Y + 1, 40, x, Y + 2, 40, "oak_fence");
            fill(x - 1, Y + 3, 40, x + 1, Y + 3, 40, "jungle_planks");
            fill(x, Y + 4, 40, x, Y + 4, 40, "sea_lantern");
        }
        fill(-2, Y + 3, 55, 2, Y + 5, 55, "black_concrete");
        sign(0, Y + 4, 54, "north", "", "ACCESSORIES", "parrots & particles", "");
        // ---- QUEUE HALL (north) cyan: stage + pads
        fill(-58, Y - 2, -58, 58, Y - 1, -24, "stone_bricks");
        fill(-58, Y + 1, -58, 58, Y + 14, -58, "black_concrete");
        fill(-58, Y + 1, -58, -58, Y + 14, -24, "black_concrete");
        fill(58, Y + 1, -58, 58, Y + 14, -24, "black_concrete");
        fill(-58, Y + 14, -58, 58, Y + 15, -58, "cyan_concrete");
        fill(-58, Y + 14, -58, -58, Y + 15, -24, "cyan_concrete");
        fill(58, Y + 14, -58, 58, Y + 15, -24, "cyan_concrete");
        fill(-58, Y + 1, -58, 58, Y + 1, -58, "magenta_concrete");
        for (int x = -56; x <= 56; x += 14) {
            fill(x, Y + 1, -24, x, Y + 10, -24, "polished_blackstone");
            fill(x, Y + 5, -24, x, Y + 5, -24, "cyan_concrete");
            fill(x, Y + 11, -24, x, Y + 11, -24, "sea_lantern");
        }
        fill(-58, Y, -24, 58, Y, -24, "cyan_concrete");
        fill(-14, Y, -56, 14, Y, -49, "black_concrete");
        fill(-14, Y + 1, -57, 14, Y + 4, -56, "black_concrete");
        fill(-14, Y + 1, -56, 14, Y + 1, -56, "cyan_concrete");
        fill(-14, Y + 1, -49, 14, Y + 1, -49, "magenta_concrete");
        fill(-14, Y + 1, -56, -14, Y + 1, -49, "magenta_concrete");
        fill(14, Y + 1, -56, 14, Y + 1, -49, "magenta_concrete");
        sign(-7, Y + 3, -55, "south", "MAP", "SELECTOR", "", "");
        sign(0, Y + 3, -55, "south", "FIND", "A MATCH", "", "");
        sign(8, Y + 3, -55, "south", "PRACTICE", "vs BOTS", "", "");
        for (int[] p : PADS) {
            boolean left = p[0] < 0, mid = p[0] == 0;
            String border = mid ? "lime_concrete" : left ? "red_concrete" : "blue_concrete";
            String inner = mid ? "white_concrete" : "light_gray_concrete";
            fill(p[0] - 2, Y, p[1] - 2, p[0] + 2, Y, p[1] + 2, border);
            fill(p[0] - 1, Y, p[1] - 1, p[0] + 1, Y, p[1] + 1, inner);
            fill(p[0], Y, p[1], p[0], Y, p[1], "sea_lantern");
            fill(p[0] - 2, Y + 1, p[1] - 4, p[0] + 2, Y + 4, p[1] - 4, "black_concrete");
            fill(p[0] - 2, Y + 5, p[1] - 4, p[0] + 2, Y + 5, p[1] - 4, border);
            sign(p[0], Y + 3, p[1] - 3, "south", p[2] + " v " + p[2], mid ? "SOLO" : left ? "LEFT SIDE" : "RIGHT SIDE", "step on the pad", "");
        }
        // lobby spawn marker
        fill(-2, Y, 11, 2, Y, 14, "cyan_concrete");
        fill(-1, Y, 12, 1, Y, 13, "white_concrete");
    }

    void createLobbyNpcs() {
        for (int id : pl.d.getIntegerList("arena.npcs")) {
            Npcs.Npc old = npcs.npcs.get(id);
            if (old != null) npcs.delete(old);
        }
        List<Integer> ids = new ArrayList<>();
        Object[][] defs = {
                {"&6&lWeapon Dealer", -57.5, 0.5, 270.0f, "shop weapons"},
                {"&d&lSkin Dealer", 57.5, 0.5, 90.0f, "shop skins"},
                {"&e&lAccessory Dealer", 0.5, 58.5, 180.0f, "accessories"},
                {"&c&lMatchmaker", 0.5, -53.5, 0.0f, "queue"},
                {"&a&lMap Selector", -7.5, -53.5, 0.0f, "maps"},
                {"&b&lPractice Coach", 8.5, -53.5, 0.0f, "practice"}};
        for (Object[] df : defs) {
            Location l = new Location(world, (double) df[1], LOBBY_Y + 1, (double) df[2], (float) df[3], 0);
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
        l.f(-3, 0, -3, W + 2, 28, D + 2, "air");
        l.f(0, -2, 0, W - 1, -1, D - 1, "stone");
        for (int tx = 0; tx < W; tx += 5)
            for (int tz = 0; tz < D; tz += 5)
                l.f(tx, 0, tz, Math.min(tx + 4, W - 1), 0, Math.min(tz + 4, D - 1), ((tx / 5 + tz / 5) & 1) == 0 ? floor : alt);
        // outer walls with a glowing trim
        l.f(0, 1, 0, W - 1, 12, 0, wall);
        l.f(0, 1, D - 1, W - 1, 12, D - 1, wall);
        l.f(0, 1, 0, 0, 12, D - 1, wall);
        l.f(W - 1, 1, 0, W - 1, 12, D - 1, wall);
        l.f(0, 12, 0, W - 1, 12, 0, light);
        l.f(0, 12, D - 1, W - 1, 12, D - 1, light);
        l.f(0, 12, 0, 0, 12, D - 1, light);
        l.f(W - 1, 12, 0, W - 1, 12, D - 1, light);
        for (int x = 8; x < W; x += 12) {
            l.f(x, 6, 0, x, 8, 0, light);
            l.f(x, 6, D - 1, x, 8, D - 1, light);
        }
        for (int z = 8; z < D; z += 12) {
            l.f(0, 6, z, 0, 8, z, light);
            l.f(W - 1, 6, z, W - 1, 8, z, light);
        }
        // spawn pads with gate posts
        l.fm(1, 0, D / 2 - 10, 7, 0, D / 2 + 9, acc.contains("glass") ? "light_blue_concrete" : acc);
        l.fm(8, 1, D / 2 - 10, 8, 5, D / 2 - 10, wall);
        l.fm(8, 1, D / 2 + 9, 8, 5, D / 2 + 9, wall);
        l.fm(8, 6, D / 2 - 10, 8, 6, D / 2 - 10, light);
        l.fm(8, 6, D / 2 + 9, 8, 6, D / 2 + 9, light);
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
        int cx = W / 2, cz = D / 2;
        centerPiece(l, m.idx, cx, cz, floor, alt, wall, c1, c2, light, acc);
        decor(l, m.idx, cx, cz, floor, alt, wall, c1, c2, light, acc);
    }

    void centerPiece(L l, int idx, int cx, int cz, String floor, String alt, String wall, String c1, String c2, String light, String acc) {
        switch (idx) {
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
                l.f(cx - 6, 4, cz - 4, cx + 5, 4, cz - 4, acc);
                l.f(cx - 6, 4, cz + 3, cx + 5, 4, cz + 3, acc);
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
                l.f(cx - 9, 3, cz - 6, cx + 8, 3, cz - 6, acc);
                l.f(cx - 9, 3, cz + 5, cx + 8, 3, cz + 5, acc);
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
                l.f(cx - 1, 4, cz - 1, cx, 6, cz, "iron_block");
                l.f(cx - 1, 7, cz - 1, cx, 7, cz, light);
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
                l.f(cx - 7, 4, cz - 5, cx + 6, 4, cz + 4, "spruce_planks");
                break;
            case 5: // stepped temple
                for (int s = 0; s < 4; s++) l.f(cx - 8 + s * 2, 1 + s, cz - 6 + s * 2, cx + 7 - s * 2, 1 + s, cz + 5 - s * 2, s % 2 == 0 ? c1 : c2);
                l.f(cx - 1, 5, cz - 1, cx, 5, cz, light);
                l.f(cx - 8, 1, cz - 1, cx - 7, 1, cz, "air");
                l.f(cx - 6, 2, cz - 4, cx - 6, 5, cz - 4, "jungle_log");
                l.f(cx + 5, 2, cz + 3, cx + 5, 5, cz + 3, "jungle_log");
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
                l.f(cx - 4, 6, cz - 4, cx + 3, 6, cz + 3, "light_blue_concrete");
                break;
            default: // canyon trench with bridges
                l.f(cx - 5, -6, 0, cx + 4, 0, D - 1, "air");
                l.f(cx - 5, -7, 0, cx + 4, -7, D - 1, alt);
                for (int z = cz - 14; z <= cz + 14; z += 14) {
                    l.f(cx - 5, 0, z - 1, cx + 4, 0, z + 1, c1);
                    l.f(cx - 5, 1, z - 1, cx + 4, 1, z - 1, "oak_fence");
                    l.f(cx - 5, 1, z + 1, cx + 4, 1, z + 1, "oak_fence");
                }
                for (int i = 0; i < 6; i++) l.fm(cx - 5, -6, 2 + i, cx - 4, -6 + i, 2 + i, c2);
                l.f(cx - 5, 1, cz - 1, cx - 5, 3, cz, c2);
                l.f(cx + 4, 1, cz - 1, cx + 4, 3, cz, c2);
                break;
        }
    }

    /** extra theme details; everything is mirrored so both teams get the same map */
    void decor(L l, int idx, int cx, int cz, String floor, String alt, String wall, String c1, String c2, String light, String acc) {
        switch (idx) {
            case 0: // Dust Town: cacti, hay, barrels, wagons
                for (int i = 0; i < 4; i++) {
                    int x = 30 + i * 2, z = 4 + i * 11;
                    l.fm(x, 0, z, x, 0, z, "sand");
                    l.fm(x, 1, z, x, 2 + (i & 1), z, "cactus");
                }
                l.fm(12, 1, 6, 13, 1, 6, "hay_block");
                l.fm(12, 2, 6, 12, 2, 6, "hay_block");
                l.fm(14, 1, D - 9, 14, 2, D - 9, "barrel[facing=up]");
                l.fm(16, 1, D - 9, 16, 1, D - 9, "barrel[facing=up]");
                l.fm(20, 1, 18, 23, 1, 19, "spruce_planks");
                l.fm(20, 2, 18, 23, 2, 18, "oak_fence");
                l.fm(20, 2, 19, 23, 2, 19, "oak_fence");
                l.fm(21, 2, 18, 22, 2, 19, "hay_block");
                l.fm(26, 1, 40, 26, 3, 40, "oak_fence");
                l.fm(26, 4, 40, 26, 4, 40, "lantern[hanging=false]");
                break;
            case 1: // Neon Grid: glowing lines, arches, pylons, wall panels
                l.f(8, 0, cz, W - 9, 0, cz, "cyan_concrete");
                l.f(cx, 0, 2, cx, 0, D - 3, "magenta_concrete");
                l.fm(10, 0, 2, 10, 0, D - 3, "cyan_concrete");
                for (int z = 12; z <= 36; z += 24) {
                    l.fm(20, 1, z, 20, 7, z, c1);
                    l.fm(20, 1, z + 5, 20, 7, z + 5, c1);
                    l.fm(20, 8, z, 20, 8, z + 5, "sea_lantern");
                }
                l.f(1, 5, 1, W - 2, 6, 1, "cyan_stained_glass");
                l.f(1, 5, D - 2, W - 2, 6, D - 2, "cyan_stained_glass");
                l.fm(30, 1, 8, 30, 4, 8, "light_blue_stained_glass");
                l.fm(30, 1, 8, 30, 1, 8, "sea_lantern");
                break;
            case 2: // Warehouse: hazard stripes, shelves, catwalk, crates
                for (int x = 6; x < W - 6; x += 2) l.f(x, 0, 1, x, 0, 1, (x / 2) % 2 == 0 ? "yellow_concrete" : "black_concrete");
                l.f(6, 4, 1, W - 7, 4, 3, "smooth_stone_slab[type=bottom]");
                l.f(6, 5, 1, W - 7, 5, 1, "iron_bars[east=true,west=true]");
                l.f(6, 5, 3, W - 7, 5, 3, "iron_bars[east=true,west=true]");
                l.f(5, 1, 2, 5, 1, 3, c1);
                l.f(5, 2, 2, 5, 2, 3, c1);
                l.f(5, 3, 2, 5, 3, 3, c1);
                l.f(W - 6, 1, 2, W - 6, 3, 3, c1);
                l.fm(13, 1, 9, 18, 3, 9, "bookshelf");
                l.fm(14, 1, 11, 14, 2, 11, "barrel[facing=up]");
                l.fm(16, 1, 11, 17, 1, 11, "barrel[facing=up]");
                l.f(1, 8, 1, 1, 10, D - 2, "yellow_concrete");
                l.f(W - 2, 8, 1, W - 2, 10, D - 2, "yellow_concrete");
                break;
            case 3: // Rooftops: skyline windows, AC units, antennas, tanks
                for (int x = 4; x < W - 3; x += 6) {
                    l.f(x, 4, 0, x + 1, 9, 0, "yellow_stained_glass");
                    l.f(x, 4, D - 1, x + 1, 9, D - 1, "yellow_stained_glass");
                }
                l.fm(14, 1, 14, 15, 2, 15, "iron_block");
                l.fm(14, 3, 14, 15, 3, 15, "iron_trapdoor[facing=north,half=bottom,open=false]");
                l.fm(22, 1, 30, 22, 6, 30, "end_rod[facing=up]");
                l.fm(18, 1, 38, 19, 3, 39, "barrel[facing=up]");
                l.fm(26, 1, 6, 26, 2, 6, c2);
                break;
            case 4: // Frozen Fort: ice spikes, snow, campfire
                for (int i = 0; i < 5; i++) {
                    int x = 13 + (i * 5) % 17, z = 5 + i * 8;
                    l.fm(x, 1, z, x, 4, z, "packed_ice");
                    l.fm(x, 5, z, x, 6, z, "blue_ice");
                }
                l.fm(24, 1, 22, 24, 1, 22, "campfire[lit=true]");
                l.fm(22, 1, 22, 22, 1, 22, "spruce_log");
                l.fm(26, 1, 22, 26, 1, 22, "spruce_log");
                l.fm(15, 1, 30, 17, 1, 31, "snow[layers=3]");
                l.fm(28, 1, 10, 30, 1, 11, "snow[layers=2]");
                break;
            case 5: // Jungle Ruins: leaf canopies, moss, lanterns
                for (int i = 0; i < 3; i++) {
                    int x = 14 + i * 6, z = 8 + i * 14;
                    l.fm(x, 1, z, x, 7, z, "jungle_log");
                    l.fm(x - 1, 8, z - 1, x + 1, 8, z + 1, "jungle_leaves[persistent=true]");
                    l.fm(x, 9, z, x, 9, z, "jungle_leaves[persistent=true]");
                }
                l.fm(12, 1, 20, 18, 1, 22, "moss_carpet");
                l.fm(24, 1, 5, 28, 1, 8, "moss_carpet");
                l.fm(20, 1, 36, 20, 3, 36, "mossy_cobblestone");
                l.fm(20, 4, 36, 20, 4, 36, "lantern[hanging=false]");
                break;
            case 6: // Space Station: panoramic windows, consoles, light strips
                l.f(1, 4, 0, W - 2, 10, 0, "light_blue_stained_glass");
                l.f(1, 4, D - 1, W - 2, 10, D - 1, "light_blue_stained_glass");
                l.f(1, 0, cz, W - 2, 0, cz, "light_blue_concrete");
                l.fm(16, 1, 12, 17, 1, 12, "iron_block");
                l.fm(16, 2, 12, 17, 2, 12, "light_blue_stained_glass");
                l.fm(25, 1, 30, 25, 1, 30, "lectern[facing=north]");
                l.fm(26, 1, 30, 26, 1, 30, "sea_lantern");
                l.fm(12, 0, 4, 12, 0, D - 5, "light_blue_concrete");
                break;
            default: // Canyon: mesa pillars, cacti, rocks
                String[] bands = {"red_terracotta", "orange_terracotta", "yellow_terracotta", "white_terracotta", "terracotta"};
                for (int i = 0; i < 4; i++) {
                    int x = 12 + i * 4, z = 5 + i * 10;
                    for (int y = 1; y <= 9; y++) l.fm(x, y, z, x + 1, y, z + 1, bands[y % bands.length]);
                }
                l.fm(30, 0, 40, 30, 0, 40, "sand");
                l.fm(30, 1, 40, 30, 3, 40, "cactus");
                l.fm(34, 1, 10, 36, 2, 11, c1);
                l.fm(18, 1, 30, 18, 1, 30, "dead_bush");
                break;
        }
    }
}
