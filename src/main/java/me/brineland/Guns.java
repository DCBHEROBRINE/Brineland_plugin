package me.brineland;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.entity.*;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockDamageEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.*;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

import java.util.*;

/**
 * Rivals guns: named sticks with resource-pack models, skins, durability and a magazine + reserve ammo.
 * Left-click = shoot, right-click = reload. Guns only work inside a live match (or outside the arena world).
 */
public class Guns implements Listener, CommandExecutor, TabCompleter {

    /** true while a gun is dealing damage, so the anti-cheat does not flag the hit as "reach". */
    public static volatile boolean SHOOTING = false;

    static class Gun {
        final String id, name, slot, rarity;
        final int price, maxDur, mag, pellets, burst, burstDelay, cooldown, reload;
        final double dmg, spread, range, head;

        Gun(String id, String name, String slot, String rarity, int price, int maxDur, int mag, double dmg, int pellets,
            int burst, int burstDelay, int cooldown, int reload, double spread, double range, double head) {
            this.id = id;
            this.name = name;
            this.slot = slot;
            this.rarity = rarity;
            this.price = price;
            this.maxDur = maxDur;
            this.mag = mag;
            this.dmg = dmg;
            this.pellets = pellets;
            this.burst = burst;
            this.burstDelay = burstDelay;
            this.cooldown = cooldown;
            this.reload = reload;
            this.spread = spread;
            this.range = range;
            this.head = head;
        }
    }

    static final Map<String, Gun> GUNS = new LinkedHashMap<>();

    static void reg(Gun g) {
        GUNS.put(g.id, g);
    }

    static {
        //  id, name, slot, rarity, price, durability, mag, dmg, pellets, burst, burstDelay, cooldown, reload, spread, range, headshot
        reg(new Gun("pistol", "G17 Pistol", "secondary", "COMMON", 0, 2500, 15, 4.0, 1, 1, 0, 4, 35, 1.5, 40, 1.8));
        reg(new Gun("revolver", "Colt Revolver", "secondary", "UNCOMMON", 600, 1500, 6, 8.0, 1, 1, 0, 10, 50, 1.0, 50, 1.8));
        reg(new Gun("deagle", "Desert Eagle", "secondary", "RARE", 900, 1400, 7, 9.0, 1, 1, 0, 12, 45, 1.2, 55, 2.0));
        reg(new Gun("mp5", "MP5", "primary", "COMMON", 0, 3000, 30, 3.0, 1, 5, 1, 10, 40, 3.5, 40, 1.5));
        reg(new Gun("uzi", "Micro Uzi", "primary", "UNCOMMON", 700, 2200, 25, 2.6, 1, 4, 1, 8, 35, 5.0, 30, 1.4));
        reg(new Gun("vector", "Vector SMG", "primary", "RARE", 1400, 2600, 33, 3.2, 1, 5, 1, 9, 38, 3.0, 38, 1.5));
        reg(new Gun("ak47", "AK-47", "primary", "RARE", 1200, 2500, 30, 5.0, 1, 3, 2, 12, 60, 2.5, 60, 1.7));
        reg(new Gun("m4", "Assault Rifle", "primary", "RARE", 1500, 2600, 30, 4.2, 1, 3, 2, 10, 50, 2.0, 70, 1.6));
        reg(new Gun("scar", "Burst Rifle", "primary", "EPIC", 2200, 2400, 20, 6.0, 1, 2, 2, 12, 55, 1.5, 75, 1.8));
        reg(new Gun("shotgun", "Pump Shotgun", "primary", "UNCOMMON", 1000, 1200, 6, 2.4, 8, 1, 0, 22, 60, 7.0, 22, 1.3));
        reg(new Gun("sniper", "AWP Sniper", "primary", "EPIC", 2500, 1200, 5, 16.0, 1, 1, 0, 35, 70, 0.1, 150, 2.2));
        reg(new Gun("minigun", "Minigun", "primary", "LEGENDARY", 4000, 3500, 100, 2.5, 1, 15, 1, 30, 100, 5.0, 50, 1.2));
    }

