package me.brineland;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.EntityTargetEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.*;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.io.File;
import java.io.IOException;
import java.security.SecureRandom;
import java.util.*;

/**
 * Login system for cracked (offline-mode) servers: /register, /login, /changepassword, /logout, /unregister.
 * Until a player logs in they are frozen, invulnerable, can't chat/use commands, and see only darkness.
 * Premium (online-mode) servers skip it automatically. It can be switched off in /settings.
 */
public class Auth implements Listener, CommandExecutor, TabCompleter {

    static final long KICK_AFTER_MS = 60_000;
    static final long SESSION_MS = 10 * 60_000L;
    static final int MAX_FAILS = 5;

    final JavaPlugin pl;
    final Settings st;
    final File file;
    final YamlConfiguration cfg;
    final Set<UUID> pending = new HashSet<>();
    final Map<UUID, Long> joined = new HashMap<>();
    final Map<UUID, Integer> fails = new HashMap<>();
    final Set<UUID> madeInvulnerable = new HashSet<>();

    public Auth(JavaPlugin pl, Settings st) {
        this.pl = pl;
        this.st = st;
        pl.getDataFolder().mkdirs();
        file = new File(pl.getDataFolder(), "auth.yml");
        cfg = YamlConfiguration.loadConfiguration(file);
        Bukkit.getPluginManager().registerEvents(this, pl);
        for (String c : new String[]{"login", "register", "changepassword", "logout", "unregister"}) {
            PluginCommand pc = pl.getCommand(c);
            if (pc == null) continue;
            pc.setExecutor(this);
            pc.setTabCompleter(this);
        }
        Bukkit.getScheduler().runTaskTimer(pl, this::tick, 20, 20);
        for (Player p : Bukkit.getOnlinePlayers()) if (required(p)) lock(p, false);
    }

    // ------------------------------------------------------------ helpers
    public boolean isLocked(Player p) {
        return pending.contains(p.getUniqueId());
    }

    boolean required(Player p) {
        return st.on("auth") && !Bukkit.getOnlineMode() && !p.hasPermission("brineland.auth.bypass");
    }

    void say(CommandSender s, String m) {
        s.sendMessage(Brineland.P + m);
    }

    void save() {
        try {
            cfg.save(file);
        } catch (IOException e) {
            pl.getLogger().warning("Could not save auth.yml: " + e.getMessage());
        }
    }

    boolean registered(UUID u) {
        return cfg.contains("users." + u + ".hash");
    }

    static String b64(byte[] b) {
        return Base64.getEncoder().encodeToString(b);
    }

    byte[] hash(String pw, byte[] salt) throws Exception {
        SecretKeyFactory f = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
        return f.generateSecret(new PBEKeySpec(pw.toCharArray(), salt, 12000, 256)).getEncoded();
    }

    void setPassword(UUID u, String pw) throws Exception {
        byte[] salt = new byte[16];
        new SecureRandom().nextBytes(salt);
        cfg.set("users." + u + ".salt", b64(salt));
        cfg.set("users." + u + ".hash", b64(hash(pw, salt)));
        save();
    }

    boolean check(UUID u, String pw) {
        try {
            byte[] salt = Base64.getDecoder().decode(cfg.getString("users." + u + ".salt", ""));
            byte[] want = Base64.getDecoder().decode(cfg.getString("users." + u + ".hash", ""));
            return java.security.MessageDigest.isEqual(want, hash(pw, salt));
        } catch (Exception e) {
            return false;
        }
    }

    String ip(Player p) {
        return p.getAddress() == null ? "?" : p.getAddress().getAddress().getHostAddress();
    }

    // ------------------------------------------------------------ lock / unlock
    void lock(Player p, boolean titleToo) {
        pending.add(p.getUniqueId());
        joined.put(p.getUniqueId(), System.currentTimeMillis());
        p.addPotionEffect(new PotionEffect(PotionEffectType.BLINDNESS, PotionEffect.INFINITE_DURATION, 0, false, false, false));
        p.addPotionEffect(new PotionEffect(PotionEffectType.DARKNESS, PotionEffect.INFINITE_DURATION, 0, false, false, false));
        if (!p.isInvulnerable()) {
            p.setInvulnerable(true);
            madeInvulnerable.add(p.getUniqueId());
        }
        if (titleToo) remind(p, true);
    }

