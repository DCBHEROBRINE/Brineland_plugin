package me.brineland;

import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.*;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.RayTraceResult;

import java.io.File;
import java.io.IOException;
import java.util.*;

/** Built-in NPCs: /npc, /template, /citizens. Data lives in saves.yml. */
public class Npcs implements CommandExecutor, TabCompleter, Listener {

    static class Npc {
        int id;
        String name;
        EntityType type;
        Location loc;
        boolean look = true, glow, gravity = true, wander, passive = true, aggressive, pickup, seq, pauseClick,
                route, openDoors, avoidWater;
        double pauseRange, textRange, pathRange;
        int textDelay, expCost;
        String follow;
        Location target;
        List<String> cmds = new ArrayList<>(), text = new ArrayList<>(), traits = new ArrayList<>();
        List<Location> path = new ArrayList<>();
        List<ItemStack> itemCost = new ArrayList<>();
        ItemStack hand;
        UUID entity;
        String skinName, skinValue, skinSig;
        // runtime only
        final Map<UUID, Integer> seqIdx = new HashMap<>(), textIdx = new HashMap<>();
        final Map<UUID, Long> greeted = new HashMap<>();
        long pausedUntil, nextWander;
        int routeIdx;
    }

    static class IC implements InventoryHolder {
        int npc;
        Inventory inv;

        public Inventory getInventory() {
            return inv;
        }
    }

    static final String[] TRAITS = {"sentinel", "shopkeeper", "lookclose", "gravity", "wander", "pickup", "passive", "aggressive"};

    final JavaPlugin pl;
    final File file;
    final NamespacedKey KEY;
    YamlConfiguration cfg;
    final Map<Integer, Npc> npcs = new HashMap<>();
    final Map<UUID, Integer> sel = new HashMap<>();
    final Map<UUID, Integer> editing = new HashMap<>();
    final Map<UUID, Long> clickCd = new HashMap<>();
    final Random rnd = new Random();
    Shops shops; // set by Brineland after Shops is created

    public Npcs(JavaPlugin pl) {
        this.pl = pl;
        KEY = new NamespacedKey(pl, "npc");
        pl.getDataFolder().mkdirs();
        file = new File(pl.getDataFolder(), "saves.yml");
        load();
        Bukkit.getPluginManager().registerEvents(this, pl);
        for (String c : new String[]{"npc", "template", "citizens"}) {
            PluginCommand pc = pl.getCommand(c);
            pc.setExecutor(this);
            pc.setTabCompleter(this);
        }
        Bukkit.getScheduler().runTask(pl, this::spawnAll);
        Bukkit.getScheduler().runTaskTimer(pl, this::tick, 20, 10);
    }

    // ------------------------------------------------------------ helpers
    static EntityType defType() {
        try {
            return EntityType.valueOf("MANNEQUIN");
        } catch (Exception e) {
            return EntityType.VILLAGER;
        }
    }

    static EntityType type(String s) {
        try {
            EntityType t = EntityType.valueOf(s.toUpperCase());
            return t.isSpawnable() && t.isAlive() ? t : null;
        } catch (Exception e) {
            return null;
        }
    }

    void say(CommandSender s, String m) {
        s.sendMessage(Brineland.P + m);
    }

    int num(String s) {
        try {
            return Integer.parseInt(s.replace("#", ""));
        } catch (Exception e) {
            return -1;
        }
    }

    double dbl(String s) {
        try {
            return Double.parseDouble(s);
        } catch (Exception e) {
            return 0;
        }
    }

    String join(String[] a, int from) {
        return a.length > from ? String.join(" ", Arrays.copyOfRange(a, from, a.length)) : "";
    }

    String fmt(Location l) {
        return l.getWorld().getName() + " " + l.getBlockX() + "," + l.getBlockY() + "," + l.getBlockZ();
    }

    Npc sel(Player p) {
        Integer id = sel.get(p.getUniqueId());
        Npc n = id == null ? null : npcs.get(id);
        if (n == null) say(p, "No NPC selected. Use /npc select (look at one) or sneak + right-click an NPC.");
        return n;
    }

    boolean moving(Npc n) {
        return n.wander || n.follow != null || n.target != null || n.route || (n.aggressive && !n.passive);
    }

    // ------------------------------------------------------------ storage
    void writeProps(String b, Npc n) {
        cfg.set(b + "type", n.type.name());
        cfg.set(b + "look", n.look);
        cfg.set(b + "glow", n.glow);
        cfg.set(b + "gravity", n.gravity);
        cfg.set(b + "wander", n.wander);
        cfg.set(b + "passive", n.passive);
        cfg.set(b + "aggressive", n.aggressive);
        cfg.set(b + "pickup", n.pickup);
        cfg.set(b + "seq", n.seq);
        cfg.set(b + "pauseClick", n.pauseClick);
        cfg.set(b + "pauseRange", n.pauseRange);
        cfg.set(b + "textDelay", n.textDelay);
        cfg.set(b + "textRange", n.textRange);
        cfg.set(b + "expCost", n.expCost);
        cfg.set(b + "openDoors", n.openDoors);
        cfg.set(b + "avoidWater", n.avoidWater);
        cfg.set(b + "pathRange", n.pathRange);
        cfg.set(b + "cmds", n.cmds);
        cfg.set(b + "text", n.text);
        cfg.set(b + "traits", n.traits);
        cfg.set(b + "hand", n.hand);
        cfg.set(b + "itemCost", n.itemCost);
    }