    /** id, name, chat color, price */
    static final String[][] SKINS = {
            {"default", "Standard", "WHITE", "0"}, {"gold", "Gold Plated", "GOLD", "1000"},
            {"neon", "Neon Pulse", "AQUA", "1200"}, {"crimson", "Crimson Fury", "RED", "1400"},
            {"frost", "Frostbite", "BLUE", "1600"}, {"camo", "Jungle Camo", "GREEN", "1800"},
            {"void", "Void Walker", "DARK_PURPLE", "3000"}, {"dragon", "Dragon Scale", "DARK_RED", "5000"}};

    final Brineland pl;
    final NamespacedKey GUN, GID, MAG, RES, DUR, SKIN, KNIFE, NPC_KEY, SHOP_KEY;
    final Map<UUID, Long> lastShot = new HashMap<>();
    final Map<String, BukkitTask> reloading = new HashMap<>();
    final Random rnd = new Random();

    public Guns(Brineland pl) {
        this.pl = pl;
        GUN = new NamespacedKey(pl, "gun");
        GID = new NamespacedKey(pl, "gun_uid");
        MAG = new NamespacedKey(pl, "gun_mag");
        RES = new NamespacedKey(pl, "gun_reserve");
        DUR = new NamespacedKey(pl, "gun_dur");
        SKIN = new NamespacedKey(pl, "gun_skin");
        KNIFE = new NamespacedKey(pl, "knife");
        NPC_KEY = new NamespacedKey(pl, "npc");
        SHOP_KEY = new NamespacedKey(pl, "shop");
        Bukkit.getPluginManager().registerEvents(this, pl);
        PluginCommand pc = pl.getCommand("gun");
        if (pc != null) {
            pc.setExecutor(this);
            pc.setTabCompleter(this);
        }
        Bukkit.getScheduler().runTaskTimer(pl, this::heavyTick, 10, 10);
    }

    // ------------------------------------------------------------ names and items
    static String[] skinDef(String id) {
        for (String[] s : SKINS) if (s[0].equalsIgnoreCase(id)) return s;
        return SKINS[0];
    }

    static ChatColor skinColor(String id) {
        try {
            return ChatColor.valueOf(skinDef(id)[2]);
        } catch (Exception e) {
            return ChatColor.WHITE;
        }
    }

    static ChatColor rarityColor(String r) {
        switch (r) {
            case "UNCOMMON": return ChatColor.GREEN;
            case "RARE": return ChatColor.BLUE;
            case "EPIC": return ChatColor.DARK_PURPLE;
            case "LEGENDARY": return ChatColor.GOLD;
            default: return ChatColor.GRAY;
        }
    }

    static String modelId(String gun, String skin) {
        return gun + "_" + skin;
    }

    /** Builds a gun item. dur<0 means full durability. */
    public ItemStack gunItem(String id, String skin, int dur, boolean fullAmmo) {
        Gun g = GUNS.get(id.toLowerCase());
        if (g == null) return null;
        skin = skinDef(skin)[0];
        ItemStack it = new ItemStack(Material.STICK);
        ItemMeta m = it.getItemMeta();
        var c = m.getPersistentDataContainer();
        c.set(GUN, PersistentDataType.STRING, g.id);
        c.set(GID, PersistentDataType.STRING, UUID.randomUUID().toString());
        c.set(SKIN, PersistentDataType.STRING, skin);
        c.set(MAG, PersistentDataType.INTEGER, g.mag);
        c.set(RES, PersistentDataType.INTEGER, fullAmmo ? g.mag * (g.id.equals("minigun") ? 2 : 4) : 0);
        c.set(DUR, PersistentDataType.INTEGER, dur < 0 ? g.maxDur : Math.min(dur, g.maxDur));
        m.setItemModel(new NamespacedKey("brineland", modelId(g.id, skin)));
        style(m, g, skin, g.mag, fullAmmo ? g.mag * (g.id.equals("minigun") ? 2 : 4) : 0, dur < 0 ? g.maxDur : dur, false);
        it.setItemMeta(m);
        return it;
    }