    void unlock(Player p) {
        pending.remove(p.getUniqueId());
        joined.remove(p.getUniqueId());
        fails.remove(p.getUniqueId());
        p.removePotionEffect(PotionEffectType.BLINDNESS);
        p.removePotionEffect(PotionEffectType.DARKNESS);
        if (madeInvulnerable.remove(p.getUniqueId())) p.setInvulnerable(false);
        p.clearTitle();
        p.sendActionBar(Component.empty());
        cfg.set("users." + p.getUniqueId() + ".ip", ip(p));
        cfg.set("users." + p.getUniqueId() + ".name", p.getName());
        cfg.set("users." + p.getUniqueId() + ".last", System.currentTimeMillis());
        save();
    }

    void remind(Player p, boolean title) {
        boolean reg = registered(p.getUniqueId());
        String cmd = reg ? "/login <password>" : "/register <password> <password>";
        if (title)
            p.showTitle(Title.title(Component.text(reg ? "Welcome back" : "Welcome", NamedTextColor.GOLD),
                    Component.text(cmd, NamedTextColor.YELLOW)));
        p.sendActionBar(Component.text(cmd, NamedTextColor.YELLOW));
        if (title) p.sendMessage(Brineland.P + (reg ? "Please log in with " : "Please create an account with ") + ChatColor.YELLOW + cmd);
    }

    void tick() {
        long now = System.currentTimeMillis();
        for (UUID u : new ArrayList<>(pending)) {
            Player p = Bukkit.getPlayer(u);
            if (p == null) {
                pending.remove(u);
                continue;
            }
            remind(p, false);
            Long j = joined.get(u);
            if (j != null && now - j > KICK_AFTER_MS) p.kickPlayer(ChatColor.RED + "You did not log in in time.");
        }
    }