    void readProps(String b, Npc n) {
        try {
            n.type = EntityType.valueOf(cfg.getString(b + "type", n.type == null ? "VILLAGER" : n.type.name()));
        } catch (Exception e) {
            if (n.type == null) n.type = EntityType.VILLAGER;
        }
        n.look = cfg.getBoolean(b + "look", true);
        n.glow = cfg.getBoolean(b + "glow");
        n.gravity = cfg.getBoolean(b + "gravity", true);
        n.wander = cfg.getBoolean(b + "wander");
        n.passive = cfg.getBoolean(b + "passive", true);
        n.aggressive = cfg.getBoolean(b + "aggressive");
        n.pickup = cfg.getBoolean(b + "pickup");
        n.seq = cfg.getBoolean(b + "seq");
        n.pauseClick = cfg.getBoolean(b + "pauseClick");
        n.pauseRange = cfg.getDouble(b + "pauseRange");
        n.textDelay = cfg.getInt(b + "textDelay");
        n.textRange = cfg.getDouble(b + "textRange");
        n.expCost = cfg.getInt(b + "expCost");
        n.openDoors = cfg.getBoolean(b + "openDoors");
        n.avoidWater = cfg.getBoolean(b + "avoidWater");
        n.pathRange = cfg.getDouble(b + "pathRange");
        n.cmds = new ArrayList<>();
        for (String c : cfg.getStringList(b + "cmds")) {
            if (c.startsWith("console:")) c = "c|" + c.substring(8); // old format
            else if (!c.contains("|")) c = "p|" + c;
            n.cmds.add(c);
        }
        n.text = new ArrayList<>(cfg.getStringList(b + "text"));
        n.traits = new ArrayList<>(cfg.getStringList(b + "traits"));
        n.hand = cfg.getItemStack(b + "hand");
        n.itemCost = new ArrayList<>();
        for (Object o : cfg.getList(b + "itemCost", new ArrayList<>())) if (o instanceof ItemStack) n.itemCost.add((ItemStack) o);
    }

    void load() {
        cfg = YamlConfiguration.loadConfiguration(file);
        npcs.clear();
        ConfigurationSection s = cfg.getConfigurationSection("npcs");
        if (s == null) return;
        for (String k : s.getKeys(false)) {
            try {
                String b = "npcs." + k + ".";
                Npc n = new Npc();
                n.id = Integer.parseInt(k);
                n.name = cfg.getString(b + "name", "NPC");
                n.loc = (Location) cfg.get(b + "loc");
                n.follow = cfg.getString(b + "follow");
                n.route = cfg.getBoolean(b + "route");
                n.skinName = cfg.getString(b + "skin.name");
                n.skinValue = cfg.getString(b + "skin.value");
                n.skinSig = cfg.getString(b + "skin.sig");
                String u = cfg.getString(b + "entity");
                if (u != null) n.entity = UUID.fromString(u);
                for (Object o : cfg.getList(b + "path", new ArrayList<>())) if (o instanceof Location) n.path.add((Location) o);
                readProps(b, n);
                if (n.loc != null) npcs.put(n.id, n);
            } catch (Exception ex) {
                pl.getLogger().warning("Skipping broken NPC entry '" + k + "' in saves.yml");
            }
        }
    }

    void save() {
        cfg.set("npcs", null);
        for (Npc n : npcs.values()) {
            String b = "npcs." + n.id + ".";
            cfg.set(b + "name", n.name);
            cfg.set(b + "loc", n.loc);
            cfg.set(b + "follow", n.follow);
            cfg.set(b + "route", n.route);
            cfg.set(b + "skin.name", n.skinName);
            cfg.set(b + "skin.value", n.skinValue);
            cfg.set(b + "skin.sig", n.skinSig);
            cfg.set(b + "path", n.path);
            cfg.set(b + "entity", n.entity == null ? null : n.entity.toString());
            writeProps(b, n);
        }
        try {
            cfg.save(file);
        } catch (IOException e) {
            pl.getLogger().warning("Could not save saves.yml: " + e.getMessage());
        }
    }

    // ------------------------------------------------------------ entities
    Entity find(Npc n) {
        if (n.entity == null || n.loc.getWorld() == null) return null;
        org.bukkit.Chunk ch = n.loc.getChunk();
        ch.load();
        Entity e = Bukkit.getEntity(n.entity);
        if (e != null) return e;
        // after a restart the saved entity can have a new id: adopt the one that is tagged with this NPC id
        for (Entity x : ch.getEntities()) {
            Integer id = x.getPersistentDataContainer().get(KEY, PersistentDataType.INTEGER);
            if (id != null && id == n.id && !x.isDead()) {
                n.entity = x.getUniqueId();
                return x;
            }
        }
        return null;
    }

    void spawn(Npc n) {
        Entity old = find(n);
        if (old != null) old.remove();
        if (n.loc.getWorld() == null) return;
        Entity e = n.loc.getWorld().spawnEntity(n.loc, n.type);
        n.entity = e.getUniqueId();
        apply(n, e);
    }

    /** Mannequins show an "NPC" label and can be pushed: hide the label and pin them (methods may not exist on other versions). */
    void tweak(Entity e) {
        if (!e.getType().name().equals("MANNEQUIN")) return;
        try {
            e.getClass().getMethod("setImmovable", boolean.class).invoke(e, true);
        } catch (Throwable ignored) {
        }
        try {
            e.getClass().getMethod("setDescription", Class.forName("net.kyori.adventure.text.Component")).invoke(e, (Object) null);
        } catch (Throwable ignored) {
        }
    }

