package me.brineland;

import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerArmorStandManipulateEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

import java.util.*;

/**
 * /pov - second camera (third-person view) around yourself.
 * <p>
 * How it works: the player is put in spectator mode and spectates an invisible camera entity placed behind/beside
 * their body. A statue (armor stand with their head and armor) stands where their body was.
 * It is a VIEW mode: the player can't walk while it is on (Minecraft locks movement when spectating an entity).
 * Sneak or /pov off to exit. Auto-exits after 5 minutes.
 */
public class Pov implements CommandExecutor, TabCompleter, Listener {

    static class S {
        GameMode gm;
        Location body;
        ArmorStand cam, statue;
        String mode;
        double dist;
        final long start = System.currentTimeMillis();
    }

    static final String[] MODES = {"side", "left", "back", "front"};
    static final long MAX_MS = 5 * 60 * 1000L;

    final JavaPlugin pl;
    final Settings st;
    final NamespacedKey KEY;
    final Map<UUID, S> sessions = new HashMap<>();

    public Pov(JavaPlugin pl, Settings st) {
        this.pl = pl;
        this.st = st;
        KEY = new NamespacedKey(pl, "pov_gm");
        Bukkit.getPluginManager().registerEvents(this, pl);
        PluginCommand pc = pl.getCommand("pov");
        if (pc != null) {
            pc.setExecutor(this);
            pc.setTabCompleter(this);
        }
        Bukkit.getScheduler().runTaskTimer(pl, this::tick, 5, 5);
    }

    boolean active(Player p) {
        return sessions.containsKey(p.getUniqueId());
    }

    void say(CommandSender s, String m) {
        s.sendMessage(Brineland.P + m);
    }

    // ------------------------------------------------------------ camera maths
    /** Where the camera (eye position + direction) goes for a given mode. */
    Location camLoc(Location body, String mode, double dist) {
        World w = body.getWorld();
        double rad = Math.toRadians(body.getYaw());
        Vector fwd = new Vector(-Math.sin(rad), 0, Math.cos(rad));
        Vector right = new Vector(-Math.cos(rad), 0, -Math.sin(rad));
        Vector eye = new Vector(body.getX(), body.getY() + 1.62, body.getZ());
        Vector off, look;
        switch (mode) {
            case "back":
                off = fwd.clone().multiply(-dist).add(new Vector(0, 0.5, 0));
                look = eye.clone().add(new Vector(0, -0.3, 0));
                break;
            case "front":
                off = fwd.clone().multiply(dist).add(new Vector(0, 0.3, 0));
                look = eye.clone().add(new Vector(0, -0.3, 0));
                break;
            case "left": // over the left shoulder, looking where the body looks
                off = fwd.clone().multiply(-dist * 0.7).add(right.clone().multiply(-dist * 0.45)).add(new Vector(0, 0.4, 0));
                look = new Vector(body.getX(), body.getY() + 1.4, body.getZ()).add(fwd.clone().multiply(6));
                break;
            default: // "side": over the right shoulder, like a third-person game camera
                off = fwd.clone().multiply(-dist * 0.7).add(right.clone().multiply(dist * 0.45)).add(new Vector(0, 0.4, 0));
                look = new Vector(body.getX(), body.getY() + 1.4, body.getZ()).add(fwd.clone().multiply(6));
                break;
        }
        Vector want = eye.clone().add(off);
        Vector dir = want.clone().subtract(eye);
        double len = dir.length();
        Vector pos = want;
        if (len > 0.01) {
            Vector n = dir.clone().normalize();
            RayTraceResult r = w.rayTraceBlocks(new Location(w, eye.getX(), eye.getY(), eye.getZ()), n, len,
                    FluidCollisionMode.NEVER, true);
            if (r != null) pos = r.getHitPosition().subtract(n.multiply(0.3)); // don't clip into walls
        }
        Location out = new Location(w, pos.getX(), pos.getY(), pos.getZ());
        out.setDirection(look.clone().subtract(pos));
        return out;
    }

    ArmorStand spawnCam(Location eyeLoc) {
        ArmorStand a = eyeLoc.getWorld().spawn(eyeLoc, ArmorStand.class, as -> {
            as.setVisible(false);
            as.setGravity(false);
            as.setMarker(true);
            as.setInvulnerable(true);
            as.setPersistent(false);
            as.setSilent(true);
        });
        moveCam(a, eyeLoc);
        return a;
    }

    /** The spectator's eyes sit at the entity's eye height, so place the stand lower by that amount. */
    void moveCam(ArmorStand a, Location eyeLoc) {
        a.teleport(eyeLoc.clone().subtract(0, a.getEyeHeight(), 0));
    }

    ArmorStand spawnStatue(Player p, Location body) {
        return body.getWorld().spawn(body, ArmorStand.class, as -> {
            as.setArms(true);
            as.setBasePlate(false);
            as.setGravity(false);
            as.setInvulnerable(true);
            as.setPersistent(false);
            as.setSilent(true);
            EntityEquipment eq = as.getEquipment();
            if (eq == null) return;
            PlayerInventory inv = p.getInventory();
            ItemStack helm = inv.getHelmet();
            if (helm == null || helm.getType() == Material.AIR) {
                helm = new ItemStack(Material.PLAYER_HEAD);
                SkullMeta sm = (SkullMeta) helm.getItemMeta();
                sm.setOwningPlayer(p);
                helm.setItemMeta(sm);
            }
            eq.setHelmet(helm);
            eq.setChestplate(inv.getChestplate());
            eq.setLeggings(inv.getLeggings());
            eq.setBoots(inv.getBoots());
            eq.setItemInMainHand(inv.getItemInMainHand());
            eq.setItemInOffHand(inv.getItemInOffHand());
        });
    }