    public ItemStack knifeItem(String skin) {
        skin = skinDef(skin)[0];
        ItemStack it = new ItemStack(Material.IRON_SWORD);
        ItemMeta m = it.getItemMeta();
        m.setDisplayName(skinColor(skin) + "" + ChatColor.BOLD + "Combat Knife");
        m.setLore(Arrays.asList(ChatColor.GRAY + "Melee weapon.", ChatColor.GRAY + "Skin: " + skinColor(skin) + skinDef(skin)[1]));
        m.setUnbreakable(true);
        m.getPersistentDataContainer().set(KNIFE, PersistentDataType.STRING, skin);
        m.setItemModel(new NamespacedKey("brineland", "knife_" + skin));
        it.setItemMeta(m);
        return it;
    }

    /** Menu icon of a gun with a given skin (no gun data on it). */
    public ItemStack icon(String id, String skin) {
        ItemStack it = new ItemStack(Material.STICK);
        ItemMeta m = it.getItemMeta();
        m.setItemModel(new NamespacedKey("brineland", modelId(id, skin)));
        it.setItemMeta(m);
        return it;
    }

    String bar(int cur, int max) {
        int n = 10, f = max <= 0 ? 0 : (int) Math.round(10.0 * cur / max);
        ChatColor c = cur * 4 < max ? ChatColor.RED : cur * 2 < max ? ChatColor.YELLOW : ChatColor.GREEN;
        StringBuilder sb = new StringBuilder(c.toString());
        for (int i = 0; i < n; i++) sb.append(i < f ? "|" : ChatColor.DARK_GRAY + "|").append(i == f - 1 ? ChatColor.DARK_GRAY.toString() : "");
        return sb.toString();
    }

    void style(ItemMeta m, Gun g, String skin, int mag, int reserve, int dur, boolean reloadingNow) {
        String status = dur <= 0 ? ChatColor.DARK_RED + "BROKEN" : reloadingNow ? ChatColor.YELLOW + "Reloading..."
                : mag <= 0 ? ChatColor.RED + "EMPTY" : ChatColor.GREEN + "Ready";
        ChatColor sc = skinColor(skin);
        m.setDisplayName(sc + "" + ChatColor.BOLD + g.name + " " + ChatColor.GRAY + "[" + ChatColor.WHITE + mag + ChatColor.GRAY + "/"
                + g.mag + "] " + ChatColor.DARK_GRAY + "| " + ChatColor.WHITE + reserve);
        List<String> l = new ArrayList<>();
        l.add(rarityColor(g.rarity) + g.rarity + ChatColor.GRAY + " " + g.slot + "  " + sc + skinDef(skin)[1]);
        l.add(ChatColor.GRAY + "Status: " + status);
        l.add(ChatColor.GRAY + "Durability: " + bar(dur, g.maxDur) + ChatColor.GRAY + " " + dur + "/" + g.maxDur);
        l.add(ChatColor.GRAY + "Damage: " + ChatColor.WHITE + g.dmg + (g.pellets > 1 ? " x" + g.pellets : "") + (g.burst > 1 ? " x" + g.burst + " burst" : "")
                + ChatColor.GRAY + "  Range: " + ChatColor.WHITE + (int) g.range);
        l.add("");
        l.add(ChatColor.GREEN + "Left-click: shoot  " + ChatColor.YELLOW + "Right-click: reload");
        if (g.id.equals("sniper")) l.add(ChatColor.GREEN + "Sneak: zoom and aim");
        if (g.id.equals("minigun")) l.add(ChatColor.RED + "Heavy: slows you down");
        m.setLore(l);
    }

    String gunId(ItemStack it) {
        if (it == null || it.getType() == Material.AIR || !it.hasItemMeta()) return null;
        return it.getItemMeta().getPersistentDataContainer().get(GUN, PersistentDataType.STRING);
    }

    String gid(ItemStack it) {
        return it == null || !it.hasItemMeta() ? null : it.getItemMeta().getPersistentDataContainer().get(GID, PersistentDataType.STRING);
    }