    // ------------------------------------------------------------ commands
    @Override
    public boolean onCommand(CommandSender s, Command c, String label, String[] a) {
        String n = c.getName().toLowerCase();
        if (n.equals("unregister")) {
            if (a.length < 1) return false;
            OfflinePlayer o = Bukkit.getOfflinePlayer(a[0]);
            cfg.set("users." + o.getUniqueId(), null);
            save();
            say(s, "Account of " + a[0] + " removed. They can register again.");
            return true;
        }
        if (!(s instanceof Player p)) {
            say(s, "Players only.");
            return true;
        }
        UUID u = p.getUniqueId();
        switch (n) {
            case "register": {
                if (!isLocked(p) && registered(u)) {
                    say(p, "You already have an account. Use /changepassword to change it.");
                    return true;
                }
                if (registered(u)) {
                    say(p, "You are already registered. Use /login <password>.");
                    return true;
                }
                if (a.length < 2) {
                    say(p, "Usage: /register <password> <password>");
                    return true;
                }
                if (!a[0].equals(a[1])) {
                    say(p, "The passwords do not match.");
                    return true;
                }
                if (a[0].length() < 6 || a[0].length() > 64) {
                    say(p, "Choose a password with 6 to 64 characters.");
                    return true;
                }
                try {
                    setPassword(u, a[0]);
                } catch (Exception e) {
                    say(p, "Could not save your password. Tell an admin.");
                    return true;
                }
                unlock(p);
                say(p, ChatColor.GREEN + "Account created. You are logged in. Remember your password!");
                return true;
            }
            case "login": {
                if (!isLocked(p)) {
                    say(p, "You are already logged in.");
                    return true;
                }
                if (!registered(u)) {
                    say(p, "You have no account yet. Use /register <password> <password>.");
                    return true;
                }
                if (a.length < 1) {
                    say(p, "Usage: /login <password>");
                    return true;
                }
                if (check(u, a[0])) {
                    unlock(p);
                    say(p, ChatColor.GREEN + "Welcome back, " + p.getName() + "!");
                } else {
                    int f = fails.merge(u, 1, Integer::sum);
                    if (f >= MAX_FAILS) p.kickPlayer(ChatColor.RED + "Too many wrong passwords.");
                    else say(p, ChatColor.RED + "Wrong password. Attempts left: " + (MAX_FAILS - f));
                }
                return true;
            }
            case "changepassword": {
                if (isLocked(p)) {
                    say(p, "Log in first.");
                    return true;
                }
                if (!registered(u)) {
                    say(p, "You have no account. Use /register while logging in.");
                    return true;
                }
                if (a.length < 2) {
                    say(p, "Usage: /changepassword <old password> <new password>");
                    return true;
                }
                if (!check(u, a[0])) {
                    say(p, ChatColor.RED + "Your old password is wrong.");
                    return true;
                }
                if (a[1].length() < 6 || a[1].length() > 64) {
                    say(p, "The new password needs 6 to 64 characters.");
                    return true;
                }
                try {
                    setPassword(u, a[1]);
                    say(p, ChatColor.GREEN + "Password changed.");
                } catch (Exception e) {
                    say(p, "Could not save the new password.");
                }
                return true;
            }
            case "logout": {
                if (isLocked(p)) return true;
                cfg.set("users." + u + ".last", 0L);
                save();
                lock(p, true);
                return true;
            }
            default:
                return false;
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command c, String l, String[] a) {
        if (c.getName().equalsIgnoreCase("unregister") && a.length == 1) return Tab.filter(Tab.players(), a);
        return new ArrayList<>();
    }

    // ------------------------------------------------------------ events
    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        if (!required(p)) return;
        UUID u = p.getUniqueId();
        long last = cfg.getLong("users." + u + ".last", 0);
        if (registered(u) && ip(p).equals(cfg.getString("users." + u + ".ip")) && System.currentTimeMillis() - last < SESSION_MS) {
            say(p, ChatColor.GREEN + "Welcome back! You were logged in automatically.");
            cfg.set("users." + u + ".last", System.currentTimeMillis());
            save();
            return;
        }
        lock(p, true);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        Player p = e.getPlayer();
        UUID u = p.getUniqueId();
        if (!isLocked(p) && registered(u)) {
            cfg.set("users." + u + ".ip", ip(p));
            cfg.set("users." + u + ".last", System.currentTimeMillis());
            save();
        }
        if (madeInvulnerable.remove(u)) p.setInvulnerable(false);
        p.removePotionEffect(PotionEffectType.BLINDNESS);
        p.removePotionEffect(PotionEffectType.DARKNESS);
        pending.remove(u);
        joined.remove(u);
        fails.remove(u);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onMove(PlayerMoveEvent e) {
        if (!isLocked(e.getPlayer()) || e.getTo() == null) return;
        if (e.getFrom().getX() == e.getTo().getX() && e.getFrom().getY() == e.getTo().getY()
                && e.getFrom().getZ() == e.getTo().getZ()) return;
        org.bukkit.Location to = e.getFrom().clone();
        to.setYaw(e.getTo().getYaw());
        to.setPitch(e.getTo().getPitch());
        e.setTo(to);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onChat(AsyncPlayerChatEvent e) {
        if (isLocked(e.getPlayer())) {
            e.setCancelled(true);
            e.getPlayer().sendMessage(Brineland.P + "Log in first to chat.");
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onCommandUse(PlayerCommandPreprocessEvent e) {
        if (!isLocked(e.getPlayer())) return;
        String m = e.getMessage().toLowerCase();
        String first = m.startsWith("/") ? m.substring(1).split(" ")[0] : m.split(" ")[0];
        if (first.contains(":")) first = first.substring(first.indexOf(':') + 1);
        if (first.equals("login") || first.equals("register")) return;
        e.setCancelled(true);
        e.getPlayer().sendMessage(Brineland.P + "Log in first.");
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onInteract(PlayerInteractEvent e) {
        if (isLocked(e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onInteractEntity(PlayerInteractEntityEvent e) {
        if (isLocked(e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onBreak(BlockBreakEvent e) {
        if (isLocked(e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onPlace(BlockPlaceEvent e) {
        if (isLocked(e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onDrop(PlayerDropItemEvent e) {
        if (isLocked(e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onSwap(PlayerSwapHandItemsEvent e) {
        if (isLocked(e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onPickup(EntityPickupItemEvent e) {
        if (e.getEntity() instanceof Player p && isLocked(p)) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onClick(InventoryClickEvent e) {
        if (e.getWhoClicked() instanceof Player p && isLocked(p)) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onOpen(InventoryOpenEvent e) {
        if (e.getPlayer() instanceof Player p && isLocked(p)) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onDamage(EntityDamageEvent e) {
        if (e.getEntity() instanceof Player p && isLocked(p)) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onTarget(EntityTargetEvent e) {
        if (e.getTarget() instanceof Player p && isLocked(p)) e.setCancelled(true);
    }
}
