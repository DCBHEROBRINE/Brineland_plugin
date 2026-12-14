package me.brineland;

import org.bukkit.*;
import org.bukkit.ban.ProfileBanList;
import org.bukkit.command.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;

/** /settings GUI (server on/off switches, player tools, anti-cheat toggles, view distance) and /cam. */
public class Settings implements CommandExecutor, TabCompleter, Listener {

    static class SG implements InventoryHolder {
        String type, target;
        List<String> data = new ArrayList<>();
        Inventory inv;

        public Inventory getInventory() {
            return inv;
        }
    }

    static final String[][] CHECKS = {{"fly", "Anti-Fly"}, {"speed", "Anti-Speed"}, {"boatfly", "Anti-BoatFly"},
            {"reach", "Anti-Reach"}, {"killaura", "Anti-KillAura"}, {"autototem", "Anti-AutoTotem"},
            {"xray", "Anti-XRay monitor"}, {"freecam", "Anti-Freecam (through walls)"}};
    static final int[] VIEW = {8, 10, 12, 16, 20, 24, 32};

    final JavaPlugin pl;
    final File file;
    final YamlConfiguration cfg;
    final Map<UUID, Object[]> cams = new HashMap<>();

    public Settings(JavaPlugin pl) {
        this.pl = pl;
        pl.getDataFolder().mkdirs();
        file = new File(pl.getDataFolder(), "settings.yml");
        cfg = YamlConfiguration.loadConfiguration(file);
        Bukkit.getPluginManager().registerEvents(this, pl);
        for (String c : new String[]{"settings", "cam"}) {
            PluginCommand pc = pl.getCommand(c);
            pc.setExecutor(this);
            pc.setTabCompleter(this);
        }
        Bukkit.getScheduler().runTask(pl, () -> {
            int v = cfg.getInt("view-distance", 0);
            if (v > 0) applyView(v);
        });
    }

    // ------------------------------------------------------------ switches
    public boolean on(String key) {
        return cfg.getBoolean(key, !key.equals("chatlock"));
    }

    public void flip(String key) {
        cfg.set(key, !on(key));
        save();
    }

    void save() {
        try {
            cfg.save(file);
        } catch (IOException e) {
            pl.getLogger().warning("Could not save settings.yml: " + e.getMessage());
        }
    }

    void say(CommandSender s, String m) {
        s.sendMessage(Brineland.P + m);
    }

    String onoff(boolean b) {
        return b ? ChatColor.GREEN + "ON" : ChatColor.RED + "OFF";
    }

    ItemStack it(Material m, String name, String... lore) {
        ItemStack i = new ItemStack(m);
        ItemMeta im = i.getItemMeta();
        im.setDisplayName(name);
        if (lore.length > 0) {
            List<String> l = new ArrayList<>();
            for (String x : lore) l.add(ChatColor.GRAY + x);
            im.setLore(l);
        }
        i.setItemMeta(im);
        return i;
    }

    String prop(String key) {
        try {
            for (String l : Files.readAllLines(Paths.get("server.properties")))
                if (l.startsWith(key + "=")) return l.substring(key.length() + 1).trim();
        } catch (Exception ignored) {
        }
        return "";
    }