    int geti(ItemStack it, NamespacedKey k) {
        Integer v = it.getItemMeta().getPersistentDataContainer().get(k, PersistentDataType.INTEGER);
        return v == null ? 0 : v;
    }

    String skinOf(ItemStack it) {
        String s = it.getItemMeta().getPersistentDataContainer().get(SKIN, PersistentDataType.STRING);
        return s == null ? "default" : s;
    }

    void write(Player p, int slot, ItemStack it, Gun g, int mag, int res, int dur, boolean reloadingNow) {
        ItemMeta m = it.getItemMeta();
        var c = m.getPersistentDataContainer();
        c.set(MAG, PersistentDataType.INTEGER, mag);
        c.set(RES, PersistentDataType.INTEGER, res);
        c.set(DUR, PersistentDataType.INTEGER, dur);
        style(m, g, skinOf(it), mag, res, dur, reloadingNow);
        it.setItemMeta(m);
        p.getInventory().setItem(slot, it);
    }

    void sound(Location l, String key, float vol, float pitch) {
        l.getWorld().playSound(l, key, vol, pitch);
    }

    void msg(Player p, String text, NamedTextColor c) {
        p.sendActionBar(Component.text(text, c));
    }

    // ------------------------------------------------------------ match kit and durability sync
    /** Gives the player's saved loadout (guns with their skins, durability and full ammo) plus the knife. */
    public void giveLoadout(Player p) {
        Data d = pl.data;
        UUID u = p.getUniqueId();
        p.getInventory().clear();
        String prim = d.primary(u), sec = d.secondary(u);
        String[] want = {prim, sec};
        for (int i = 0; i < 2; i++) {
            String id = want[i];
            Gun g = GUNS.get(id);
            if (g == null || !d.ownsGun(u, id) || d.dur(u, id) <= 0) {
                String fb = i == 0 ? "mp5" : "pistol";
                if (g != null && d.dur(u, id) <= 0) p.sendMessage(Brineland.P + g.name + " is broken. Using " + GUNS.get(fb).name + " this match. Repair it at the Armory.");
                id = fb;
                g = GUNS.get(fb);
            }
            ItemStack it = gunItem(id, d.skin(u, id), d.dur(u, id), true);
            if (it != null) p.getInventory().setItem(i, it);
        }
        p.getInventory().setItem(2, knifeItem(d.skin(u, "knife")));
        p.getInventory().setHeldItemSlot(0);
    }

    /** Copies the durability of every gun the player carries back into saved data. */
    public void syncDurability(Player p) {
        for (ItemStack it : p.getInventory().getContents()) {
            String id = gunId(it);
            if (id != null) pl.data.setDur(p.getUniqueId(), id, geti(it, DUR));
        }
    }

    // ------------------------------------------------------------ shooting
    boolean locked(Player p) {
        return pl.auth != null && pl.auth.isLocked(p);
    }

    boolean allowed(Player p) {
        return pl.arena == null || pl.arena.canShoot(p);
    }

