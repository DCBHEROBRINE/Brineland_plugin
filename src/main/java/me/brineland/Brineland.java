package me.brineland;

import org.bukkit.*;
import org.bukkit.ban.ProfileBanList;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.CreatureSpawner;
import org.bukkit.command.*;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.entity.*;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.*;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public class Brineland extends JavaPlugin implements Listener, TabCompleter {

    static final String P = ChatColor.AQUA + "[Brineland] " + ChatColor.GRAY;
    static final String[] MOBS = {"ZOMBIE", "SKELETON", "CREEPER", "SPIDER", "CAVE_SPIDER", "ENDERMAN", "BLAZE",
            "WITCH", "SLIME", "MAGMA_CUBE", "PIG", "COW", "SHEEP", "CHICKEN", "VILLAGER", "IRON_GOLEM",
            "ZOMBIFIED_PIGLIN", "WITHER_SKELETON", "GUARDIAN", "HORSE"};
    static final String[] TREES = {"tree", "redwood", "jungle", "darkoak"};
    static final String[] SAPS = {"OAK_SAPLING", "SPRUCE_SAPLING", "JUNGLE_SAPLING", "DARK_OAK_SAPLING"};
    static final Set<String> CONSOLE_OK = Set.of("kick", "mute", "tempban", "jail", "broadcast", "gc", "msg",
            "heal", "feed", "fly", "god", "gamemode", "status");

    static class Gui implements InventoryHolder {
        String type;
        Location loc;
        List<String> opts;
        Inventory inv;

        public Inventory getInventory() {
            return inv;
        }
    }

    private File file;
    YamlConfiguration d;
    private final long start = System.currentTimeMillis();
    Extras extras;
    Auth auth;
    Data data;
    Guns guns;
    Armory armory;
    ArenaWorld arenaWorld;
    Arena arena;
    final Map<UUID, UUID> lastMsg = new HashMap<>();
    Pov pov;
    private final Map<UUID, Location> back = new HashMap<>();
    private final Map<UUID, UUID> tpa = new HashMap<>();
    private final Map<UUID, Long> mutes = new ConcurrentHashMap<>();
    private final Set<UUID> god = new HashSet<>();
    private final Set<UUID> afk = ConcurrentHashMap.newKeySet();

    // ------------------------------------------------------------ setup
    @Override
    public void onEnable() {
        saveDefaultConfig();
        getDataFolder().mkdirs();
        file = new File(getDataFolder(), "data.yml");
        d = YamlConfiguration.loadConfiguration(file);
        ConfigurationSection ms = d.getConfigurationSection("mutes");
        if (ms != null) for (String u : ms.getKeys(false)) mutes.put(UUID.fromString(u), d.getLong("mutes." + u));
        for (String name : getDescription().getCommands().keySet()) {
            PluginCommand pc = getCommand(name);
            if (pc != null) {
                pc.setExecutor(this);
                pc.setTabCompleter(this);
            }
        }
        Bukkit.getPluginManager().registerEvents(this, this);
        new Cosmetics(this); // skin changer + capes
        Npcs npcs = new Npcs(this); // NPCs
        npcs.shops = new Shops(this, npcs); // shopkeepers
        Settings settings = new Settings(this); // /settings, /cam
        extras = new Extras(this, settings); // rtp, sit, lay, fun, chunk loader, sleep, home GUI
        pov = new Pov(this, settings); // /pov second camera
        new AntiCheat(this, settings); // anti-cheat
        auth = new Auth(this, settings); // login system
        data = new Data(this); // coins, skins, stats
        guns = new Guns(this); // guns
        armory = new Armory(this); // shop GUI
        arenaWorld = new ArenaWorld(this, npcs); // lobby + 8 maps
        arena = new Arena(this); // matchmaking
        new ResourcePack(this); // resource pack
        Bukkit.getScheduler().runTaskTimer(this, this::tick, 20, 20);
        Bukkit.getScheduler().runTaskTimer(this, this::save, 6000, 6000);
    }

    @Override
    public void onDisable() {
        if (guns != null) for (Player pp : Bukkit.getOnlinePlayers()) guns.syncDurability(pp);
        if (data != null) data.save();
        if (pov != null) pov.stopAll();
        save();
    }

    void save() {
        try {
            d.save(file);
        } catch (IOException e) {
            getLogger().warning("Could not save data.yml: " + e.getMessage());
        }
    }

    // runs every second: playtime + jail handling
    void tick() {
        long now = System.currentTimeMillis();
        mutes.entrySet().removeIf(en -> { // purge expired mutes from memory AND data.yml
            if (now <= en.getValue()) return false;
            d.set("mutes." + en.getKey(), null);
            return true;
        });
        for (Player p : Bukkit.getOnlinePlayers()) {
            String u = p.getUniqueId().toString();
            d.set("play." + u, d.getLong("play." + u) + 1);
            String jp = "jailed." + u;
            if (!d.contains(jp)) continue;
            long until = d.getLong(jp + ".until");
            if (until > 0 && now > until) {
                d.set(jp, null);
                p.teleport(spawnLoc());
                say(p, "You have been released from jail.");
            } else {
                Location j = (Location) d.get("jails." + d.getString(jp + ".jail"));
                if (j != null && j.getWorld() != null && (!p.getWorld().equals(j.getWorld()) || p.getLocation().distance(j) > 5))
                    p.teleport(j);
            }
        }
    }

    // ------------------------------------------------------------ helpers
    void say(CommandSender s, String m) {
        s.sendMessage(P + m);
    }

    String k(String s) {
        return s.toLowerCase().replaceAll("[^a-z0-9_-]", "");
    }

    String join(String[] a, int from) {
        return a.length > from ? String.join(" ", Arrays.copyOfRange(a, from, a.length)) : "";
    }

    int num(String s, int def) {
        try {
            return Integer.parseInt(s);
        } catch (Exception e) {
            return def;
        }
    }

    long dur(String s) {
        if (!s.matches("\\d+[smhdw]")) return -1;
        long n = Long.parseLong(s.substring(0, s.length() - 1));
        switch (s.charAt(s.length() - 1)) {
            case 's': return n * 1000;
            case 'm': return n * 60000;
            case 'h': return n * 3600000;
            case 'd': return n * 86400000;
            default: return n * 604800000;
        }
    }

    String hms(long sec) {
        return String.format("%dh %dm %ds", sec / 3600, sec % 3600 / 60, sec % 60);
    }

    Location spawnLoc() {
        Location s = (Location) d.get("spawn");
        return s != null ? s : Bukkit.getWorlds().get(0).getSpawnLocation();
    }

    Player t(CommandSender s, String[] a, int i) {
        if (a.length > i) {
            Player x = Bukkit.getPlayerExact(a[i]);
            if (x == null) say(s, "Player not found.");
            return x;
        }
        if (s instanceof Player) return (Player) s;
        say(s, "Specify a player.");
        return null;
    }

    String keys(String path) {
        ConfigurationSection c = d.getConfigurationSection(path);
        return c == null || c.getKeys(false).isEmpty() ? "none" : String.join(", ", c.getKeys(false));
    }

    boolean isMuted(UUID id) {
        Long e = mutes.get(id);
        if (e == null) return false;
        if (System.currentTimeMillis() > e) {
            mutes.remove(id);
            return false;
        }
        return true;
    }

    GameMode gm(String s) {
        switch (s.toLowerCase()) {
            case "s": case "0": case "survival": return GameMode.SURVIVAL;
            case "c": case "1": case "creative": return GameMode.CREATIVE;
            case "a": case "2": case "adventure": return GameMode.ADVENTURE;
            case "sp": case "3": case "spectator": return GameMode.SPECTATOR;
            default: return null;
        }
    }

    TreeType tree(String s) {
        switch (s.toLowerCase()) {
            case "tree": return TreeType.BIG_TREE;
            case "redwood": return TreeType.TALL_REDWOOD;
            case "jungle": return TreeType.JUNGLE;
            case "darkoak": return TreeType.DARK_OAK;
            default: return null;
        }
    }

    void setSpawner(Block b, EntityType type, int sec) {
        CreatureSpawner cs = (CreatureSpawner) b.getState();
        cs.setSpawnedType(type);
        if (sec > 0) {
            cs.setMinSpawnDelay(1);
            cs.setMaxSpawnDelay(sec * 20);
            cs.setMinSpawnDelay(sec * 20);
            cs.setDelay(sec * 20);
        }
        cs.update();
    }

    void plant(Player p, Location l, TreeType tt) {
        boolean ok = l.getWorld().generateTree(l, tt);
        say(p, ok ? "Tree grown." : "Could not grow a tree there (needs room above the ground).");
    }

    void gui(Player p, String type, String title, Location loc, String[] opts) {
        Gui g = new Gui();
        g.type = type;
        g.loc = loc;
        g.opts = Arrays.asList(opts);
        g.inv = Bukkit.createInventory(g, 27, title);
        for (int i = 0; i < opts.length; i++) {
            String mat = type.equals("spawner") ? opts[i] + "_SPAWN_EGG" : SAPS[i];
            Material m = Material.matchMaterial(mat);
            ItemStack it = new ItemStack(m != null ? m : Material.PAPER);
            ItemMeta im = it.getItemMeta();
            im.setDisplayName(ChatColor.AQUA + opts[i].toLowerCase().replace('_', ' '));
            it.setItemMeta(im);
            g.inv.setItem(i, it);
        }
        p.openInventory(g.inv);
    }

    // ------------------------------------------------------------ commands
    @Override
    public boolean onCommand(CommandSender s, Command c, String label, String[] a) {
        String n = c.getName().toLowerCase();
        Player p = s instanceof Player ? (Player) s : null;
        if (p == null && !CONSOLE_OK.contains(n)) {
            say(s, "Players only.");
            return true;
        }
        switch (n) {
            // ---------- homes / warps / teleport
            case "sethome": {
                String h = a.length > 0 ? k(a[0]) : "home";
                d.set("homes." + p.getUniqueId() + "." + h, p.getLocation());
                say(p, "Home '" + h + "' set.");
                break;
            }
            case "home": {
                if (a.length == 0 && extras != null) {
                    extras.openHomes(p);
                    break;
                }
                String h = a.length > 0 ? k(a[0]) : "home";
                Location x = (Location) d.get("homes." + p.getUniqueId() + "." + h);
                if (x == null) {
                    say(p, "No such home. Your homes: " + keys("homes." + p.getUniqueId()));
                    break;
                }
                p.teleport(x);
                say(p, "Teleported to home '" + h + "'.");
                break;
            }
            case "delhome": {
                if (a.length < 1) return false;
                String u = p.getUniqueId().toString(), h = k(a[0]);
                if (a[0].contains(":")) {
                    if (!p.hasPermission("brineland.admin")) {
                        say(p, "No permission.");
                        break;
                    }
                    String[] x = a[0].split(":", 2);
                    u = Bukkit.getOfflinePlayer(x[0]).getUniqueId().toString();
                    h = k(x[1]);
                }
                if (!d.contains("homes." + u + "." + h)) {
                    say(p, "Home not found.");
                    break;
                }
                d.set("homes." + u + "." + h, null);
                say(p, "Home deleted.");
                break;
            }
            case "setwarp": {
                if (a.length < 1) return false;
                d.set("warps." + k(a[0]), p.getLocation());
                say(p, "Warp '" + k(a[0]) + "' set.");
                break;
            }
            case "warp": {
                if (a.length < 1) {
                    say(p, "Warps: " + keys("warps"));
                    break;
                }
                Location x = (Location) d.get("warps." + k(a[0]));
                if (x == null) {
                    say(p, "No such warp. Warps: " + keys("warps"));
                    break;
                }
                p.teleport(x);
                say(p, "Warped to " + k(a[0]) + ".");
                break;
            }
            case "delwarp": {
                if (a.length < 1) return false;
                if (!d.contains("warps." + k(a[0]))) {
                    say(p, "No such warp.");
                    break;
                }
                d.set("warps." + k(a[0]), null);
                say(p, "Warp deleted.");
                break;
            }
            case "tpa": {
                if (a.length < 1) return false;
                Player x = t(s, a, 0);
                if (x == null) break;
                if (x == p) {
                    say(p, "You can't teleport to yourself.");
                    break;
                }
                tpa.put(x.getUniqueId(), p.getUniqueId());
                say(p, "Request sent to " + x.getName() + ".");
                say(x, p.getName() + " wants to teleport to you. Type /tpaccept (expires in 60s).");
                Bukkit.getScheduler().runTaskLater(this, () -> tpa.remove(x.getUniqueId(), p.getUniqueId()), 1200);
                break;
            }
            case "tpaccept": {
                UUID r = tpa.remove(p.getUniqueId());
                Player x = r == null ? null : Bukkit.getPlayer(r);
                if (x == null) {
                    say(p, "No pending request.");
                    break;
                }
                x.teleport(p.getLocation());
                say(p, "Request accepted.");
                say(x, "Teleporting...");
                break;
            }
            case "tp":
            case "tpo": {
                if (a.length < 1) return false;
                Player x = t(s, a, 0);
                if (x == null) break;
                p.teleport(x.getLocation());
                say(p, "Teleported to " + x.getName() + ".");
                break;
            }
            case "tphere": {
                if (a.length < 1) return false;
                Player x = t(s, a, 0);
                if (x == null) break;
                x.teleport(p.getLocation());
                say(p, "Pulled " + x.getName() + " to you.");
                break;
            }
            case "back": {
                if (a.length > 0 && !s.hasPermission("brineland.admin")) {
                    say(s, "No permission.");
                    break;
                }
                Player x = t(s, a, 0);
                if (x == null) break;
                Location b = back.get(x.getUniqueId());
                if (b == null) {
                    say(s, "No previous location.");
                    break;
                }
                x.teleport(b);
                say(x, "Returned to your previous location.");
                break;
            }
            case "setspawn": {
                d.set("spawn", p.getLocation());
                p.getWorld().setSpawnLocation(p.getLocation());
                say(p, "Spawn set.");
                break;
            }
            case "spawn": {
                p.teleport(spawnLoc());
                say(p, "Teleported to spawn.");
                break;
            }

            // ---------- kits
            case "kit": {
                if (a.length < 1) {
                    say(p, "Kits: " + keys("kits"));
                    break;
                }
                String kn = k(a[0]);
                if (!d.contains("kits." + kn)) {
                    say(p, "No such kit. Kits: " + keys("kits"));
                    break;
                }
                String cp = "kitcd." + p.getUniqueId() + "." + kn;
                long left = d.getLong(cp) - System.currentTimeMillis();
                if (left > 0 && !p.hasPermission("brineland.admin")) {
                    say(p, "You can claim this kit again in " + hms(left / 1000) + ".");
                    break;
                }
                List<?> items = d.getList("kits." + kn + ".items");
                if (items != null) for (Object o : items)
                    if (o instanceof ItemStack)
                        p.getInventory().addItem((ItemStack) o).values()
                                .forEach(i -> p.getWorld().dropItemNaturally(p.getLocation(), i));
                d.set(cp, System.currentTimeMillis() + d.getLong("kits." + kn + ".delay") * 1000);
                say(p, "Kit '" + kn + "' claimed.");
                break;
            }
            case "createkit": {
                if (a.length < 2) return false;
                long dl;
                try {
                    dl = Long.parseLong(a[1]);
                } catch (Exception e) {
                    return false;
                }
                List<ItemStack> it = new ArrayList<>();
                for (ItemStack i : p.getInventory().getStorageContents()) if (i != null) it.add(i);
                if (it.isEmpty()) {
                    say(p, "Put the kit items in your inventory first.");
                    break;
                }
                d.set("kits." + k(a[0]) + ".items", it);
                d.set("kits." + k(a[0]) + ".delay", dl);
                say(p, "Kit '" + k(a[0]) + "' created from your inventory (delay " + dl + "s).");
                break;
            }
            case "delkit": {
                if (a.length < 1) return false;
                if (!d.contains("kits." + k(a[0]))) {
                    say(p, "No such kit.");
                    break;
                }
                d.set("kits." + k(a[0]), null);
                say(p, "Kit deleted.");
                break;
            }

            // ---------- moderation
            case "kick": {
                if (a.length < 1) return false;
                Player x = t(s, a, 0);
                if (x == null) break;
                String r = a.length > 1 ? join(a, 1) : "Kicked by an operator.";
                x.kickPlayer(r);
                say(s, "Kicked " + x.getName() + ".");
                break;
            }
            case "mute": {
                if (a.length < 1) return false;
                OfflinePlayer o = Bukkit.getOfflinePlayer(a[0]);
                UUID id = o.getUniqueId();
                if (a.length == 1 && mutes.containsKey(id)) {
                    mutes.remove(id);
                    d.set("mutes." + id, null);
                    say(s, "Unmuted " + a[0] + ".");
                    break;
                }
                long dm = a.length > 1 ? dur(a[1]) : -1;
                long exp = dm > 0 ? System.currentTimeMillis() + dm : Long.MAX_VALUE;
                mutes.put(id, exp);
                d.set("mutes." + id, exp);
                String r = join(a, dm > 0 ? 2 : 1);
                say(s, "Muted " + a[0] + (dm > 0 ? " for " + a[1] : " permanently") + ". (Run /mute again to unmute.)");
                if (o.getPlayer() != null)
                    say(o.getPlayer(), "You have been muted" + (r.isEmpty() ? "." : ": " + r));
                break;
            }
            case "tempban": {
                if (a.length < 2) return false;
                long dm = dur(a[1]);
                if (dm <= 0) {
                    say(s, "Duration example: 30m, 2h, 7d.");
                    break;
                }
                String r = a.length > 2 ? join(a, 2) : "Temporarily banned.";
                OfflinePlayer o = Bukkit.getOfflinePlayer(a[0]);
                ProfileBanList bl = Bukkit.getBanList(BanList.Type.PROFILE);
                bl.addBan(o.getPlayerProfile(), r, new Date(System.currentTimeMillis() + dm), s.getName());
                if (o.getPlayer() != null) o.getPlayer().kickPlayer(r);
                say(s, "Banned " + a[0] + " for " + a[1] + ".");
                break;
            }
            case "setjail": {
                if (a.length < 1) return false;
                d.set("jails." + k(a[0]), p.getLocation());
                say(p, "Jail '" + k(a[0]) + "' set.");
                break;
            }
            case "deljail": {
                if (a.length < 1) return false;
                if (!d.contains("jails." + k(a[0]))) {
                    say(s, "No such jail.");
                    break;
                }
                d.set("jails." + k(a[0]), null);
                say(s, "Jail deleted.");
                break;
            }
            case "jail": {
                if (a.length < 1) return false;
                Player x = t(s, a, 0);
                if (x == null) break;
                String key = "jailed." + x.getUniqueId();
                if (a.length == 1) { // /jail <player> releases
                    d.set(key, null);
                    say(s, "Released " + x.getName() + ".");
                    break;
                }
                String jn = k(a[1]);
                Location j = (Location) d.get("jails." + jn);
                if (j == null) {
                    say(s, "No such jail. Jails: " + keys("jails"));
                    break;
                }
                long dm = a.length > 2 ? dur(a[2]) : 0;
                if (a.length > 2 && dm <= 0) {
                    say(s, "Time example: 10m, 1h.");
                    break;
                }
                d.set(key + ".jail", jn);
                d.set(key + ".until", dm > 0 ? System.currentTimeMillis() + dm : 0);
                x.teleport(j);
                say(x, "You have been jailed" + (dm > 0 ? " for " + a[2] : "") + ".");
                say(s, "Jailed " + x.getName() + ".");
                break;
            }
            case "invsee": {
                if (a.length < 1) return false;
                Player x = t(s, a, 0);
                if (x == null) break;
                p.openInventory(x.getInventory());
                break;
            }
            case "broadcast": {
                if (a.length < 1) return false;
                Bukkit.broadcastMessage(ChatColor.GOLD + "[Broadcast] " + ChatColor.WHITE + join(a, 0));
                break;
            }
            case "gc": {
                double[] tps = Bukkit.getTPS();
                Runtime r = Runtime.getRuntime();
                say(s, String.format("TPS: %.1f | Memory: %d/%d MB | Uptime: %s", Math.min(20.0, tps[0]),
                        (r.totalMemory() - r.freeMemory()) >> 20, r.maxMemory() >> 20,
                        hms((System.currentTimeMillis() - start) / 1000)));
                break;
            }

            // ---------- player / world utilities
            case "fly": {
                Player x = t(s, a, 0);
                if (x == null) break;
                boolean on = !x.getAllowFlight();
                x.setAllowFlight(on);
                if (!on) x.setFlying(false);
                say(x, "Flight " + (on ? "enabled." : "disabled."));
                break;
            }
            case "god": {
                Player x = t(s, a, 0);
                if (x == null) break;
                boolean on = god.add(x.getUniqueId());
                if (!on) god.remove(x.getUniqueId());
                say(x, "God mode " + (on ? "enabled." : "disabled."));
                break;
            }
            case "heal": {
                Player x = t(s, a, 0);
                if (x == null) break;
                x.setHealth(x.getMaxHealth());
                x.setFoodLevel(20);
                x.setFireTicks(0);
                say(x, "You have been healed.");
                break;
            }
            case "feed": {
                Player x = t(s, a, 0);
                if (x == null) break;
                x.setFoodLevel(20);
                x.setSaturation(20f);
                say(x, "Your hunger has been restored.");
                break;
            }
            case "repair": {
                boolean all = a.length > 0 && a[0].equalsIgnoreCase("all");
                List<ItemStack> list = new ArrayList<>();
                if (all) list.addAll(Arrays.asList(p.getInventory().getContents()));
                else list.add(p.getInventory().getItemInMainHand());
                int cnt = 0;
                for (ItemStack i : list) {
                    if (i != null && i.getItemMeta() instanceof Damageable dmg && dmg.hasDamage()) {
                        dmg.setDamage(0);
                        i.setItemMeta(dmg);
                        cnt++;
                    }
                }
                say(p, "Repaired " + cnt + " item(s).");
                break;
            }
            case "gamemode": {
                if (a.length < 1) return false;
                GameMode g = gm(a[0]);
                if (g == null) {
                    say(s, "Modes: survival, creative, adventure, spectator.");
                    break;
                }
                Player x = t(s, a, 1);
                if (x == null) break;
                x.setGameMode(g);
                say(s, x.getName() + " is now in " + g.name().toLowerCase() + " mode.");
                break;
            }
            case "time": {
                if (a.length < 1) return false;
                if (a[0].equalsIgnoreCase("day")) p.getWorld().setTime(1000);
                else if (a[0].equalsIgnoreCase("night")) p.getWorld().setTime(13000);
                else if (a[0].equalsIgnoreCase("noon")) p.getWorld().setTime(6000);
                else if (a[0].equalsIgnoreCase("midnight")) p.getWorld().setTime(18000);
                else if (a[0].matches("\\d+")) p.getWorld().setTime(Long.parseLong(a[0]) % 24000);
                else return false;
                say(p, "Time set to " + a[0].toLowerCase() + ".");
                break;
            }
            case "weather": {
                if (a.length < 1) return false;
                World w = p.getWorld();
                int ticks = num(a.length > 1 ? a[1] : "", 600) * 20;
                switch (a[0].toLowerCase()) {
                    case "sun":
                        w.setStorm(false);
                        w.setThundering(false);
                        w.setClearWeatherDuration(ticks);
                        break;
                    case "storm":
                        w.setStorm(true);
                        w.setThundering(true);
                        w.setWeatherDuration(ticks);
                        w.setThunderDuration(ticks);
                        break;
                    case "rain":
                        w.setStorm(true);
                        w.setThundering(false);
                        w.setWeatherDuration(ticks);
                        break;
                    default:
                        return false;
                }
                say(p, "Weather set to " + a[0].toLowerCase() + ".");
                break;
            }
            case "afk": {
                if (afk.remove(p.getUniqueId()))
                    Bukkit.broadcastMessage(ChatColor.GRAY + "* " + p.getName() + " is no longer AFK.");
                else {
                    afk.add(p.getUniqueId());
                    Bukkit.broadcastMessage(ChatColor.GRAY + "* " + p.getName() + " is now AFK"
                            + (a.length > 0 ? ": " + join(a, 0) : "."));
                }
                break;
            }
            case "reply": {
                if (a.length < 1) return false;
                UUID lu = lastMsg.get(p.getUniqueId());
                Player x = lu == null ? null : Bukkit.getPlayer(lu);
                if (x == null) {
                    say(p, "Nobody to reply to.");
                    break;
                }
                String m = String.join(" ", a);
                x.sendMessage(ChatColor.LIGHT_PURPLE + "[" + p.getName() + " -> me] " + ChatColor.WHITE + m);
                p.sendMessage(ChatColor.LIGHT_PURPLE + "[me -> " + x.getName() + "] " + ChatColor.WHITE + m);
                lastMsg.put(x.getUniqueId(), p.getUniqueId());
                break;
            }
            case "tpdeny": {
                UUID r = tpa.remove(p.getUniqueId());
                Player x = r == null ? null : Bukkit.getPlayer(r);
                if (x == null) {
                    say(p, "No pending request.");
                    break;
                }
                say(p, "Teleport request denied.");
                say(x, p.getName() + " denied your teleport request.");
                break;
            }
            case "homes": {
                if (extras != null) extras.openHomes(p);
                else say(p, "Your homes: " + keys("homes." + p.getUniqueId()));
                break;
            }
            case "warps":
                say(p, "Warps: " + keys("warps"));
                break;
            case "rules": {
                for (String line : getConfig().getStringList("rules")) p.sendMessage(ChatColor.translateAlternateColorCodes('&', line));
                break;
            }
            case "server": {
                double tps = Math.min(20.0, Bukkit.getTPS()[0]);
                p.sendMessage(ChatColor.translateAlternateColorCodes('&', "&6&l" + getConfig().getString("server-name", "Brineland")));
                p.sendMessage(ChatColor.GRAY + "Players: " + ChatColor.WHITE + Bukkit.getOnlinePlayers().size() + "/" + Bukkit.getMaxPlayers()
                        + ChatColor.GRAY + "  TPS: " + ChatColor.WHITE + String.format("%.1f", tps) + ChatColor.GRAY + "  Version: " + ChatColor.WHITE + Bukkit.getMinecraftVersion());
                for (String line : getConfig().getStringList("server-info")) p.sendMessage(ChatColor.translateAlternateColorCodes('&', line));
                break;
            }
            case "msg": {
                if (a.length < 2) return false;
                if (p != null && isMuted(p.getUniqueId())) {
                    say(p, "You are muted.");
                    break;
                }
                Player x = t(s, a, 0);
                if (x == null) break;
                String m = join(a, 1);
                x.sendMessage(ChatColor.LIGHT_PURPLE + "[" + s.getName() + " -> me] " + ChatColor.WHITE + m);
                s.sendMessage(ChatColor.LIGHT_PURPLE + "[me -> " + x.getName() + "] " + ChatColor.WHITE + m);
                if (afk.contains(x.getUniqueId())) say(s, x.getName() + " is AFK and may not reply.");
                if (p != null) {
                    lastMsg.put(p.getUniqueId(), x.getUniqueId());
                    lastMsg.put(x.getUniqueId(), p.getUniqueId());
                }
                break;
            }

            // ---------- GUI commands
            case "spawner": {
                Block b = p.getTargetBlockExact(6);
                if (b == null || b.getType() != Material.SPAWNER) {
                    say(p, "Look at a mob spawner (within 6 blocks).");
                    break;
                }
                if (a.length == 0) {
                    gui(p, "spawner", ChatColor.DARK_AQUA + "Choose a mob", b.getLocation(), MOBS);
                    break;
                }
                try {
                    setSpawner(b, EntityType.valueOf(a[0].toUpperCase()), a.length > 1 ? num(a[1], -1) : -1);
                    say(p, "Spawner set to " + a[0].toLowerCase() + ".");
                } catch (IllegalArgumentException ex) {
                    say(p, "Unknown mob type.");
                }
                break;
            }
            case "bigtree": {
                Block b = p.getTargetBlockExact(50);
                if (b == null) {
                    say(p, "Look at the ground.");
                    break;
                }
                Location l = b.getRelative(BlockFace.UP).getLocation();
                if (a.length == 0) {
                    gui(p, "tree", ChatColor.DARK_GREEN + "Choose a tree", l, TREES);
                    break;
                }
                TreeType tt = tree(a[0]);
                if (tt == null) return false;
                plant(p, l, tt);
                break;
            }

            // ---------- status
            case "status": {
                Player x = t(s, a, 0);
                if (x == null) break;
                int kl = x.getStatistic(Statistic.PLAYER_KILLS), dh = x.getStatistic(Statistic.DEATHS);
                double kd = dh == 0 ? kl : (double) kl / dh;
                String g = ChatColor.GRAY.toString(), w = ChatColor.WHITE.toString();
                s.sendMessage(ChatColor.AQUA + "=== Brineland Status: " + x.getName() + " ===");
                s.sendMessage(g + "Server uptime: " + w + hms((System.currentTimeMillis() - start) / 1000));
                s.sendMessage(g + "Online players: " + w + Bukkit.getOnlinePlayers().size() + "/" + Bukkit.getMaxPlayers());
                s.sendMessage(g + "Kills: " + w + kl);
                s.sendMessage(g + "Deaths: " + w + dh);
                s.sendMessage(g + "K/D: " + w + String.format("%.2f", kd));
                s.sendMessage(g + "Playtime: " + w + hms(d.getLong("play." + x.getUniqueId())));
                s.sendMessage(g + "Ping: " + w + x.getPing() + " ms");
                break;
            }
            default:
                return false;
        }
        return true;
    }

    // ------------------------------------------------------------ events
    @EventHandler
    public void onChat(AsyncPlayerChatEvent e) {
        if (isMuted(e.getPlayer().getUniqueId())) {
            e.setCancelled(true);
            say(e.getPlayer(), "You are muted.");
        }
    }

    @EventHandler
    public void onCmd(PlayerCommandPreprocessEvent e) {
        Player p = e.getPlayer();
        if (d.contains("jailed." + p.getUniqueId()) && !p.hasPermission("brineland.admin")) {
            e.setCancelled(true);
            say(p, "You can't use commands while jailed.");
        }
    }

    @EventHandler
    public void onTeleport(PlayerTeleportEvent e) {
        PlayerTeleportEvent.TeleportCause c = e.getCause();
        if (c == PlayerTeleportEvent.TeleportCause.COMMAND || c == PlayerTeleportEvent.TeleportCause.PLUGIN)
            back.put(e.getPlayer().getUniqueId(), e.getFrom());
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent e) {
        back.put(e.getEntity().getUniqueId(), e.getEntity().getLocation());
    }

    @EventHandler
    public void onDamage(EntityDamageEvent e) {
        if (e.getEntity() instanceof Player && god.contains(e.getEntity().getUniqueId())) e.setCancelled(true);
    }

    @EventHandler
    public void onMove(PlayerMoveEvent e) {
        if (afk.isEmpty() || e.getTo() == null) return;
        if (e.getFrom().getBlockX() == e.getTo().getBlockX() && e.getFrom().getBlockZ() == e.getTo().getBlockZ()) return;
        if (afk.remove(e.getPlayer().getUniqueId()))
            Bukkit.broadcastMessage(ChatColor.GRAY + "* " + e.getPlayer().getName() + " is no longer AFK.");
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        afk.remove(e.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        if (e.getInventory().getHolder() instanceof Gui) e.setCancelled(true);
    }

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        if (!(e.getInventory().getHolder() instanceof Gui g)) return;
        e.setCancelled(true);
        if (!(e.getWhoClicked() instanceof Player p)) return;
        if (e.getClickedInventory() != e.getInventory()) return;
        int i = e.getSlot();
        if (i < 0 || i >= g.opts.size()) return;
        p.closeInventory();
        if (g.type.equals("spawner")) {
            Block b = g.loc.getBlock();
            if (b.getType() != Material.SPAWNER) {
                say(p, "That spawner is gone.");
                return;
            }
            setSpawner(b, EntityType.valueOf(g.opts.get(i)), -1);
            say(p, "Spawner set to " + g.opts.get(i).toLowerCase().replace('_', ' ') + ".");
        } else {
            plant(p, g.loc, tree(g.opts.get(i)));
        }
    }
    // ------------------------------------------------------------ tab completion
    @Override
    public java.util.List<String> onTabComplete(CommandSender s, Command c, String label, String[] a) {
        java.util.List<String> o = new java.util.ArrayList<>();
        String n = c.getName().toLowerCase();
        int i = a.length;
        Player pl = s instanceof Player ? (Player) s : null;
        switch (n) {
            case "time":
                if (i == 1) o.addAll(Tab.of("day", "night", "noon", "midnight"));
                break;
            case "weather":
                if (i == 1) o.addAll(Tab.of("sun", "rain", "storm"));
                break;
            case "gamemode":
                if (i == 1) o.addAll(Tab.of("survival", "creative", "adventure", "spectator"));
                else if (i == 2) o.addAll(Tab.players());
                break;
            case "repair":
                if (i == 1) o.addAll(Tab.of("hand", "all"));
                break;
            case "bigtree":
                if (i == 1) o.addAll(Tab.of(TREES));
                break;
            case "spawner":
                if (i == 1) for (String m : MOBS) o.add(m.toLowerCase());
                break;
            case "home":
            case "delhome":
                if (i == 1 && pl != null) {
                    org.bukkit.configuration.ConfigurationSection hs = d.getConfigurationSection("homes." + pl.getUniqueId());
                    if (hs != null) o.addAll(hs.getKeys(false));
                }
                break;
            case "warp":
            case "delwarp":
                if (i == 1) {
                    org.bukkit.configuration.ConfigurationSection ws = d.getConfigurationSection("warps");
                    if (ws != null) o.addAll(ws.getKeys(false));
                }
                break;
            case "kit":
            case "delkit":
                if (i == 1) {
                    org.bukkit.configuration.ConfigurationSection ks = d.getConfigurationSection("kits");
                    if (ks != null) o.addAll(ks.getKeys(false));
                }
                break;
            case "jail":
            case "deljail":
                if (i == 1 && n.equals("jail")) o.addAll(Tab.players());
                else if ((i == 2 && n.equals("jail")) || (i == 1 && n.equals("deljail"))) {
                    org.bukkit.configuration.ConfigurationSection js = d.getConfigurationSection("jails");
                    if (js != null) o.addAll(js.getKeys(false));
                }
                break;
            case "tempban":
                if (i == 1) o.addAll(Tab.players());
                else if (i == 2) o.addAll(Tab.of("30m", "1h", "1d", "7d", "30d"));
                break;
            case "mute":
                if (i == 1) o.addAll(Tab.players());
                else if (i == 2) o.addAll(Tab.of("10m", "1h", "1d"));
                break;
            case "tpa": case "tp": case "tphere": case "tpo": case "kick": case "invsee": case "msg":
            case "fly": case "god": case "heal": case "feed": case "status": case "back":
                if (i == 1) o.addAll(Tab.players());
                break;
            case "weather2":
                break;
            default:
                break;
        }
        return Tab.filter(o, a);
    }
                    }