    /** Gives a mannequin NPC the skin saved with /npc skin. */
    void applySkin(Npc n, Entity e) {
        if (n.skinValue == null || !e.getType().name().equals("MANNEQUIN")) return;
        try {
            Class<?> rp = Class.forName("io.papermc.paper.datacomponent.item.ResolvableProfile");
            Class<?> bc = Class.forName("io.papermc.paper.datacomponent.item.ResolvableProfile$Builder");
            Object b = rp.getMethod("resolvableProfile").invoke(null);
            try {
                bc.getMethod("name", String.class).invoke(b, n.skinName);
            } catch (Throwable ignored) {
            }
            try {
                bc.getMethod("uuid", UUID.class).invoke(b, UUID.nameUUIDFromBytes(("npc-skin-" + n.skinName).getBytes()));
            } catch (Throwable ignored) {
            }
            bc.getMethod("addProperty", com.destroystokyo.paper.profile.ProfileProperty.class)
                    .invoke(b, new com.destroystokyo.paper.profile.ProfileProperty("textures", n.skinValue, n.skinSig));
            Object prof = bc.getMethod("build").invoke(b);
            e.getClass().getMethod("setProfile", rp).invoke(e, prof);
        } catch (Throwable t) {
            pl.getLogger().warning("NPC skins are not supported on this server version: " + t);
        }
    }

