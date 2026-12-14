package me.brineland;

import net.kyori.adventure.text.Component;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.command.*;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.*;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.Vector;

import java.io.File;
import java.io.IOException;
import java.util.*;

/** Home GUI, one-player-sleep animation, RTP, sit, fun + protection commands, chunk loader, view distance. */
public class Extras implements CommandExecutor, TabCompleter, Listener {

    static class HG implements InventoryHolder {
        List<String> homes = new ArrayList<>();
        Inventory inv;

        public Inventory getInventory() {
            return inv;
        }
    }

    static final String[] CMDS = {"rtp", "sit", "hat", "launch", "lightning", "slap", "freeze", "vanish",
            "clearchat", "lockchat", "ping", "chunkloader", "viewdistance", "brineland"};
    static final Set<String> CONSOLE_OK = Set.of("launch", "lightning", "slap", "freeze", "clearchat", "lockchat",
            "ping", "chunkloader", "brineland");

    final Brineland pl;
    final Settings st;
    final File file;
    final YamlConfiguration cfg;
    final Random rnd = new Random();
    final Map<UUID, Long> rtpCd = new HashMap<>();
    final Map<UUID, ArmorStand> seats = new HashMap<>();
    final Set<UUID> frozen = new HashSet<>(), vanished = new HashSet<>();
    final Set<String> sleeping = new HashSet<>();

    public Extras(Brineland pl, Settings st) {
        this.pl = pl;
        this.st = st;
        pl.getDataFolder().mkdirs();
        file = new File(pl.getDataFolder(), "extras.yml");
        cfg = YamlConfiguration.loadConfiguration(file);
        Bukkit.getPluginManager().registerEvents(this, pl);
        for (String c : CMDS) {
            PluginCommand pc = pl.getCommand(c);
            if (pc == null) continue;
            pc.setExecutor(this);
            pc.setTabCompleter(this);
        }
        Bukkit.getScheduler().runTask(pl, () -> {
            for (String s : cfg.getStringList("loaders")) loader(s, true);
        });
        Bukkit.getScheduler().runTaskTimer(pl, this::seatTick, 10, 10);
    }

    void say(CommandSender s, String m) {
        s.sendMessage(Brineland.P + m);
    }

    void save() {
        try {
            cfg.save(file);
        } catch (IOException e) {
            pl.getLogger().warning("Could not save extras.yml: " + e.getMessage());
        }
    }

    Player tg(CommandSender s, String[] a, int i) {
        if (a.length > i) {
            Player x = Bukkit.getPlayerExact(a[i]);
            if (x == null) say(s, "Player not found.");
            return x;
        }
        if (s instanceof Player) return (Player) s;
        say(s, "Specify a player.");
        return null;
    }