    // ------------------------------------------------------------ enter / exit
    void enter(Player p, String mode, double dist) {
        S s = sessions.get(p.getUniqueId());
        boolean fresh = s == null;
        if (fresh) {
            if (st.cams.containsKey(p.getUniqueId())) {
                say(p, "Leave /cam first (/cam exit).");
                return;
            }
            if (p.getGameMode() == GameMode.SPECTATOR) {
                say(p, "Leave spectator mode first.");
                return;
            }
            if (p.isInsideVehicle() || p.isGliding() || p.isSleeping() || p.isDead()) {
                say(p, "You can't use /pov right now.");
                return;
            }
            Extras ex = ((Brineland) pl).extras;
            if (ex != null && ex.vanished.contains(p.getUniqueId())) {
                say(p, "Turn off /vanish first, the statue would reveal you.");
                return;
            }
            s = new S();
            s.gm = p.getGameMode();
            s.body = p.getLocation().clone();
            s.body.setPitch(0);
            s.statue = spawnStatue(p, s.body);
            sessions.put(p.getUniqueId(), s);
            // remembered on the player so a crash can't leave them stuck in spectator mode
            p.getPersistentDataContainer().set(KEY, PersistentDataType.STRING, s.gm.name());
        }
        s.mode = mode;
        s.dist = dist;
        Location cl = camLoc(s.body, mode, dist);
        if (s.cam == null || s.cam.isDead()) s.cam = spawnCam(cl);
        else moveCam(s.cam, cl);
        if (fresh) {
            p.setGameMode(GameMode.SPECTATOR);
            p.teleport(cl, PlayerTeleportEvent.TeleportCause.UNKNOWN);
            p.setSpectatorTarget(s.cam);
        }
        say(p, "Camera: " + mode + " (" + dist + " blocks). Sneak or /pov off to exit. You can't walk while it is on.");
    }

    void exit(Player p) {
        S s = sessions.remove(p.getUniqueId());
        if (s == null) return;
        if (p.isOnline()) {
            p.setSpectatorTarget(null);
            p.setGameMode(s.gm);
            p.teleport(s.body, PlayerTeleportEvent.TeleportCause.UNKNOWN);
            p.getPersistentDataContainer().remove(KEY);
        }
        if (s.cam != null) s.cam.remove();
        if (s.statue != null) s.statue.remove();
    }

    void stopAll() {
        for (UUID u : new ArrayList<>(sessions.keySet())) {
            Player p = Bukkit.getPlayer(u);
            if (p != null) exit(p);
        }
    }

    void tick() {
        long now = System.currentTimeMillis();
        for (UUID u : new ArrayList<>(sessions.keySet())) {
            S s = sessions.get(u);
            Player p = Bukkit.getPlayer(u);
            if (s == null) continue;
            if (p == null) { // left without the quit event running
                sessions.remove(u);
                if (s.cam != null) s.cam.remove();
                if (s.statue != null) s.statue.remove();
                continue;
            }
            if (now - s.start > MAX_MS) {
                exit(p);
                say(p, "Camera time limit reached.");
                continue;
            }
            if (now - s.start < 1000) continue;
            if (p.isDead() || p.getGameMode() != GameMode.SPECTATOR || p.getSpectatorTarget() == null) {
                exit(p);
                say(p, "Camera off.");
            }
        }
    }

    // ------------------------------------------------------------ events
    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        exit(e.getPlayer());
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        String g = p.getPersistentDataContainer().get(KEY, PersistentDataType.STRING);
        if (g == null || sessions.containsKey(p.getUniqueId())) return;
        p.getPersistentDataContainer().remove(KEY);
        try {
            p.setGameMode(GameMode.valueOf(g));
        } catch (IllegalArgumentException ignored) {
        }
    }

    /** Nobody may take the statue's armor (it is a copy, that would duplicate items). */
    @EventHandler
    public void onManipulate(PlayerArmorStandManipulateEvent e) {
        UUID id = e.getRightClicked().getUniqueId();
        for (S s : sessions.values())
            if (s.statue != null && s.statue.getUniqueId().equals(id)) {
                e.setCancelled(true);
                return;
            }
    }

    // ------------------------------------------------------------ command
    @Override
    public boolean onCommand(CommandSender s, Command c, String label, String[] a) {
        if (!(s instanceof Player p)) {
            say(s, "Players only.");
            return true;
        }
        S cur = sessions.get(p.getUniqueId());
        if (a.length == 0) {
            if (cur != null) {
                exit(p);
                say(p, "Camera off.");
            } else enter(p, "side", 3.5);
            return true;
        }
        String m = a[0].toLowerCase();
        if (m.equals("off") || m.equals("exit")) {
            if (cur == null) say(p, "You are not using /pov.");
            else {
                exit(p);
                say(p, "Camera off.");
            }
            return true;
        }
        if (!Arrays.asList(MODES).contains(m)) return false;
        double d = cur != null ? cur.dist : 3.5;
        if (a.length > 1) {
            try {
                d = Math.max(1.5, Math.min(8, Double.parseDouble(a[1])));
            } catch (NumberFormatException ex) {
                return false;
            }
        }
        enter(p, m, d);
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command c, String l, String[] a) {
        List<String> o = new ArrayList<>();
        if (a.length == 1) {
            o.addAll(Arrays.asList(MODES));
            o.add("off");
        } else if (a.length == 2) o.addAll(Tab.of("2", "3.5", "5", "8"));
        return Tab.filter(o, a);
    }
}
