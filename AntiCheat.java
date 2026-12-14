package me.brineland;

import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityResurrectEvent;
import org.bukkit.event.player.*;
import org.bukkit.event.vehicle.VehicleMoveEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

import java.util.*;

/**
 * Basic server-side anti-cheat: fly, speed, boat fly, reach, kill aura, auto totem,
 * x-ray monitor and through-wall (freecam) interaction. Each check can be switched in /settings.
 * Players with brineland.bypass are ignored; players with brineland.alerts see the alerts.
 */
public class AntiCheat implements Listener {

    static class D {
        final Map<String, Double> vl = new HashMap<>();
        final Map<String, Long> lastAlert = new HashMap<>();
        Location safe;
        int air, hover, boat, xBlocks, xOres;
        long velUntil, tpTime, joinTime = System.currentTimeMillis(), xStart, lastHitTime;
        UUID lastTarget;
        final ArrayDeque<Long> hits = new ArrayDeque<>();
    }

    static final Set<Material> RARE = Set.of(Material.DIAMOND_ORE, Material.DEEPSLATE_DIAMOND_ORE,
            Material.ANCIENT_DEBRIS, Material.EMERALD_ORE, Material.DEEPSLATE_EMERALD_ORE);

    final JavaPlugin pl;
    final Settings st;
    final Map<UUID, D> data = new HashMap<>();
    static final double KICK_VL = 20;

    public AntiCheat(JavaPlugin pl, Settings st) {
        this.pl = pl;
        this.st = st;
        Bukkit.getPluginManager().registerEvents(this, pl);
        Bukkit.getScheduler().runTaskTimer(pl, () -> {
            for (D d : data.values()) d.vl.replaceAll((k, v) -> Math.max(0, v - 0.5));
        }, 100, 100);
    }

    D d(Player p) {
        return data.computeIfAbsent(p.getUniqueId(), k -> new D());
    }

    boolean exempt(Player p) {
        return p.hasPermission("brineland.bypass");
    }

    void flag(Player p, String check, double add, String info) {
        D d = d(p);
        double v = d.vl.merge(check, add, Double::sum);
        long now = System.currentTimeMillis();
        Long last = d.lastAlert.get(check);
        if (last == null || now - last > 2000) {
            d.lastAlert.put(check, now);
            String msg = ChatColor.RED + "[AC] " + ChatColor.WHITE + p.getName() + ChatColor.GRAY + " failed "
                    + ChatColor.YELLOW + check + ChatColor.GRAY + " (vl " + String.format("%.1f", v) + ") " + info;
            for (Player o : Bukkit.getOnlinePlayers()) if (o.hasPermission("brineland.alerts")) o.sendMessage(msg);
            pl.getLogger().info(ChatColor.stripColor(msg));
        }
        if (v >= KICK_VL) {
            d.vl.put(check, 0.0);
            p.kickPlayer(ChatColor.RED + "Kicked by Brineland anti-cheat (" + check + ").");
        }
    }

    void setback(Player p, D d) {
        if (d.safe != null) {
            d.tpTime = System.currentTimeMillis();
            p.teleport(d.safe);
        }
    }

    // ------------------------------------------------------------ helpers
    boolean special(Player p) {
        Location l = p.getLocation();
        Material m = l.getBlock().getType();
        Material u = l.clone().subtract(0, 0.2, 0).getBlock().getType();
        Material h = p.getEyeLocation().getBlock().getType();
        return l.getBlock().isLiquid() || h == Material.WATER || Tag.CLIMBABLE.isTagged(m) || Tag.CLIMBABLE.isTagged(u)
                || m == Material.COBWEB || m == Material.POWDER_SNOW || m == Material.SCAFFOLDING
                || m == Material.HONEY_BLOCK || u == Material.HONEY_BLOCK || u == Material.SLIME_BLOCK
                || m == Material.BUBBLE_COLUMN || u == Material.BUBBLE_COLUMN || m == Material.SWEET_BERRY_BUSH;
    }

    boolean grounded(Player p) {
        Location l = p.getLocation();
        double[] o = {-0.31, 0, 0.31};
        for (double x : o)
            for (double z : o) {
                Block b = l.clone().add(x, -0.1, z).getBlock();
                if (!b.isPassable() || b.isLiquid()) return true;
            }
        return false;
    }

    boolean visible(Player p, Block b) {
        Location eye = p.getEyeLocation();
        double[][] pts = {{0.5, 0.5, 0.5}, {0.5, 0.95, 0.5}, {0.5, 0.05, 0.5}, {0.05, 0.5, 0.5}, {0.95, 0.5, 0.5},
                {0.5, 0.5, 0.05}, {0.5, 0.5, 0.95}};
        for (double[] q : pts) {
            Vector target = b.getLocation().toVector().add(new Vector(q[0], q[1], q[2]));
            Vector dir = target.clone().subtract(eye.toVector());
            double dist = dir.length();
            if (dist < 1.5) return true;
            RayTraceResult r = p.getWorld().rayTraceBlocks(eye, dir.normalize(), dist + 0.3, FluidCollisionMode.NEVER, true);
            if (r == null || r.getHitBlock() == null || r.getHitBlock().equals(b)) return true;
        }
        return false;
    }