    // ------------------------------------------------------------ home GUI
    void openHomes(Player p) {
        ConfigurationSection s = pl.d.getConfigurationSection("homes." + p.getUniqueId());
        if (s == null || s.getKeys(false).isEmpty()) {
            say(p, "You have no homes yet. Use /sethome <name>.");
            return;
        }
        HG g = new HG();
        g.homes.addAll(s.getKeys(false));
        int n = Math.min(g.homes.size(), 45);
        g.inv = Bukkit.createInventory(g, ((n - 1) / 9 + 1) * 9, ChatColor.DARK_AQUA + "Your homes");
        Material[] beds = {Material.RED_BED, Material.BLUE_BED, Material.GREEN_BED, Material.YELLOW_BED,
                Material.PURPLE_BED, Material.CYAN_BED, Material.ORANGE_BED, Material.PINK_BED, Material.LIME_BED,
                Material.WHITE_BED};
        for (int i = 0; i < n; i++) {
            String name = g.homes.get(i);
            Location l = (Location) pl.d.get("homes." + p.getUniqueId() + "." + name);
            ItemStack it = new ItemStack(beds[i % beds.length]);
            ItemMeta im = it.getItemMeta();
            im.setDisplayName(ChatColor.AQUA + name);
            List<String> lore = new ArrayList<>();
            if (l != null && l.getWorld() != null)
                lore.add(ChatColor.GRAY + l.getWorld().getName() + " " + l.getBlockX() + ", " + l.getBlockY() + ", " + l.getBlockZ());
            lore.add(ChatColor.GREEN + "Click: teleport");
            lore.add(ChatColor.RED + "Shift-click: delete");
            im.setLore(lore);
            it.setItemMeta(im);
            g.inv.setItem(i, it);
        }
        p.openInventory(g.inv);
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        if (e.getInventory().getHolder() instanceof HG) e.setCancelled(true);
    }

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        if (!(e.getInventory().getHolder() instanceof HG g)) return;
        e.setCancelled(true);
        if (!(e.getWhoClicked() instanceof Player p)) return;
        if (e.getClickedInventory() != e.getInventory()) return;
        int i = e.getSlot();
        if (i < 0 || i >= g.homes.size()) return;
        String path = "homes." + p.getUniqueId() + "." + g.homes.get(i);
        if (e.isShiftClick()) {
            pl.d.set(path, null);
            say(p, "Home '" + g.homes.get(i) + "' deleted.");
            p.closeInventory();
            Bukkit.getScheduler().runTask(pl, () -> openHomes(p));
            return;
        }
        Location l = (Location) pl.d.get(path);
        p.closeInventory();
        if (l == null) {
            say(p, "That home is broken. Delete it with shift-click.");
            return;
        }
        p.teleport(l);
        say(p, "Teleported to home '" + g.homes.get(i) + "'.");
    }

    // ------------------------------------------------------------ one-player sleep
    @EventHandler
    public void onBed(PlayerBedEnterEvent e) {
        if (e.getBedEnterResult() != PlayerBedEnterEvent.BedEnterResult.OK || !st.on("sleep")) return;
        final World w = e.getPlayer().getWorld();
        if (w.getEnvironment() != World.Environment.NORMAL || sleeping.contains(w.getName())) return;
        final boolean night = w.getTime() >= 12542;
        if (!night && !w.isThundering()) return;
        sleeping.add(w.getName());
        for (Player o : w.getPlayers())
            o.sendMessage(Brineland.P + e.getPlayer().getName() + " is sleeping - the night is passing...");
        final long start = w.getTime();
        final int total = 160; // 8 seconds
        new BukkitRunnable() {
            int i = 0;

            public void run() {
                i++;
                double f = Math.min(1.0, (double) i / total);
                double ease = f * f * (3 - 2 * f);
                if (night) w.setTime((long) (start + (24000 - start) * ease));
                for (Player o : w.getPlayers())
                    o.sendActionBar(Component.text("Night is passing... " + (int) (f * 100) + "%"));
                if (f >= 1.0) {
                    w.setStorm(false);
                    w.setThundering(false);
                    sleeping.remove(w.getName());
                    cancel();
                }
            }
        }.runTaskTimer(pl, 1L, 1L);
    }

    // ------------------------------------------------------------ sit / lay
    void stand(Player p) {
        ArmorStand a = seats.remove(p.getUniqueId());
        if (a != null) a.remove();
    }

    void seatTick() {
        Iterator<Map.Entry<UUID, ArmorStand>> it = seats.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, ArmorStand> en = it.next();
            ArmorStand a = en.getValue();
            if (a.isDead() || a.getPassengers().isEmpty()) {
                a.remove();
                it.remove();
            }
        }
    }

    @EventHandler
    public void onMove(PlayerMoveEvent e) {
        Player p = e.getPlayer();
        Location f = e.getFrom(), t = e.getTo();
        if (t == null) return;
        boolean moved = f.getX() != t.getX() || f.getY() != t.getY() || f.getZ() != t.getZ();
        if (moved && frozen.contains(p.getUniqueId())) {
            e.setCancelled(true);
            return;
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        stand(e.getPlayer());
        vanished.remove(e.getPlayer().getUniqueId());
    }

    // ------------------------------------------------------------ chat lock / vanish
    @EventHandler
    public void onChat(AsyncPlayerChatEvent e) {
        if (st.on("chatlock") && !e.getPlayer().hasPermission("brineland.admin")) {
            e.setCancelled(true);
            e.getPlayer().sendMessage(Brineland.P + "Chat is locked right now.");
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        if (e.getPlayer().hasPermission("brineland.admin")) return;
        for (UUID u : vanished) {
            Player v = Bukkit.getPlayer(u);
            if (v != null) e.getPlayer().hidePlayer(pl, v);
        }
    }

    // ------------------------------------------------------------ rtp
    void rtp(Player p, World w, int attempt) {
        if (attempt >= 15) {
            say(p, "Could not find a safe spot. Try again.");
            return;
        }
        double half = Math.min(cfg.getInt("rtp-radius", 5000), w.getWorldBorder().getSize() / 2 - 10);
        Location c = w.getWorldBorder().getCenter();
        final int x = (int) (c.getX() + (rnd.nextDouble() * 2 - 1) * half);
        final int z = (int) (c.getZ() + (rnd.nextDouble() * 2 - 1) * half);
        w.getChunkAtAsync(x >> 4, z >> 4).thenAccept(ch -> Bukkit.getScheduler().runTask(pl, () -> {
            if (!p.isOnline()) return;
            int y = w.getHighestBlockYAt(x, z);
            Block b = w.getBlockAt(x, y, z);
            Material m = b.getType();
            if (b.isLiquid() || !m.isSolid() || Tag.LEAVES.isTagged(m) || m == Material.MAGMA_BLOCK || m == Material.CACTUS
                    || m == Material.POWDER_SNOW) {
                rtp(p, w, attempt + 1);
                return;
            }
            Location l = new Location(w, x + 0.5, y + 1, z + 0.5, p.getLocation().getYaw(), p.getLocation().getPitch());
            p.teleportAsync(l);
            say(p, "Teleported to " + x + ", " + (y + 1) + ", " + z + ".");
        }));
    }

    // ------------------------------------------------------------ chunk loader
    void loader(String s, boolean add) {
        String[] x = s.split(";");
        World w = Bukkit.getWorld(x[0]);
        if (w == null) return;
        int cx = Integer.parseInt(x[1]), cz = Integer.parseInt(x[2]), r = Integer.parseInt(x[3]);
        for (int dx = -r; dx <= r; dx++)
            for (int dz = -r; dz <= r; dz++) {
                if (add) w.addPluginChunkTicket(cx + dx, cz + dz, pl);
                else w.removePluginChunkTicket(cx + dx, cz + dz, pl);
            }
    }

    void addLoader(List<String> l, World w, int cx, int cz, int r) {
        String s = w.getName() + ";" + cx + ";" + cz + ";" + r;
        if (l.contains(s)) return;
        l.add(s);
        loader(s, true);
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
            case "rtp": {
                World w = p.getWorld();
                if (w.getEnvironment() != World.Environment.NORMAL) {
                    say(p, "RTP only works in the overworld.");
                    break;
                }
                long now = System.currentTimeMillis();
                Long cd = rtpCd.get(p.getUniqueId());
                if (cd != null && cd > now && !p.hasPermission("brineland.admin")) {
                    say(p, "Wait " + (cd - now) / 1000 + "s before using /rtp again.");
                    break;
                }
                rtpCd.put(p.getUniqueId(), now + 30000);
                say(p, "Searching for a safe place...");
                rtp(p, w, 0);
                break;
            }
            case "sit": {
                if (seats.containsKey(p.getUniqueId())) {
                    stand(p);
                    break;
                }
                if (p.isInsideVehicle()) {
                    say(p, "You are already riding something.");
                    break;
                }
                Location l = p.getLocation().add(0, -0.2, 0);
                ArmorStand st2 = p.getWorld().spawn(l, ArmorStand.class, as -> {
                    as.setVisible(false);
                    as.setGravity(false);
                    as.setMarker(true);
                    as.setInvulnerable(true);
                    as.setPersistent(false);
                    as.setSilent(true);
                });
                st2.addPassenger(p);
                seats.put(p.getUniqueId(), st2);
                say(p, "You are sitting. Sneak or run /sit to get up.");
                break;
            }
            case "hat": {
                ItemStack h = p.getInventory().getItemInMainHand();
                if (h.getType() == Material.AIR) {
                    say(p, "Hold an item to wear it.");
                    break;
                }
                ItemStack old = p.getInventory().getHelmet();
                p.getInventory().setHelmet(h.clone());
                p.getInventory().setItemInMainHand(old == null ? new ItemStack(Material.AIR) : old);
                say(p, "Enjoy your new hat!");
                break;
            }
            case "launch": {
                Player x = tg(s, a, 0);
                if (x == null) break;
                x.setVelocity(new Vector(0, 1.6, 0));
                say(s, "Launched " + x.getName() + "!");
                break;
            }
            case "lightning": {
                Location l;
                if (a.length > 0) {
                    Player x = tg(s, a, 0);
                    if (x == null) break;
                    l = x.getLocation();
                } else {
                    Block b = p == null ? null : p.getTargetBlockExact(60);
                    if (b == null) {
                        say(s, "Look at a block or name a player.");
                        break;
                    }
                    l = b.getLocation();
                }
                l.getWorld().strikeLightning(l);
                break;
            }
            case "slap": {
                if (a.length < 1) return false;
                Player x = tg(s, a, 0);
                if (x == null) break;
                x.setVelocity(new Vector(rnd.nextDouble() - 0.5, 0.6, rnd.nextDouble() - 0.5).multiply(1.2));
                x.damage(1.0);
                say(s, "Slapped " + x.getName() + ".");
                break;
            }
            case "freeze": {
                if (a.length < 1) return false;
                Player x = tg(s, a, 0);
                if (x == null) break;
                boolean on = frozen.add(x.getUniqueId());
                if (!on) frozen.remove(x.getUniqueId());
                say(x, on ? "You have been frozen by staff." : "You are no longer frozen.");
                say(s, x.getName() + (on ? " frozen." : " unfrozen."));
                break;
            }
            case "vanish": {
                boolean on = vanished.add(p.getUniqueId());
                if (!on) vanished.remove(p.getUniqueId());
                for (Player o : Bukkit.getOnlinePlayers()) {
                    if (o.hasPermission("brineland.admin")) continue;
                    if (on) o.hidePlayer(pl, p);
                    else o.showPlayer(pl, p);
                }
                say(p, on ? "You are vanished." : "You are visible again.");
                break;
            }
            case "clearchat": {
                for (Player o : Bukkit.getOnlinePlayers())
                    if (!o.hasPermission("brineland.admin")) for (int i = 0; i < 100; i++) o.sendMessage(" ");
                Bukkit.broadcastMessage(Brineland.P + "Chat was cleared by " + s.getName() + ".");
                break;
            }
            case "lockchat": {
                st.flip("chatlock");
                Bukkit.broadcastMessage(Brineland.P + "Chat is now " + (st.on("chatlock") ? "locked." : "unlocked."));
                break;
            }
            case "ping": {
                Player x = tg(s, a, 0);
                if (x == null) break;
                say(s, x.getName() + "'s ping: " + x.getPing() + " ms");
                break;
            }
            case "viewdistance": {
                if (a.length < 1) {
                    say(p, "Usage: /viewdistance <2-32|reset>. Your client's render distance must be high too.");
                    break;
                }
                if (a[0].equalsIgnoreCase("reset")) {
                    p.setViewDistance(-1);
                    say(p, "View distance reset to the server default.");
                    break;
                }
                int v;
                try {
                    v = Integer.parseInt(a[0]);
                } catch (Exception ex) {
                    return false;
                }
                v = Math.max(2, Math.min(32, v));
                p.setViewDistance(v);
                say(p, "Your view distance is now " + v + " chunks.");
                break;
            }
            case "chunkloader": {
                if (a.length < 1) return false;
                List<String> l = new ArrayList<>(cfg.getStringList("loaders"));
                switch (a[0].toLowerCase()) {
                    case "here": {
                        if (p == null) {
                            say(s, "Players only.");
                            break;
                        }
                        int r = a.length > 1 ? Math.max(0, Math.min(8, parse(a[1], 2))) : 2;
                        addLoader(l, p.getWorld(), p.getLocation().getBlockX() >> 4, p.getLocation().getBlockZ() >> 4, r);
                        say(s, "Keeping a " + (2 * r + 1) + "x" + (2 * r + 1) + " chunk area loaded here.");
                        break;
                    }
                    case "spawn": {
                        int r = a.length > 1 ? Math.max(0, Math.min(8, parse(a[1], 3))) : 3;
                        for (World w : Bukkit.getWorlds())
                            addLoader(l, w, w.getSpawnLocation().getBlockX() >> 4, w.getSpawnLocation().getBlockZ() >> 4, r);
                        say(s, "Spawn areas of all worlds (overworld, nether, end) stay loaded.");
                        break;
                    }
                    case "list":
                        if (l.isEmpty()) say(s, "No chunk loaders.");
                        for (int i = 0; i < l.size(); i++) s.sendMessage(ChatColor.GRAY + "" + (i + 1) + ". " + l.get(i));
                        return true;
                    case "remove": {
                        int i = a.length > 1 ? parse(a[1], 0) - 1 : -1;
                        if (i < 0 || i >= l.size()) {
                            say(s, "Use /chunkloader list, then /chunkloader remove <number>.");
                            return true;
                        }
                        loader(l.remove(i), false);
                        say(s, "Removed.");
                        break;
                    }
                    case "clear":
                        for (String x : l) loader(x, false);
                        l.clear();
                        say(s, "All chunk loaders removed.");
                        break;
                    default:
                        return false;
                }
                cfg.set("loaders", l);
                save();
                break;
            }
            case "brineland": {
                String sub = a.length > 0 ? a[0].toLowerCase() : "help";
                if (sub.equals("doctor")) {
                    int bad = 0;
                    for (String name : pl.getDescription().getCommands().keySet()) {
                        Command cmd = Bukkit.getCommandMap().getCommand(name);
                        boolean mine = cmd instanceof PluginCommand pc2 && pc2.getPlugin() == pl;
                        if (!mine) {
                            bad++;
                            s.sendMessage(ChatColor.RED + "/" + name + " is not Brineland's: "
                                    + (cmd == null ? "not registered" : "taken by another plugin or vanilla"));
                        }
                    }
                    say(s, bad == 0 ? "All Brineland commands are registered correctly." : bad + " command(s) are being overridden.");
                } else {
                    List<String> ok = new ArrayList<>();
                    for (String name : pl.getDescription().getCommands().keySet())
                        if (s.hasPermission("brineland." + name)) ok.add("/" + name);
                    Collections.sort(ok);
                    say(s, "Commands you can use: " + (ok.isEmpty() ? "none" : String.join(" ", ok)));
                    say(s, "Admins can run /brineland doctor to check for conflicts.");
                }
                break;
            }
            default:
                return false;
        }
        return true;
    }

    int parse(String s, int def) {
        try {
            return Integer.parseInt(s);
        } catch (Exception e) {
            return def;
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command c, String l, String[] a) {
        List<String> o = new ArrayList<>();
        String n = c.getName().toLowerCase();
        if (a.length == 1) {
            switch (n) {
                case "launch": case "lightning": case "slap": case "freeze": case "ping":
                    o.addAll(Tab.players());
                    break;
                case "chunkloader":
                    o.addAll(Tab.of("here", "spawn", "list", "remove", "clear"));
                    break;
                case "viewdistance":
                    o.addAll(Tab.of("8", "12", "16", "24", "32", "reset"));
                    break;
                case "brineland":
                    o.addAll(Tab.of("help", "doctor"));
                    break;
                default:
                    break;
            }
        }
        return Tab.filter(o, a);
    }
                }