    boolean setProp(String key, String val) {
        try {
            Path f = Paths.get("server.properties");
            List<String> lines = new ArrayList<>(Files.readAllLines(f));
            boolean found = false;
            for (int i = 0; i < lines.size(); i++)
                if (lines.get(i).startsWith(key + "=")) {
                    lines.set(i, key + "=" + val);
                    found = true;
                }
            if (!found) lines.add(key + "=" + val);
            Files.write(f, lines);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    int viewNow() {
        int v = cfg.getInt("view-distance", 0);
        return v > 0 ? v : Bukkit.getViewDistance();
    }

    void applyView(int v) {
        for (World w : Bukkit.getWorlds()) {
            w.setViewDistance(v);
            w.setSendViewDistance(v);
        }
    }

    // ------------------------------------------------------------ cam
    void cam(Player p, Player t) {
        Brineland bl = (Brineland) pl;
        if (bl.pov != null && bl.pov.active(p)) {
            say(p, "Leave /pov first (/pov off).");
            return;
        }
        if (!cams.containsKey(p.getUniqueId())) cams.put(p.getUniqueId(), new Object[]{p.getGameMode(), p.getLocation()});
        p.setGameMode(GameMode.SPECTATOR);
        p.teleport(t.getLocation());
        p.setSpectatorTarget(t);
        say(p, "Now watching " + t.getName() + ". Use /cam exit to return.");
    }

    void camExit(Player p) {
        Object[] o = cams.remove(p.getUniqueId());
        if (o == null) {
            say(p, "You are not using /cam.");
            return;
        }
        p.setSpectatorTarget(null);
        p.setGameMode((GameMode) o[0]);
        p.teleport((Location) o[1]);
        say(p, "Back to normal.");
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        Object[] o = cams.remove(e.getPlayer().getUniqueId());
        if (o != null) {
            e.getPlayer().setGameMode((GameMode) o[0]);
            e.getPlayer().teleport((Location) o[1]);
        }
    }

    // ------------------------------------------------------------ menus
    void main(Player p) {
        SG g = new SG();
        g.type = "main";
        g.inv = Bukkit.createInventory(g, 27, ChatColor.DARK_AQUA + "Brineland Settings");
        String pv = prop("online-mode");
        boolean prem = pv.isEmpty() || pv.equalsIgnoreCase("true");
        g.inv.setItem(10, it(prem ? Material.EMERALD_BLOCK : Material.REDSTONE_BLOCK,
                ChatColor.AQUA + "Server mode: " + (prem ? ChatColor.GREEN + "Premium (online)" : ChatColor.RED + "Cracked (offline)"),
                "Click to switch. Needs a server restart.", "Running now: " + (Bukkit.getOnlineMode() ? "premium" : "cracked"),
                "Cracked servers should use a login plugin (AuthMe)."));
        boolean wl = Bukkit.hasWhitelist();
        g.inv.setItem(11, it(wl ? Material.LIME_DYE : Material.GRAY_DYE, ChatColor.AQUA + "Whitelist: " + onoff(wl), "Click to switch."));
        g.inv.setItem(12, it(Material.PLAYER_HEAD, ChatColor.AQUA + "Players", "Kick, ban, inventory, cam, teleport."));
        double tps = Math.min(20.0, Bukkit.getTPS()[0]);
        Runtime r = Runtime.getRuntime();
        long up = ManagementFactory.getRuntimeMXBean().getUptime() / 1000;
        g.inv.setItem(13, it(Material.CLOCK, ChatColor.AQUA + "Server status",
                String.format("TPS: %.1f", tps), "RAM: " + ((r.totalMemory() - r.freeMemory()) >> 20) + "/" + (r.maxMemory() >> 20) + " MB",
                "Players: " + Bukkit.getOnlinePlayers().size() + "/" + Bukkit.getMaxPlayers(),
                String.format("Uptime: %dh %dm %ds", up / 3600, up % 3600 / 60, up % 60), "Version: " + Bukkit.getMinecraftVersion()));
        g.inv.setItem(14, it(Material.SHIELD, ChatColor.AQUA + "Anti-cheat", "Turn each check on or off."));
        g.inv.setItem(15, it(Material.RED_BED, ChatColor.AQUA + "One-player sleep: " + onoff(on("sleep")),
                "One sleeping player makes the night pass (animated)."));
        g.inv.setItem(16, it(Material.PAPER, ChatColor.AQUA + "Chat lock: " + onoff(on("chatlock")), "Only staff can talk when ON."));
        g.inv.setItem(19, it(Material.SPYGLASS, ChatColor.AQUA + "View distance: " + viewNow() + " chunks",
                "Click to cycle 8 / 10 / 12 / 16 / 20 / 24 / 32.", "Players must also raise their own render distance.",
                "Higher values use more RAM and CPU."));
        g.inv.setItem(20, it(Material.IRON_DOOR, ChatColor.AQUA + "Login system: " + onoff(on("auth")),
                "Cracked servers: players must /login.", "Premium servers skip it automatically."));
        p.openInventory(g.inv);
    }

    void players(Player p) {
        SG g = new SG();
        g.type = "players";
        g.inv = Bukkit.createInventory(g, 54, ChatColor.DARK_AQUA + "Players");
        int i = 0;
        for (Player o : Bukkit.getOnlinePlayers()) {
            if (i >= 45) break;
            ItemStack h = new ItemStack(Material.PLAYER_HEAD);
            SkullMeta sm = (SkullMeta) h.getItemMeta();
            sm.setOwningPlayer(o);
            sm.setDisplayName(ChatColor.AQUA + o.getName());
            h.setItemMeta(sm);
            g.inv.setItem(i++, h);
            g.data.add(o.getName());
        }
        g.inv.setItem(49, it(Material.ARROW, ChatColor.YELLOW + "Back"));
        p.openInventory(g.inv);
    }

    void actions(Player p, String target) {
        SG g = new SG();
        g.type = "actions";
        g.target = target;
        g.inv = Bukkit.createInventory(g, 27, ChatColor.DARK_AQUA + "Player: " + target);
        g.inv.setItem(10, it(Material.IRON_DOOR, ChatColor.GOLD + "Kick"));
        g.inv.setItem(11, it(Material.TNT, ChatColor.RED + "Ban", "Permanent ban."));
        g.inv.setItem(12, it(Material.CHEST, ChatColor.AQUA + "Open inventory", "View and edit."));
        g.inv.setItem(13, it(Material.ENDER_EYE, ChatColor.AQUA + "Cam", "Watch them in spectator mode.", "/cam exit to return."));
        g.inv.setItem(14, it(Material.ENDER_PEARL, ChatColor.AQUA + "Teleport to player"));
        g.inv.setItem(22, it(Material.ARROW, ChatColor.YELLOW + "Back"));
        p.openInventory(g.inv);
    }

    void anticheat(Player p) {
        SG g = new SG();
        g.type = "ac";
        g.inv = Bukkit.createInventory(g, 27, ChatColor.DARK_AQUA + "Anti-cheat");
        for (int i = 0; i < CHECKS.length; i++) {
            boolean o = on("ac." + CHECKS[i][0]);
            g.inv.setItem(10 + i, it(o ? Material.LIME_DYE : Material.GRAY_DYE, ChatColor.AQUA + CHECKS[i][1] + ": " + onoff(o), "Click to switch."));
        }
        g.inv.setItem(22, it(Material.ARROW, ChatColor.YELLOW + "Back"));
        p.openInventory(g.inv);
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        if (e.getInventory().getHolder() instanceof SG) e.setCancelled(true);
    }

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        if (!(e.getInventory().getHolder() instanceof SG g)) return;
        e.setCancelled(true);
        if (!(e.getWhoClicked() instanceof Player p)) return;
        if (e.getClickedInventory() != e.getInventory()) return;
        if (!p.hasPermission("brineland.settings")) {
            p.closeInventory();
            return;
        }
        int s = e.getSlot();
        switch (g.type) {
            case "main":
                if (s == 10) {
                    String pv = prop("online-mode");
                    boolean prem = pv.isEmpty() || pv.equalsIgnoreCase("true");
                    if (setProp("online-mode", prem ? "false" : "true"))
                        say(p, "online-mode set to " + (prem ? "false (cracked)" : "true (premium)") + ". Restart the server to apply it.");
                    else say(p, "Could not edit server.properties.");
                    main(p);
                } else if (s == 11) {
                    Bukkit.setWhitelist(!Bukkit.hasWhitelist());
                    main(p);
                } else if (s == 12) players(p);
                else if (s == 13) main(p);
                else if (s == 14) anticheat(p);
                else if (s == 15) {
                    flip("sleep");
                    main(p);
                } else if (s == 16) {
                    flip("chatlock");
                    main(p);
                } else if (s == 19) {
                    int cur = viewNow(), next = VIEW[0];
                    for (int v : VIEW) if (v > cur) {
                        next = v;
                        break;
                    }
                    cfg.set("view-distance", next);
                    save();
                    applyView(next);
                    setProp("view-distance", String.valueOf(next));
                    say(p, "View distance set to " + next + " chunks.");
                    main(p);
                } else if (s == 20) {
                    flip("auth");
                    main(p);
                }
                break;
            case "players":
                if (s == 49) main(p);
                else if (s >= 0 && s < g.data.size()) actions(p, g.data.get(s));
                break;
            case "actions": {
                if (s == 22) {
                    players(p);
                    break;
                }
                Player t = Bukkit.getPlayerExact(g.target);
                if (t == null) {
                    say(p, "That player is offline.");
                    players(p);
                    break;
                }
                if (s == 10) {
                    t.kickPlayer("Kicked by " + p.getName());
                    p.closeInventory();
                    say(p, "Kicked " + t.getName() + ".");
                } else if (s == 11) {
                    ProfileBanList bl = Bukkit.getBanList(BanList.Type.PROFILE);
                    bl.addBan(Bukkit.getOfflinePlayer(t.getUniqueId()).getPlayerProfile(), "Banned by " + p.getName(), (Date) null, p.getName());
                    t.kickPlayer("You were banned.");
                    p.closeInventory();
                    say(p, "Banned " + t.getName() + ".");
                } else if (s == 12) p.openInventory(t.getInventory());
                else if (s == 13) {
                    p.closeInventory();
                    cam(p, t);
                } else if (s == 14) {
                    p.closeInventory();
                    p.teleport(t.getLocation());
                }
                break;
            }
            case "ac":
                if (s == 22) main(p);
                else if (s >= 10 && s < 10 + CHECKS.length) {
                    flip("ac." + CHECKS[s - 10][0]);
                    anticheat(p);
                }
                break;
            default:
                break;
        }
    }

    // ------------------------------------------------------------ commands
    @Override
    public boolean onCommand(CommandSender s, Command c, String label, String[] a) {
        if (!(s instanceof Player p)) {
            say(s, "Players only.");
            return true;
        }
        if (c.getName().equalsIgnoreCase("cam")) {
            if (a.length == 0 || a[0].equalsIgnoreCase("exit")) {
                camExit(p);
                return true;
            }
            Player t = Bukkit.getPlayerExact(a[0]);
            if (t == null) say(p, "Player not found.");
            else if (t == p) say(p, "You can't watch yourself.");
            else cam(p, t);
            return true;
        }
        main(p);
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command c, String l, String[] a) {
        if (c.getName().equalsIgnoreCase("cam") && a.length == 1) {
            List<String> o = new ArrayList<>(Tab.players());
            o.add("exit");
            return Tab.filter(o, a);
        }
        return new ArrayList<>();
    }
        }