    @EventHandler
    public void onInteract(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND) return;
        Player p = e.getPlayer();
        ItemStack it = e.getItem();
        String id = gunId(it);
        if (id == null) return;
        Gun g = GUNS.get(id);
        if (g == null || locked(p)) return;
        Action a = e.getAction();
        if (a == Action.LEFT_CLICK_AIR || a == Action.LEFT_CLICK_BLOCK) {
            e.setCancelled(true);
            fire(p, it, g);
        } else if (a == Action.RIGHT_CLICK_AIR || a == Action.RIGHT_CLICK_BLOCK) {
            if (a == Action.RIGHT_CLICK_BLOCK && e.getClickedBlock() != null && e.getClickedBlock().getType().isInteractable()
                    && !p.isSneaking()) return;
            e.setCancelled(true);
            reload(p, it, g);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onMelee(EntityDamageByEntityEvent e) {
        if (SHOOTING || e.getCause() != EntityDamageEvent.DamageCause.ENTITY_ATTACK || !(e.getDamager() instanceof Player p)) return;
        ItemStack it = p.getInventory().getItemInMainHand();
        String id = gunId(it);
        if (id == null) return;
        e.setCancelled(true);
        Gun g = GUNS.get(id);
        if (g != null && !locked(p)) fire(p, it, g);
    }

    @EventHandler
    public void onBlockDamage(BlockDamageEvent e) {
        if (gunId(e.getPlayer().getInventory().getItemInMainHand()) != null) e.setCancelled(true);
    }

    @EventHandler
    public void onPlace(BlockPlaceEvent e) {
        if (gunId(e.getItemInHand()) != null) e.setCancelled(true);
    }

    void fire(Player p, ItemStack it, Gun g) {
        if (!allowed(p)) return;
        long now = System.currentTimeMillis();
        Long last = lastShot.get(p.getUniqueId());
        if (last != null && now - last < g.cooldown * 50L) return;
        String gid = gid(it);
        if (gid != null && reloading.containsKey(gid)) {
            msg(p, "Reloading...", NamedTextColor.YELLOW);
            return;
        }
        int dur = geti(it, DUR), mag = geti(it, MAG), res = geti(it, RES);
        lastShot.put(p.getUniqueId(), now);
        if (dur <= 0) {
            sound(p.getLocation(), "entity.item.break", 0.6f, 1.4f);
            msg(p, g.name + " is BROKEN - repair it at the Armory", NamedTextColor.DARK_RED);
            return;
        }
        if (mag <= 0) {
            sound(p.getLocation(), "block.lever.click", 1f, 1.6f);
            msg(p, "EMPTY - right-click to reload", NamedTextColor.RED);
            return;
        }
        int shots = Math.min(g.burst, mag);
        write(p, p.getInventory().getHeldItemSlot(), it, g, mag - shots, res, dur - 1, false);
        for (int i = 0; i < shots; i++) {
            if (i == 0) shootOnce(p, g);
            else Bukkit.getScheduler().runTaskLater(pl, () -> {
                if (p.isOnline() && !p.isDead() && p.getGameMode() != GameMode.SPECTATOR) shootOnce(p, g);
            }, (long) i * Math.max(1, g.burstDelay));
        }
        msg(p, g.name + "  " + (mag - shots) + "/" + g.mag + "  |  reserve " + res, NamedTextColor.GOLD);
    }

    void shootOnce(Player p, Gun g) {
        Location eye = p.getEyeLocation();
        Vector base = eye.getDirection();
        double spread = g.spread * (p.isSneaking() ? 0.5 : 1.0);
        for (int k = 0; k < g.pellets; k++) hitscan(p, p, eye, spread(base, spread), g.dmg, g.range, g.head, k == 0 || g.pellets <= 3);
        p.getWorld().spawnParticle(Particle.FLAME, eye.clone().add(base.clone().multiply(0.8)), 2, 0.02, 0.02, 0.02, 0.01);
        switch (g.id) {
            case "shotgun":
                sound(eye, "entity.generic.explode", 0.7f, 1.6f);
                break;
            case "sniper":
                sound(eye, "entity.generic.explode", 1f, 1.9f);
                break;
            case "revolver":
            case "deagle":
                sound(eye, "entity.firework_rocket.blast", 1.2f, 0.7f);
                break;
            default:
                sound(eye, "entity.firework_rocket.blast", 0.9f, 1.1f);
                break;
        }
    }

    Vector spread(Vector base, double deg) {
        if (deg <= 0.05) return base.clone();
        double a = rnd.nextDouble() * Math.PI * 2;
        double rad = Math.tan(Math.toRadians(deg)) * Math.sqrt(rnd.nextDouble());
        Vector up = Math.abs(base.getY()) > 0.99 ? new Vector(1, 0, 0) : new Vector(0, 1, 0);
        Vector right = base.clone().crossProduct(up).normalize();
        Vector up2 = right.clone().crossProduct(base).normalize();
        return base.clone().add(right.multiply(Math.cos(a) * rad)).add(up2.multiply(Math.sin(a) * rad)).normalize();
    }

    boolean valid(Entity en, Entity shooter) {
        if (en == shooter || en.isDead() || !(en instanceof LivingEntity) || en instanceof ArmorStand) return false;
        if (en.getPersistentDataContainer().has(NPC_KEY, PersistentDataType.INTEGER)
                || en.getPersistentDataContainer().has(SHOP_KEY, PersistentDataType.INTEGER)) return false;
        if (en instanceof Player v) {
            if (v.getGameMode() == GameMode.SPECTATOR) return false;
            if (shooter instanceof Player s && pl.arena != null && pl.arena.sameTeam(v, s)) return false;
        }
        return true;
    }

    /** Hitscan bullet. shooter fires, credit gets the kill. */
    public boolean hitscan(LivingEntity shooter, Player credit, Location origin, Vector dir, double dmg, double range,
                           double head, boolean tracer) {
        World w = origin.getWorld();
        RayTraceResult r = w.rayTrace(origin, dir, range, FluidCollisionMode.NEVER, true, 0.12, en -> valid(en, shooter));
        Location end;
        boolean hit = false;
        if (r != null) {
            end = r.getHitPosition().toLocation(w);
            if (r.getHitEntity() instanceof LivingEntity le) {
                double d = dmg;
                if (r.getHitPosition().getY() > le.getEyeLocation().getY() - 0.22) {
                    d *= head;
                    w.spawnParticle(Particle.CRIT, end, 8, 0.1, 0.1, 0.1, 0.2);
                }
                SHOOTING = true;
                try {
                    le.setNoDamageTicks(0);
                    le.damage(d, credit != null ? credit : shooter);
                } finally {
                    SHOOTING = false;
                }
                hit = true;
                if (credit != null) credit.playSound(credit.getLocation(), "entity.arrow.hit_player", 0.6f, 1.5f);
            } else w.spawnParticle(Particle.CRIT, end, 6, 0.05, 0.05, 0.05, 0.1);
        } else end = origin.clone().add(dir.clone().multiply(range));
        if (tracer) {
            double dist = origin.distance(end);
            for (double d = 1.5; d < dist && d < 60; d += 1.4)
                w.spawnParticle(Particle.CRIT, origin.clone().add(dir.clone().multiply(d)), 1, 0, 0, 0, 0);
        }
        return hit;
    }

    // ------------------------------------------------------------ reloading
    void reload(Player p, ItemStack it, Gun g) {
        if (!allowed(p)) return;
        String gid = gid(it);
        if (gid == null || reloading.containsKey(gid)) return;
        int mag = geti(it, MAG), res = geti(it, RES), dur = geti(it, DUR);
        if (dur <= 0) {
            msg(p, g.name + " is BROKEN - repair it at the Armory", NamedTextColor.DARK_RED);
            return;
        }
        if (mag >= g.mag) {
            msg(p, "Magazine is full.", NamedTextColor.GRAY);
            return;
        }
        if (res <= 0) {
            sound(p.getLocation(), "block.lever.click", 1f, 1.2f);
            msg(p, "No reserve ammo left!", NamedTextColor.RED);
            return;
        }
        write(p, p.getInventory().getHeldItemSlot(), it, g, mag, res, dur, true);
        sound(p.getLocation(), "item.crossbow.loading_start", 1f, 1f);
        msg(p, "Reloading " + g.name + "...", NamedTextColor.YELLOW);
        reloading.put(gid, Bukkit.getScheduler().runTaskLater(pl, () -> finishReload(p, gid, g), g.reload));
    }

    void finishReload(Player p, String gid, Gun g) {
        reloading.remove(gid);
        if (!p.isOnline()) return;
        ItemStack[] c = p.getInventory().getContents();
        for (int i = 0; i < c.length; i++) {
            if (!gid.equals(gid(c[i]))) continue;
            int mag = geti(c[i], MAG), res = geti(c[i], RES), dur = geti(c[i], DUR);
            int take = Math.min(g.mag - mag, res);
            write(p, i, c[i], g, mag + take, res - take, dur, false);
            sound(p.getLocation(), "item.crossbow.loading_end", 1f, 1f);
            msg(p, g.name + " reloaded: " + (mag + take) + "/" + g.mag + "  |  reserve " + (res - take), NamedTextColor.GREEN);
            return;
        }
    }

    void cancelReload(Player p, ItemStack it) {
        String gid = gid(it);
        if (gid == null) return;
        BukkitTask t = reloading.remove(gid);
        if (t == null) return;
        t.cancel();
        String id = gunId(it);
        Gun g = id == null ? null : GUNS.get(id);
        if (g == null) return;
        ItemMeta m = it.getItemMeta();
        style(m, g, skinOf(it), geti(it, MAG), geti(it, RES), geti(it, DUR), false);
        it.setItemMeta(m);
    }

    @EventHandler
    public void onHeld(PlayerItemHeldEvent e) {
        cancelReload(e.getPlayer(), e.getPlayer().getInventory().getItem(e.getPreviousSlot()));
    }

    @EventHandler
    public void onDrop(PlayerDropItemEvent e) {
        cancelReload(e.getPlayer(), e.getItemDrop().getItemStack());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        for (ItemStack i : e.getPlayer().getInventory().getContents()) cancelReload(e.getPlayer(), i);
        lastShot.remove(e.getPlayer().getUniqueId());
        syncDurability(e.getPlayer());
    }

    void heavyTick() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            String id = gunId(p.getInventory().getItemInMainHand());
            if (id == null) continue;
            if (id.equals("minigun")) p.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 25, 1, false, false, false));
            else if (id.equals("sniper") && p.isSneaking())
                p.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 25, 4, false, false, false));
        }
    }

    // ------------------------------------------------------------ commands
    void give(Player t, ItemStack it) {
        if (it != null) t.getInventory().addItem(it).values().forEach(r -> t.getWorld().dropItemNaturally(t.getLocation(), r));
    }

    @Override
    public boolean onCommand(CommandSender s, Command c, String label, String[] a) {
        if (a.length < 1) return false;
        switch (a[0].toLowerCase()) {
            case "list": {
                s.sendMessage(Brineland.P + "Guns: " + String.join(", ", GUNS.keySet()) + ", knife");
                StringBuilder sb = new StringBuilder();
                for (String[] k : SKINS) sb.append(k[0]).append(", ");
                s.sendMessage(Brineland.P + "Skins: " + sb);
                return true;
            }
            case "give": {
                if (a.length < 2) return false;
                String skin = a.length > 2 ? a[2] : "default";
                Player t = a.length > 3 ? Bukkit.getPlayerExact(a[3]) : s instanceof Player ? (Player) s : null;
                if (t == null) {
                    s.sendMessage(Brineland.P + "Specify an online player.");
                    return true;
                }
                ItemStack it = a[1].equalsIgnoreCase("knife") ? knifeItem(skin) : gunItem(a[1], skin, -1, true);
                if (it == null) {
                    s.sendMessage(Brineland.P + "Unknown gun. Use /gun list.");
                    return true;
                }
                give(t, it);
                s.sendMessage(Brineland.P + "Gave " + a[1] + " (" + skin + ") to " + t.getName() + ".");
                return true;
            }
            case "kit": {
                Player t = a.length > 1 ? Bukkit.getPlayerExact(a[1]) : s instanceof Player ? (Player) s : null;
                if (t == null) return false;
                for (String id : GUNS.keySet()) give(t, gunItem(id, "default", -1, true));
                give(t, knifeItem("default"));
                s.sendMessage(Brineland.P + "Gave every gun to " + t.getName() + ".");
                return true;
            }
            default:
                return false;
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command c, String l, String[] a) {
        List<String> o = new ArrayList<>();
        if (a.length == 1) o.addAll(Tab.of("list", "give", "kit"));
        else if (a.length == 2 && a[0].equalsIgnoreCase("give")) {
            o.addAll(GUNS.keySet());
            o.add("knife");
        } else if (a.length == 3 && a[0].equalsIgnoreCase("give")) for (String[] k : SKINS) o.add(k[0]);
        else if ((a.length == 4 && a[0].equalsIgnoreCase("give")) || (a.length == 2 && a[0].equalsIgnoreCase("kit"))) o.addAll(Tab.players());
        return Tab.filter(o, a);
    }
}