    // ------------------------------------------------------------ events
    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        d(e.getPlayer()).joinTime = System.currentTimeMillis();
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        data.remove(e.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onTeleport(PlayerTeleportEvent e) {
        d(e.getPlayer()).tpTime = System.currentTimeMillis();
    }

    @EventHandler
    public void onVelocity(PlayerVelocityEvent e) {
        d(e.getPlayer()).velUntil = System.currentTimeMillis() + 2500;
    }

    @EventHandler
    public void onRiptide(PlayerRiptideEvent e) {
        d(e.getPlayer()).velUntil = System.currentTimeMillis() + 5000;
    }

    @EventHandler(ignoreCancelled = true)
    public void onMove(PlayerMoveEvent e) {
        Player p = e.getPlayer();
        Location f = e.getFrom(), t = e.getTo();
        if (t == null) return;
        if (f.getX() == t.getX() && f.getY() == t.getY() && f.getZ() == t.getZ()) return;
        D d = d(p);
        long now = System.currentTimeMillis();
        GameMode gm = p.getGameMode();
        if (exempt(p) || p.getAllowFlight() || p.isFlying() || p.isGliding() || p.isRiptiding() || p.isInsideVehicle()
                || gm == GameMode.CREATIVE || gm == GameMode.SPECTATOR || now < d.velUntil || now - d.joinTime < 3000
                || now - d.tpTime < 1500) {
            d.air = 0;
            d.hover = 0;
            if (d.safe == null || p.isOnGround()) d.safe = t.clone();
            return;
        }
        // ---- fly
        double dy = t.getY() - f.getY();
        boolean onGround = false, speedFlagged = false;
        if (grounded(p) || special(p)) {
            d.air = 0;
            d.hover = 0;
            onGround = true; // safe spot is saved AFTER the speed check below
        } else {
            d.air++;
            boolean boosted = p.hasPotionEffect(PotionEffectType.JUMP_BOOST) || p.hasPotionEffect(PotionEffectType.LEVITATION)
                    || p.hasPotionEffect(PotionEffectType.SLOW_FALLING);
            if (dy > -0.04 && !boosted) d.hover++;
            else d.hover = Math.max(0, d.hover - 2);
            if (st.on("ac.fly") && d.hover >= 12) {
                flag(p, "fly", 1.5, "hovering " + d.hover + " ticks");
                setback(p, d);
                d.hover = 6;
                return;
            }
        }
        // ---- speed
        if (st.on("ac.speed")) {
            double dx = t.getX() - f.getX(), dz = t.getZ() - f.getZ();
            double h = Math.sqrt(dx * dx + dz * dz);
            double max = 0.45;
            PotionEffect sp = p.getPotionEffect(PotionEffectType.SPEED);
            if (sp != null) max *= 1 + 0.2 * (sp.getAmplifier() + 1);
            max *= Math.max(1.0, p.getWalkSpeed() / 0.2);
            Material under = t.clone().subtract(0, 0.5, 0).getBlock().getType();
            if (under == Material.ICE || under == Material.PACKED_ICE || under == Material.BLUE_ICE || under == Material.FROSTED_ICE)
                max *= 1.8;
            if (h > max) {
                speedFlagged = true;
                flag(p, "speed", 1 + (h - max) * 5, String.format("%.2f b/tick (max %.2f)", h, max));
                setback(p, d);
            }
        }
        if (onGround && !speedFlagged) d.safe = t.clone();
    }

    @EventHandler(ignoreCancelled = true)
    public void onVehicle(VehicleMoveEvent e) {
        String tn = e.getVehicle().getType().name();
        if (!tn.contains("BOAT") && !tn.contains("RAFT")) return;
        List<Entity> pass = e.getVehicle().getPassengers();
        if (pass.isEmpty() || !(pass.get(0) instanceof Player p)) return;
        if (exempt(p) || !st.on("ac.boatfly")) return;
        D d = d(p);
        Entity b = e.getVehicle();
        double dy = e.getTo().getY() - e.getFrom().getY();
        boolean water = b.isInWater() || b.getLocation().getBlock().isLiquid()
                || b.getLocation().subtract(0, 0.5, 0).getBlock().isLiquid();
        if (!water && !b.isOnGround() && dy > -0.02) d.boat++;
        else d.boat = Math.max(0, d.boat - 1);
        if (d.boat >= 10) {
            d.boat = 0;
            flag(p, "boatfly", 2, "boat moving through the air");
            b.eject();
            b.teleport(e.getFrom());
        }
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
    public void onHit(EntityDamageByEntityEvent e) {
        if (Guns.SHOOTING) return;
        if (!(e.getDamager() instanceof Player p) || e.getCause() != EntityDamageEvent.DamageCause.ENTITY_ATTACK) return;
        if (exempt(p)) return;
        Entity t = e.getEntity();
        D d = d(p);
        long now = System.currentTimeMillis();
        Location eyeL = p.getEyeLocation();
        Vector eye = eyeL.toVector();
        // ---- reach
        if (st.on("ac.reach") && p.getGameMode() != GameMode.CREATIVE) {
            BoundingBox bb = t.getBoundingBox();
            Vector c = new Vector(Math.max(bb.getMinX(), Math.min(eye.getX(), bb.getMaxX())),
                    Math.max(bb.getMinY(), Math.min(eye.getY(), bb.getMaxY())),
                    Math.max(bb.getMinZ(), Math.min(eye.getZ(), bb.getMaxZ())));
            double dist = eye.distance(c);
            if (dist > 3.7) {
                flag(p, "reach", 1 + (dist - 3.7), String.format("%.2f blocks", dist));
                e.setCancelled(true);
                return;
            }
        }
        // ---- kill aura
        if (st.on("ac.killaura")) {
            Vector to = t.getBoundingBox().getCenter().subtract(eye);
            double dist = to.length();
            if (dist > 1.5) {
                double ang = Math.toDegrees(eyeL.getDirection().angle(to));
                if (ang > 100) {
                    flag(p, "killaura", 2, String.format("hit target %.0f degrees away from view", ang));
                    e.setCancelled(true);
                    return;
                }
                RayTraceResult r = p.getWorld().rayTraceBlocks(eyeL, to.clone().normalize(), dist, FluidCollisionMode.NEVER, true);
                if (r != null && r.getHitBlock() != null && r.getHitPosition().distance(eye) < dist - 0.7) {
                    flag(p, "killaura", 2, "hit through a wall");
                    e.setCancelled(true);
                    return;
                }
            }
            if (d.lastTarget != null && !d.lastTarget.equals(t.getUniqueId()) && now - d.lastHitTime < 40) {
                flag(p, "killaura", 2, "hit two targets in one tick");
                e.setCancelled(true);
            }
            d.lastTarget = t.getUniqueId();
            d.lastHitTime = now;
            d.hits.addLast(now);
            while (!d.hits.isEmpty() && now - d.hits.peekFirst() > 1000) d.hits.pollFirst();
            if (d.hits.size() > 20) {
                flag(p, "killaura", 1, d.hits.size() + " hits per second");
                e.setCancelled(true);
            }
        }
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.MONITOR)
    public void onTotem(EntityResurrectEvent e) {
        if (!(e.getEntity() instanceof Player p) || exempt(p) || !st.on("ac.autototem")) return;
        ItemStack off = p.getInventory().getItemInOffHand();
        ItemStack main = p.getInventory().getItemInMainHand();
        if (off.getType() != Material.TOTEM_OF_UNDYING || off.getAmount() > 1 || main.getType() == Material.TOTEM_OF_UNDYING)
            return;
        Bukkit.getScheduler().runTaskLater(pl, () -> {
            if (p.isOnline() && p.getInventory().getItemInOffHand().getType() == Material.TOTEM_OF_UNDYING)
                flag(p, "autototem", 3, "new totem in offhand within 2 ticks of popping");
        }, 2L);
    }

    @EventHandler(ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        Player p = e.getPlayer();
        if (exempt(p) || p.getGameMode() == GameMode.CREATIVE) return;
        D d = d(p);
        Block b = e.getBlock();
        long now = System.currentTimeMillis();
        if (st.on("ac.freecam") && !visible(p, b)) {
            flag(p, "freecam", 1, "broke a block through a wall");
            if (d.vl.getOrDefault("freecam", 0.0) >= 3) e.setCancelled(true);
        }
        if (st.on("ac.xray")) {
            if (now - d.xStart > 300000) {
                d.xStart = now;
                d.xBlocks = 0;
                d.xOres = 0;
            }
            d.xBlocks++;
            if (RARE.contains(b.getType())) {
                d.xOres++;
                if (d.xOres >= 6 && d.xOres > d.xBlocks * 0.25) {
                    flag(p, "xray", 2, d.xOres + " rare ores in " + d.xBlocks + " blocks");
                    d.xOres = 0;
                    d.xBlocks = 0;
                }
            }
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onInteract(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK || e.getClickedBlock() == null || e.getHand() != EquipmentSlot_HAND()) return;
        Player p = e.getPlayer();
        if (exempt(p) || p.getGameMode() == GameMode.CREATIVE || !st.on("ac.freecam")) return;
        if (!visible(p, e.getClickedBlock())) {
            flag(p, "freecam", 1, "used a block through a wall");
            if (d(p).vl.getOrDefault("freecam", 0.0) >= 3) e.setCancelled(true);
        }
    }

    private org.bukkit.inventory.EquipmentSlot EquipmentSlot_HAND() {
        return org.bukkit.inventory.EquipmentSlot.HAND;
    }
            }