    void apply(Npc n, Entity e) {
        tweak(e);
        applySkin(n, e);
        e.getPersistentDataContainer().set(KEY, PersistentDataType.INTEGER, n.id);
        e.setCustomName(ChatColor.translateAlternateColorCodes('&', n.name));
        e.setCustomNameVisible(true);
        e.setInvulnerable(true);
        e.setSilent(true);
        e.setPersistent(true);
        e.setGlowing(n.glow);
        e.setGravity(n.gravity);
        if (e instanceof LivingEntity le) {
            boolean mv = moving(n);
            le.setAI(mv);
            le.setRemoveWhenFarAway(false);
            le.setCollidable(false);
            le.setCanPickupItems(n.pickup);
            if (le.getEquipment() != null)
                le.getEquipment().setItemInMainHand(n.hand == null ? new ItemStack(Material.AIR) : n.hand);
            if (mv && le instanceof Mob m) {
                try {
                    Bukkit.getMobGoals().removeAllGoals(m);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    void ensure(Npc n) {
        Entity e = find(n);
        if (e == null || e.isDead()) spawn(n);
        else apply(n, e);
    }

    void spawnAll() {
        for (Npc n : npcs.values()) ensure(n);
        save();
    }

    Npc make(String name, Location loc, EntityType t) {
        Npc n = new Npc();
        int id = 1;
        while (npcs.containsKey(id)) id++;
        n.id = id;
        n.name = name;
        n.loc = loc.clone();
        n.type = t;
        npcs.put(id, n);
        spawn(n);
        save();
        return n;
    }

    void delete(Npc n) {
        Entity e = find(n);
        if (e != null) e.remove();
        npcs.remove(n.id);
        if (shops != null) shops.removeLinked(n.id);
        save();
    }

    int clean() {
        int c = 0;
        for (World w : Bukkit.getWorlds())
            for (Entity e : w.getEntities()) {
                Integer id = e.getPersistentDataContainer().get(KEY, PersistentDataType.INTEGER);
                if (id == null) continue;
                Npc n = npcs.get(id);
                if (n == null || !e.getUniqueId().equals(n.entity)) {
                    e.remove();
                    c++;
                }
            }
        return c;
    }

    void pathOpt(Mob m, Npc n) {
        try {
            Class<?> pf = Class.forName("com.destroystokyo.paper.entity.Pathfinder");
            Object o = m.getPathfinder();
            pf.getMethod("setCanOpenDoors", boolean.class).invoke(o, n.openDoors);
            pf.getMethod("setCanPassDoors", boolean.class).invoke(o, n.openDoors);
            pf.getMethod("setCanFloat", boolean.class).invoke(o, !n.avoidWater);
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------ tick: look, text range, movement
    void tick() {
        long now = System.currentTimeMillis();
        for (Npc n : npcs.values()) {
            if (n.entity == null) continue;
            Entity e = Bukkit.getEntity(n.entity);
            if (e == null) continue;
            Location el = e.getLocation();
            Player nearest = null;
            double bd = 64;
            for (Player p : e.getWorld().getPlayers()) {
                double d = p.getLocation().distanceSquared(el);
                if (d < bd) {
                    bd = d;
                    nearest = p;
                }
                if (n.textRange > 0 && !n.text.isEmpty() && d <= n.textRange * n.textRange) {
                    Long g = n.greeted.get(p.getUniqueId());
                    if (g == null || now - g > 60000) {
                        n.greeted.put(p.getUniqueId(), now);
                        speak(n, p, true);
                    }
                }
            }
            if (n.look && nearest != null && !moving(n)) {
                Location t = nearest.getEyeLocation();
                double dx = t.getX() - el.getX(), dz = t.getZ() - el.getZ();
                float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
                float pitch = (float) -Math.toDegrees(Math.atan2(t.getY() - (el.getY() + 1.6), Math.sqrt(dx * dx + dz * dz)));
                e.setRotation(yaw, pitch);
            }
            if (!(e instanceof Mob m) || !moving(n)) continue;
            boolean paused = now < n.pausedUntil;
            if (n.pauseRange > 0)
                for (Player p : e.getWorld().getPlayers())
                    if (p.getLocation().distanceSquared(el) <= n.pauseRange * n.pauseRange) paused = true;
            if (paused) {
                m.getPathfinder().stopPathfinding();
                continue;
            }
            Location goal = null;
            if (n.aggressive && !n.passive) {
                Entity victim = null;
                double best = 144;
                if (n.traits.contains("sentinel")) {
                    for (Entity x : e.getNearbyEntities(10, 4, 10))
                        if (x instanceof Monster && x.getUniqueId() != e.getUniqueId()
                                && x.getLocation().distanceSquared(el) < best) {
                            best = x.getLocation().distanceSquared(el);
                            victim = x;
                        }
                } else {
                    for (Player p : e.getWorld().getPlayers()) {
                        GameMode gm = p.getGameMode();
                        if ((gm == GameMode.SURVIVAL || gm == GameMode.ADVENTURE) && p.getLocation().distanceSquared(el) < best) {
                            best = p.getLocation().distanceSquared(el);
                            victim = p;
                        }
                    }
                }
                if (victim != null) {
                    goal = victim.getLocation();
                    if (best <= 4) {
                        try {
                            ((LivingEntity) e).attack(victim);
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
            if (goal == null && n.follow != null) {
                Player t = Bukkit.getPlayerExact(n.follow);
                if (t != null && t.getWorld() == e.getWorld() && t.getLocation().distance(el) > 3) goal = t.getLocation();
            } else if (goal == null && n.target != null) {
                if (n.target.getWorld() == e.getWorld() && n.target.distance(el) > 1.5) goal = n.target;
                else {
                    n.target = null;
                    ensure(n);
                }
            } else if (goal == null && n.route && n.path.size() > 1) {
                Location w = n.path.get(n.routeIdx % n.path.size());
                if (w.getWorld() == e.getWorld() && w.distance(el) > 1.5) goal = w;
                else n.routeIdx++;
            } else if (goal == null && n.wander && now >= n.nextWander) {
                n.nextWander = now + 4000 + rnd.nextInt(4000);
                goal = n.loc.clone().add(rnd.nextInt(13) - 6, 0, rnd.nextInt(13) - 6);
            }
            if (goal != null && (n.pathRange <= 0 || goal.getWorld() != e.getWorld() || goal.distance(el) <= n.pathRange)) {
                pathOpt(m, n);
                m.getPathfinder().moveTo(goal, 1.0);
            }
        }
    }

    // ------------------------------------------------------------ clicking
    String color(String s) {
        return ChatColor.translateAlternateColorCodes('&', s);
    }

    String line(Npc n, String l) {
        return ChatColor.GRAY + "[" + color(n.name) + ChatColor.GRAY + "] " + ChatColor.WHITE + color(l);
    }

    void speak(Npc n, Player p, boolean all) {
        if (n.text.isEmpty()) return;
        if (all || n.textDelay > 0) {
            for (int i = 0; i < n.text.size(); i++) {
                final String l = n.text.get(i);
                long d = (long) Math.max(0, n.textDelay) * i;
                Bukkit.getScheduler().runTaskLater(pl, () -> {
                    if (p.isOnline()) p.sendMessage(line(n, l));
                }, d);
            }
        } else {
            int i = n.textIdx.merge(p.getUniqueId(), 1, Integer::sum) - 1;
            p.sendMessage(line(n, n.text.get(i % n.text.size())));
        }
    }

    void exec(Player p, String entry) {
        int k = entry.indexOf('|');
        String fl = k < 0 ? "c" : entry.substring(0, k);
        String cmd = (k < 0 ? entry : entry.substring(k + 1)).replace("<p>", p.getName()).replace("{player}", p.getName());
        if (fl.contains("o")) {
            boolean was = p.isOp();
            try {
                if (!was) p.setOp(true);
                p.performCommand(cmd);
            } finally {
                if (!was) p.setOp(false);
            }
        } else if (fl.contains("p")) p.performCommand(cmd);
        else Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd);
    }

    void trigger(Player p, Npc n, boolean right) {
        long now = System.currentTimeMillis();
        Long last = clickCd.get(p.getUniqueId());
        if (last != null && now - last < 250) return;
        clickCd.put(p.getUniqueId(), now);
        if (n.pauseClick) n.pausedUntil = now + 6000;
        List<String> elig = new ArrayList<>();
        for (String c : n.cmds) {
            int k = c.indexOf('|');
            String fl = k < 0 ? "" : c.substring(0, k);
            if (fl.contains("r") && !right) continue;
            if (fl.contains("l") && right) continue;
            elig.add(c);
        }
        if (!elig.isEmpty()) {
            if (n.expCost > 0 && p.getLevel() < n.expCost) {
                say(p, "You need " + n.expCost + " experience levels.");
                return;
            }
            for (ItemStack c : n.itemCost)
                if (!p.getInventory().containsAtLeast(c, c.getAmount())) {
                    say(p, "You need " + c.getAmount() + "x " + c.getType().name().toLowerCase().replace('_', ' ') + ".");
                    return;
                }
            if (n.expCost > 0) p.setLevel(p.getLevel() - n.expCost);
            for (ItemStack c : n.itemCost) p.getInventory().removeItem(c.clone());
            if (n.seq) {
                int i = n.seqIdx.merge(p.getUniqueId(), 1, Integer::sum) - 1;
                exec(p, elig.get(i % elig.size()));
            } else for (String c : elig) exec(p, c);
        }
        if (right) {
            speak(n, p, false);
            if (shops != null) shops.openForNpc(n.id, p);
        }
    }

    @EventHandler
    public void onClick(PlayerInteractEntityEvent e) {
        Integer id = e.getRightClicked().getPersistentDataContainer().get(KEY, PersistentDataType.INTEGER);
        if (id == null) return;
        e.setCancelled(true);
        if (e.getHand() != EquipmentSlot.HAND) return;
        Npc n = npcs.get(id);
        if (n == null) return;
        Player p = e.getPlayer();
        if (p.isSneaking() && p.hasPermission("brineland.admin")) {
            sel.put(p.getUniqueId(), id);
            say(p, "Selected NPC #" + id + " (" + n.name + ").");
            return;
        }
        trigger(p, n, true);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onHit(EntityDamageByEntityEvent e) {
        Integer id = e.getEntity().getPersistentDataContainer().get(KEY, PersistentDataType.INTEGER);
        if (id == null) return;
        e.setCancelled(true);
        if (e.getDamager() instanceof Player p) {
            Npc n = npcs.get(id);
            if (n != null) trigger(p, n, false);
        }
    }

    @EventHandler
    public void onPathEdit(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND || e.getAction() != Action.RIGHT_CLICK_BLOCK || e.getClickedBlock() == null)
            return;
        Integer id = editing.get(e.getPlayer().getUniqueId());
        Npc n = id == null ? null : npcs.get(id);
        if (n == null) return;
        e.setCancelled(true);
        n.path.add(e.getClickedBlock().getLocation().add(0.5, 1, 0.5));
        say(e.getPlayer(), "Waypoint #" + n.path.size() + " added. Run /npc path again to finish.");
    }

    @EventHandler
    public void onIcDrag(InventoryDragEvent e) {
        if (e.getInventory().getHolder() instanceof IC) e.setCancelled(true);
    }

    @EventHandler
    public void onIcClick(InventoryClickEvent e) {
        if (!(e.getInventory().getHolder() instanceof IC)) return;
        e.setCancelled(true);
        int s = e.getRawSlot();
        if (s < 0 || s >= 9) return;
        ItemStack cur = e.getCursor();
        if (cur != null && cur.getType() != Material.AIR) e.getInventory().setItem(s, cur.clone());
        else if (e.isRightClick()) e.getInventory().setItem(s, null);
    }

    @EventHandler
    public void onIcClose(InventoryCloseEvent e) {
        if (!(e.getInventory().getHolder() instanceof IC h)) return;
        Npc n = npcs.get(h.npc);
        if (n == null) return;
        n.itemCost.clear();
        for (ItemStack i : e.getInventory().getContents()) if (i != null && i.getType() != Material.AIR) n.itemCost.add(i.clone());
        save();
        if (e.getPlayer() instanceof Player p) say(p, "Item cost saved (" + n.itemCost.size() + " stack(s)).");
    }

    /** Removes duplicate / ghost NPC entities (e.g. a wandering NPC that was far from its home chunk at restart). */
    @EventHandler
    public void onEntitiesLoad(EntitiesLoadEvent e) {
        for (Entity en : e.getEntities()) {
            Integer id = en.getPersistentDataContainer().get(KEY, PersistentDataType.INTEGER);
            if (id == null) continue;
            Npc n = npcs.get(id);
            if (n == null) Bukkit.getScheduler().runTask(pl, en::remove);
            else if (!en.getUniqueId().equals(n.entity)) {
                Entity cur = n.entity == null ? null : Bukkit.getEntity(n.entity);
                if (cur == null || cur.isDead()) {
                    n.entity = en.getUniqueId();
                    apply(n, en);
                    save();
                } else Bukkit.getScheduler().runTask(pl, en::remove);
            }
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        UUID u = e.getPlayer().getUniqueId();
        editing.remove(u); // path editor must not stay on after logout
        sel.remove(u);
        clickCd.remove(u);
    }

    boolean isBool(String s) {
        return s.equalsIgnoreCase("true") || s.equalsIgnoreCase("false");
    }

    // ------------------------------------------------------------ commands
    @Override
    public boolean onCommand(CommandSender s, Command c, String label, String[] a) {
        switch (c.getName().toLowerCase()) {
            case "npc": return npcCmd(s, a);
            case "template": return templateCmd(s, a);
            default: return citizensCmd(s, a);
        }
    }

    boolean citizensCmd(CommandSender s, String[] a) {
        if (a.length < 1) return false;
        switch (a[0].toLowerCase()) {
            case "save":
                save();
                say(s, "Saved " + npcs.size() + " NPC(s) to saves.yml.");
                break;
            case "reload":
                load();
                spawnAll();
                say(s, "Reloaded saves.yml (" + npcs.size() + " NPCs).");
                break;
            case "clean":
                say(s, "Removed " + clean() + " ghost NPC entity(ies).");
                break;
            default:
                return false;
        }
        return true;
    }

    boolean templateCmd(CommandSender s, String[] a) {
        if (a.length < 1) return false;
        String sub = a[0].toLowerCase();
        if (sub.equals("list")) {
            ConfigurationSection t = cfg.getConfigurationSection("templates");
            say(s, "Templates: " + (t == null || t.getKeys(false).isEmpty() ? "none" : String.join(", ", t.getKeys(false))));
            return true;
        }
        if (a.length < 2) return false;
        String key = a[1].toLowerCase().replaceAll("[^a-z0-9_-]", "");
        String b = "templates." + key + ".";
        if (sub.equals("delete")) {
            cfg.set("templates." + key, null);
            save();
            say(s, "Template deleted.");
            return true;
        }
        if (!(s instanceof Player p)) {
            say(s, "Players only.");
            return true;
        }
        Npc n = sel(p);
        if (n == null) return true;
        if (sub.equals("create")) {
            writeProps(b, n);
            save();
            say(p, "Template '" + key + "' saved from NPC #" + n.id + ".");
        } else if (sub.equals("apply")) {
            if (!cfg.contains("templates." + key)) {
                say(p, "No such template.");
                return true;
            }
            readProps(b, n);
            spawn(n);
            save();
            say(p, "Template '" + key + "' applied to NPC #" + n.id + ".");
        } else return false;
        return true;
    }

    boolean flag(String[] a, boolean cur) {
        for (int i = 1; i < a.length; i++) {
            if (a[i].equalsIgnoreCase("--set") && i + 1 < a.length) return Boolean.parseBoolean(a[i + 1]);
            if (a[i].equalsIgnoreCase("true") || a[i].equalsIgnoreCase("false")) return Boolean.parseBoolean(a[i]);
        }
        return !cur;
    }

    void setTrait(Player p, Npc n, String t, boolean add) {
        if (add && !n.traits.contains(t)) n.traits.add(t);
        if (!add) n.traits.remove(t);
        switch (t) {
            case "sentinel":
                n.aggressive = add;
                n.passive = !add;
                break;
            case "lookclose":
                n.look = add;
                break;
            case "gravity":
                n.gravity = add;
                break;
            case "wander":
                n.wander = add;
                break;
            case "pickup":
                n.pickup = add;
                break;
            case "passive":
                n.passive = add;
                break;
            case "aggressive":
                n.aggressive = add;
                break;
            case "shopkeeper":
                if (shops == null) break;
                Shops.Shop sh = shops.forNpc(n.id);
                if (add && sh == null) shops.create(p, n.loc, EntityType.VILLAGER, true, n.id);
                else if (!add && sh != null) shops.remove(sh);
                break;
            default:
                break;
        }
    }

    boolean npcCmd(CommandSender s, String[] a) {
        if (a.length < 1) return false;
        String sub = a[0].toLowerCase();
        if (sub.equals("list")) {
            if (npcs.isEmpty()) say(s, "No NPCs yet.");
            for (Npc n : new TreeMap<>(npcs).values())
                s.sendMessage(ChatColor.GRAY + " #" + n.id + " " + ChatColor.WHITE + n.name + ChatColor.GRAY + " ["
                        + n.type.name().toLowerCase() + "] " + fmt(n.loc));
            return true;
        }
        if (!(s instanceof Player p)) {
            say(s, "Players only.");
            return true;
        }
        if (sub.equals("create")) {
            if (a.length < 2) return false;
            EntityType t = a.length > 2 ? type(a[2]) : defType();
            if (t == null) {
                say(p, "Unknown or unspawnable mob type.");
                return true;
            }
            Npc n = make(a[1].replace('_', ' '), p.getLocation(), t);
            sel.put(p.getUniqueId(), n.id);
            say(p, "Created NPC #" + n.id + " (" + n.name + "). It is now selected.");
            return true;
        }
        if (sub.equals("select")) {
            Npc n = null;
            if (a.length > 1) n = npcs.get(num(a[1]));
            else {
                RayTraceResult r = p.getWorld().rayTraceEntities(p.getEyeLocation(), p.getEyeLocation().getDirection(),
                        10, 0.5, en -> en.getPersistentDataContainer().has(KEY, PersistentDataType.INTEGER));
                if (r != null && r.getHitEntity() != null)
                    n = npcs.get(r.getHitEntity().getPersistentDataContainer().get(KEY, PersistentDataType.INTEGER));
            }
            if (n == null) {
                say(p, "NPC not found. Look at one or use /npc select <id>.");
                return true;
            }
            sel.put(p.getUniqueId(), n.id);
            say(p, "Selected NPC #" + n.id + " (" + n.name + ").");
            return true;
        }
        Npc n = sel(p);
        if (n == null) return true;
        switch (sub) {
            case "remove":
                delete(n);
                sel.remove(p.getUniqueId());
                say(p, "NPC removed.");
                return true;
            case "rename":
                if (a.length < 2) return false;
                n.name = join(a, 1);
                ensure(n);
                break;
            case "tphere": {
                Entity e = find(n);
                Location l = p.getLocation();
                l.setYaw(n.loc.getYaw());
                l.setPitch(n.loc.getPitch());
                n.loc = l;
                if (e != null) e.teleport(l);
                else spawn(n);
                break;
            }
            case "move": {
                n.loc = p.getLocation();
                Entity e = find(n);
                if (e != null) e.teleport(n.loc);
                else spawn(n);
                break;
            }
            case "tp":
                p.teleport(n.loc);
                return true;
            case "type": {
                if (a.length < 2) return false;
                EntityType t = type(a[1]);
                if (t == null) {
                    say(p, "Unknown or unspawnable mob type.");
                    return true;
                }
                n.type = t;
                spawn(n);
                break;
            }
            case "lookclose":
            case "look":
                n.look = !n.look;
                say(p, "Look-close " + (n.look ? "on." : "off."));
                break;
            case "glow":
                n.glow = !n.glow;
                ensure(n);
                break;
            case "skin": {
                if (a.length < 2) return false;
                if (!n.type.name().equals("MANNEQUIN")) {
                    say(p, "Skins only work on the player-like NPC type (the default one, 'mannequin').");
                    return true;
                }
                if (a[1].equalsIgnoreCase("reset")) {
                    n.skinName = null;
                    n.skinValue = null;
                    n.skinSig = null;
                    spawn(n);
                    break;
                }
                final Npc target = n;
                final String nm = a[1];
                say(p, "Looking up the skin of " + nm + "...");
                Bukkit.getScheduler().runTaskAsynchronously(pl, () -> {
                    com.destroystokyo.paper.profile.ProfileProperty tx = null;
                    try {
                        com.destroystokyo.paper.profile.PlayerProfile pr = Bukkit.createProfile(nm);
                        if (pr.complete(true))
                            for (com.destroystokyo.paper.profile.ProfileProperty pp : pr.getProperties()) if (pp.getName().equals("textures")) tx = pp;
                    } catch (Exception ignored) {
                    }
                    final com.destroystokyo.paper.profile.ProfileProperty fin = tx;
                    Bukkit.getScheduler().runTask(pl, () -> {
                        if (fin == null) {
                            say(p, "No Minecraft account named '" + nm + "' was found.");
                            return;
                        }
                        target.skinName = nm;
                        target.skinValue = fin.getValue();
                        target.skinSig = fin.getSignature();
                        spawn(target);
                        save();
                        say(p, "NPC #" + target.id + " now wears the skin of " + nm + ".");
                    });
                });
                return true;
            }
            case "hand": {
                ItemStack h = p.getInventory().getItemInMainHand();
                n.hand = h.getType() == Material.AIR ? null : h.clone();
                ensure(n);
                break;
            }
            case "wander":
                n.wander = !n.wander;
                n.follow = null;
                n.target = null;
                n.route = false;
                ensure(n);
                say(p, "Wander " + (n.wander ? "on." : "off."));
                break;
            case "follow": {
                if (n.follow != null && a.length < 2) n.follow = null;
                else n.follow = a.length > 1 ? a[1] : p.getName();
                n.target = null;
                n.route = false;
                ensure(n);
                say(p, n.follow == null ? "NPC stopped following." : "NPC follows " + n.follow + ".");
                break;
            }
            case "pathto": {
                if (a.length < 2) return false;
                Location t;
                String w = a[1].toLowerCase();
                if (w.equals("me") || w.equals("here")) t = p.getLocation();
                else if (w.equals("cursor")) {
                    org.bukkit.block.Block bl = p.getTargetBlockExact(80);
                    if (bl == null) {
                        say(p, "Look at a block.");
                        return true;
                    }
                    t = bl.getLocation().add(0.5, 1, 0.5);
                } else if (a.length >= 4) t = new Location(p.getWorld(), dbl(a[1]), dbl(a[2]), dbl(a[3]));
                else return false;
                n.target = t;
                n.follow = null;
                n.route = false;
                ensure(n);
                say(p, "NPC is walking to the target.");
                break;
            }
            case "path": {
                if (editing.remove(p.getUniqueId()) != null) {
                    n.route = n.path.size() > 1;
                    n.follow = null;
                    n.target = null;
                    ensure(n);
                    say(p, n.route ? "Path saved. The NPC walks the route." : "Need at least 2 waypoints.");
                } else {
                    n.path.clear();
                    n.route = false;
                    editing.put(p.getUniqueId(), n.id);
                    say(p, "Path editor ON: right-click blocks to add waypoints. Run /npc path again to finish.");
                }
                break;
            }
            case "pathopt": {
                for (int i = 1; i < a.length; i++) {
                    switch (a[i].toLowerCase()) {
                        case "--avoid-water":
                            n.avoidWater = i + 1 < a.length && isBool(a[i + 1]) ? Boolean.parseBoolean(a[++i]) : true;
                            break;
                        case "--open-doors":
                            n.openDoors = i + 1 < a.length && isBool(a[i + 1]) ? Boolean.parseBoolean(a[++i]) : true;
                            break;
                        case "--path-range":
                            if (i + 1 < a.length) n.pathRange = dbl(a[++i]);
                            break;
                        default: break;
                    }
                }
                say(p, "Path options: avoid-water=" + n.avoidWater + ", open-doors=" + n.openDoors + ", path-range=" + n.pathRange);
                break;
            }
            case "pausepathfinding": {
                boolean any = false;
                for (int i = 1; i < a.length; i++) {
                    if (a[i].equalsIgnoreCase("--click")) {
                        n.pauseClick = true;
                        any = true;
                    } else if (a[i].equalsIgnoreCase("--range") && i + 1 < a.length) {
                        n.pauseRange = dbl(a[++i]);
                        any = true;
                    }
                }
                if (!any) {
                    n.pauseClick = !n.pauseClick;
                    n.pauseRange = 0;
                }
                say(p, "Pause on click: " + n.pauseClick + ", pause range: " + n.pauseRange);
                break;
            }
            case "passive":
                n.passive = flag(a, n.passive);
                ensure(n);
                say(p, "Passive: " + n.passive);
                break;
            case "aggressive":
                n.aggressive = flag(a, n.aggressive);
                ensure(n);
                say(p, "Aggressive: " + n.aggressive + (n.passive ? " (turn passive off to make it attack)" : ""));
                break;
            case "pickupitems":
                n.pickup = flag(a, n.pickup);
                ensure(n);
                say(p, "Pick up items: " + n.pickup);
                break;
            case "trait": {
                if (a.length < 2) return false;
                String act = a[1].toLowerCase();
                if (act.equals("list")) {
                    say(p, "Traits: " + String.join(", ", TRAITS) + " | on this NPC: " + n.traits);
                    return true;
                }
                if (a.length < 3 || (!act.equals("add") && !act.equals("remove"))) return false;
                String t = a[2].toLowerCase();
                if (!Arrays.asList(TRAITS).contains(t)) {
                    say(p, "Unknown trait. Use /npc trait list.");
                    return true;
                }
                setTrait(p, n, t, act.equals("add"));
                ensure(n);
                break;
            }
            case "text": {
                if (a.length < 2) return false;
                switch (a[1].toLowerCase()) {
                    case "add":
                        if (a.length < 3) return false;
                        n.text.add(join(a, 2));
                        break;
                    case "edit": {
                        int i = a.length > 3 ? num(a[2]) - 1 : -1;
                        if (i < 0 || i >= n.text.size()) return false;
                        n.text.set(i, join(a, 3));
                        break;
                    }
                    case "remove": {
                        int i = a.length > 2 ? num(a[2]) - 1 : -1;
                        if (i < 0 || i >= n.text.size()) return false;
                        n.text.remove(i);
                        break;
                    }
                    case "list":
                        for (int i = 0; i < n.text.size(); i++) say(p, (i + 1) + ". " + n.text.get(i));
                        return true;
                    case "clear":
                        n.text.clear();
                        break;
                    case "delay":
                        if (a.length < 3) return false;
                        n.textDelay = Math.max(0, num(a[2]));
                        break;
                    case "range":
                        if (a.length < 3) return false;
                        n.textRange = Math.max(0, dbl(a[2]));
                        break;
                    default:
                        return false;
                }
                break;
            }
            case "command": {
                if (a.length < 2) return false;
                switch (a[1].toLowerCase()) {
                    case "add": {
                        StringBuilder fl = new StringBuilder();
                        int i = 2;
                        while (i < a.length && a[i].startsWith("-") && a[i].length() == 2) {
                            fl.append(a[i].charAt(1));
                            i++;
                        }
                        if (i >= a.length) return false;
                        String cmd = join(a, i);
                        if (cmd.startsWith("/")) cmd = cmd.substring(1);
                        n.cmds.add((fl.length() == 0 ? "c" : fl.toString()) + "|" + cmd);
                        break;
                    }
                    case "remove": {
                        int i = a.length > 2 ? num(a[2]) - 1 : -1;
                        if (i < 0 || i >= n.cmds.size()) {
                            say(p, "Use /npc command list to see the ids.");
                            return true;
                        }
                        n.cmds.remove(i);
                        break;
                    }
                    case "list":
                        for (int i = 0; i < n.cmds.size(); i++) say(p, (i + 1) + ". " + n.cmds.get(i));
                        if (n.cmds.isEmpty()) say(p, "No commands. Flags: -p player, -o op, -r right-click only, -l left-click only.");
                        return true;
                    case "clear":
                        n.cmds.clear();
                        break;
                    case "cost":
                        say(p, "Money costs are not supported: Brineland has no money system. Use expcost or itemcost.");
                        return true;
                    case "expcost":
                        if (a.length < 3) return false;
                        n.expCost = Math.max(0, num(a[2]));
                        break;
                    case "itemcost": {
                        IC h = new IC();
                        h.npc = n.id;
                        h.inv = Bukkit.createInventory(h, 9, ChatColor.GOLD + "Required items");
                        for (ItemStack i : n.itemCost) h.inv.addItem(i.clone());
                        p.openInventory(h.inv);
                        say(p, "Click a slot holding an item on your cursor to set it. Right-click to clear. Close to save.");
                        return true;
                    }
                    case "sequential":
                    case "cycle":
                        n.seq = !n.seq;
                        say(p, "Sequential commands: " + n.seq);
                        break;
                    default:
                        return false;
                }
                break;
            }
            default:
                return false;
        }
        save();
        say(p, "NPC #" + n.id + " updated.");
        return true;
    }

    // ------------------------------------------------------------ tab completion
    @Override
    public List<String> onTabComplete(CommandSender s, Command c, String l, String[] a) {
        List<String> o = new ArrayList<>();
        String cn = c.getName().toLowerCase();
        if (cn.equals("citizens")) {
            if (a.length == 1) o.addAll(Tab.of("save", "reload", "clean"));
        } else if (cn.equals("template")) {
            if (a.length == 1) o.addAll(Tab.of("create", "apply", "delete", "list"));
            else if (a.length == 2 && (a[0].equalsIgnoreCase("apply") || a[0].equalsIgnoreCase("delete"))) {
                ConfigurationSection t = cfg.getConfigurationSection("templates");
                if (t != null) o.addAll(t.getKeys(false));
            }
        } else if (a.length == 1) {
            o.addAll(Tab.of("create", "remove", "select", "list", "rename", "tphere", "tp", "move", "type", "lookclose",
                    "look", "glow", "hand", "skin", "wander", "follow", "path", "pathto", "pathopt", "pausepathfinding", "passive",
                    "aggressive", "pickupitems", "command", "text", "trait"));
        } else {
            String sub = a[0].toLowerCase();
            if (a.length == 2) {
                switch (sub) {
                    case "command": o.addAll(Tab.of("add", "remove", "list", "clear", "cost", "expcost", "itemcost", "sequential", "cycle")); break;
                    case "text": o.addAll(Tab.of("add", "edit", "remove", "list", "clear", "delay", "range")); break;
                    case "trait": o.addAll(Tab.of("add", "remove", "list")); break;
                    case "pathto": o.addAll(Tab.of("me", "here", "cursor")); break;
                    case "pathopt": o.addAll(Tab.of("--avoid-water", "--open-doors", "--path-range")); break;
                    case "pausepathfinding": o.addAll(Tab.of("--click", "--range")); break;
                    case "passive": case "pickupitems": o.addAll(Tab.of("--set", "true", "false")); break;
                    case "aggressive": o.addAll(Tab.of("true", "false")); break;
                    case "follow": case "skin": o.addAll(Tab.players()); break;
                    case "type": case "create": break;
                    case "select": for (Integer id : npcs.keySet()) o.add(String.valueOf(id)); break;
                    default: break;
                }
                if (sub.equals("type")) for (EntityType t : EntityType.values())
                    if (t.isSpawnable() && t.isAlive()) o.add(t.name().toLowerCase());
            } else if (a.length == 3) {
                if (sub.equals("create")) for (EntityType t : EntityType.values())
                    if (t.isSpawnable() && t.isAlive()) o.add(t.name().toLowerCase());
                if (sub.equals("trait") && !a[1].equalsIgnoreCase("list")) o.addAll(Arrays.asList(TRAITS));
                if (sub.equals("command") && a[1].equalsIgnoreCase("add")) o.addAll(Tab.of("-p", "-o", "-r", "-l"));
            }
        }
        return Tab.filter(o, a);
    }
        }
