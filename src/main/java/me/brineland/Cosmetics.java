package me.brineland;

import com.destroystokyo.paper.profile.PlayerProfile;
import com.destroystokyo.paper.profile.ProfileProperty;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.command.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Parrot;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Skin changer (/skin ...) plus accessories (/accessories): shoulder parrot and particle trail.
 */
public class Cosmetics implements Listener, CommandExecutor, TabCompleter {

    static final String[] PARROTS = {"RED", "BLUE", "GREEN", "CYAN", "GRAY"};
    static final String[] TRAILS = {"HEART", "FLAME", "END_ROD", "NOTE", "CLOUD", "CRIT", "SOUL_FIRE_FLAME", "SNOWFLAKE"};
    static final String[] SKIN_SUBS = {"set", "url", "clear", "reset", "update", "refresh", "undo", "revert", "random",
            "search", "history", "favourite", "favourites", "edit", "upload", "help", "gui"};

    static class CG implements InventoryHolder {
        String type;
        List<String> data = new ArrayList<>();
        Inventory inv;

        public Inventory getInventory() {
            return inv;
        }
    }

    private final JavaPlugin pl;
    private final File file;
    private final YamlConfiguration cfg;
    private final Map<UUID, Long> cooldown = new HashMap<>();
    private final Map<UUID, Long> parrotCd = new HashMap<>();

    public Cosmetics(JavaPlugin pl) {
        this.pl = pl;
        pl.getDataFolder().mkdirs();
        file = new File(pl.getDataFolder(), "cosmetics.yml");
        cfg = YamlConfiguration.loadConfiguration(file);
        Bukkit.getPluginManager().registerEvents(this, pl);
        for (String c : new String[]{"skin", "accessories"}) {
            PluginCommand pc = pl.getCommand(c);
            pc.setExecutor(this);
            pc.setTabCompleter(this);
        }
        Bukkit.getScheduler().runTaskTimer(pl, this::tickFx, 10, 5);
    }

    // ------------------------------------------------------------ helpers
    void say(Player p, String m) {
        p.sendMessage(Brineland.P + m);
    }

    void save() {
        try {
            cfg.save(file);
        } catch (IOException e) {
            pl.getLogger().warning("Could not save cosmetics.yml: " + e.getMessage());
        }
    }

    ProfileProperty tex(PlayerProfile pr) {
        for (ProfileProperty pp : pr.getProperties()) if (pp.getName().equals("textures")) return pp;
        return null;
    }

    String enc(String label, ProfileProperty p) {
        return label + "\t" + p.getValue() + "\t" + (p.getSignature() == null ? "" : p.getSignature());
    }

    String[] dec(String s) {
        String[] x = s.split("\t", 3);
        if (x.length < 3) x = new String[]{x[0], x.length > 1 ? x[1] : "", ""};
        return x;
    }

    ProfileProperty prop(String entry) {
        String[] x = dec(entry);
        return new ProfileProperty("textures", x[1], x[2].isEmpty() ? null : x[2]);
    }

    boolean vanished(Player p) {
        return false;
    }

    /** vanished or spectating players must not leave visible trails behind. */
    boolean hidden(Player p) {
        return vanished(p) || p.getGameMode() == GameMode.SPECTATOR;
    }

    boolean admin(Player p) {
        return p.hasPermission("brineland.admin");
    }

    List<String> pool() {
        return cfg.getStringList("pool");
    }

    void addPool(String label, String entry) {
        List<String> l = pool();
        l.removeIf(x -> dec(x)[0].equalsIgnoreCase(label));
        l.add(entry);
        while (l.size() > 300) l.remove(0);
        cfg.set("pool", l);
    }

    // ------------------------------------------------------------ skins
    /** Applies a skin entry to a player and records it for history/undo. */
    void applySkin(Player t, String label, ProfileProperty tx, boolean record) {
        String u = t.getUniqueId().toString();
        if (!cfg.contains("orig." + u)) {
            ProfileProperty o = tex(t.getPlayerProfile());
            cfg.set("orig." + u, o == null ? "" : enc("original", o));
        }
        String e = enc(label, tx);
        if (record) {
            String curE = cfg.getString("skins." + u);
            if (curE != null) cfg.set("prev." + u, curE);
            List<String> h = cfg.getStringList("history." + u);
            h.removeIf(x -> dec(x)[0].equalsIgnoreCase(label));
            h.add(0, e);
            while (h.size() > 20) h.remove(h.size() - 1);
            cfg.set("history." + u, h);
        }
        cfg.set("skins." + u, e);
        addPool(label, e);
        save();
        PlayerProfile pr = t.getPlayerProfile();
        pr.setProperty(tx);
        t.setPlayerProfile(pr);
        refresh(t);
    }

    void applyEntry(Player t, String entry, boolean record) {
        applySkin(t, dec(entry)[0], prop(entry), record);
    }

    ProfileProperty fetchAccount(String name) {
        try {
            PlayerProfile pr = Bukkit.createProfile(name);
            if (pr.complete(true)) return tex(pr);
        } catch (Exception ignored) {
        }
        return null;
    }

    boolean cooling(Player p) {
        long now = System.currentTimeMillis();
        if (cooldown.getOrDefault(p.getUniqueId(), 0L) > now) {
            say(p, "Please wait a few seconds before changing skin again.");
            return true;
        }
        cooldown.put(p.getUniqueId(), now + 10000);
        return false;
    }

    /** /skin <name>: saved/pool skin first, otherwise a Minecraft account lookup. */
    void skinByName(Player who, Player target, String name) {
        for (String e : pool())
            if (dec(e)[0].equalsIgnoreCase(name)) {
                applyEntry(target, e, true);
                say(who, "Skin '" + name + "' applied" + (who == target ? ". Rejoin to see it on yourself." : " to " + target.getName() + "."));
                return;
            }
        if (cooling(who)) return;
        say(who, "Looking up the skin '" + name + "'...");
        Bukkit.getScheduler().runTaskAsynchronously(pl, () -> {
            ProfileProperty found = fetchAccount(name);
            Bukkit.getScheduler().runTask(pl, () -> {
                if (found == null) {
                    say(who, "There is no Minecraft skin named '" + name + "'. Use your own image with /skin url <png link>,"
                            + " /skin upload, or /skin clear to go back to your normal skin.");
                    return;
                }
                applySkin(target, name, found, true);
                say(who, "Skin changed to " + name + (who == target ? ". Others see it now; rejoin to see it on yourself." : " for " + target.getName() + "."));
            });
        });
    }

    ProfileProperty mineskin(String url, String variant) throws Exception {
        String key = cfg.getString("mineskin-api-key", "");
        String body = "{\"variant\":\"" + variant + "\",\"visibility\":\"unlisted\",\"url\":\""
                + url.replace("\\", "").replace("\"", "") + "\"}";
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("https://api.mineskin.org/v2/generate"))
                .timeout(Duration.ofSeconds(40)).header("Content-Type", "application/json")
                .header("User-Agent", "Brineland").POST(HttpRequest.BodyPublishers.ofString(body));
        if (!key.isEmpty()) b.header("Authorization", "Bearer " + key);
        HttpResponse<String> r = HttpClient.newHttpClient().send(b.build(), HttpResponse.BodyHandlers.ofString());
        Matcher mv = Pattern.compile("\"value\"\\s*:\\s*\"([^\"]+)\"").matcher(r.body());
        Matcher ms = Pattern.compile("\"signature\"\\s*:\\s*\"([^\"]+)\"").matcher(r.body());
        if (mv.find() && ms.find()) return new ProfileProperty("textures", mv.group(1), ms.group(1));
        throw new Exception("HTTP " + r.statusCode());
    }

    void skinByUrl(Player who, Player target, String url, String variant) {
        if (!url.matches("(?i)https?://\\S+")) {
            say(who, "Give a direct link to a 64x64 .png skin image, for example https://example.com/myskin.png");
            return;
        }
        if (cooling(who)) return;
        say(who, "Uploading your skin image... this can take up to 30 seconds.");
        Bukkit.getScheduler().runTaskAsynchronously(pl, () -> {
            ProfileProperty res = null;
            String err = "";
            try {
                res = mineskin(url, variant);
            } catch (Exception e) {
                err = String.valueOf(e.getMessage());
            }
            final ProfileProperty fin = res;
            final String ferr = err;
            Bukkit.getScheduler().runTask(pl, () -> {
                if (fin == null) {
                    say(who, "Could not use that image (" + ferr + "). The link must be a direct .png of a 64x64 skin."
                            + " If it keeps failing, an admin must add a free MineSkin API key as 'mineskin-api-key' in cosmetics.yml.");
                    return;
                }
                String seg = url.replaceAll("[?#].*$", "");
                seg = seg.substring(seg.lastIndexOf('/') + 1).replaceAll("(?i)\\.png$", "").replaceAll("[^A-Za-z0-9_-]", "");
                if (seg.length() > 14) seg = seg.substring(0, 14);
                applySkin(target, "url-" + (seg.isEmpty() ? "skin" : seg), fin, true);
                say(who, "Your custom skin is applied. Rejoin to see it on yourself.");
            });
        });
    }

    void clearSkin(Player p) {
        String u = p.getUniqueId().toString();
        String curE = cfg.getString("skins." + u);
        if (curE == null) {
            say(p, "No custom skin is active.");
            return;
        }
        String orig = cfg.getString("orig." + u, "");
        cfg.set("prev." + u, curE);
        cfg.set("skins." + u, null);
        save();
        PlayerProfile pr = p.getPlayerProfile();
        if (!orig.isEmpty()) pr.setProperty(prop(orig));
        else pr.removeProperty("textures");
        p.setPlayerProfile(pr);
        refresh(p);
        say(p, "Your own skin is back. Rejoin to see it on yourself.");
    }

    void undoSkin(Player p) {
        String u = p.getUniqueId().toString();
        String prev = cfg.getString("prev." + u);
        if (prev == null) {
            say(p, "Nothing to undo.");
            return;
        }
        String curE = cfg.getString("skins." + u);
        applyEntry(p, prev, false);
        if (curE != null) cfg.set("prev." + u, curE);
        save();
        say(p, "Went back to the skin '" + dec(prev)[0] + "'.");
    }

    void updateSkin(Player who, Player t) {
        String u = t.getUniqueId().toString();
        String curE = cfg.getString("skins." + u);
        if (curE == null) {
            refresh(t);
            say(who, "Skin refreshed.");
            return;
        }
        String label = dec(curE)[0];
        if (label.startsWith("url-")) {
            applyEntry(t, curE, false);
            say(who, "Skin refreshed.");
            return;
        }
        if (cooling(who)) return;
        Bukkit.getScheduler().runTaskAsynchronously(pl, () -> {
            ProfileProperty f = fetchAccount(label);
            Bukkit.getScheduler().runTask(pl, () -> {
                if (f == null) say(who, "Could not reach Mojang. Try again later.");
                else {
                    applySkin(t, label, f, false);
                    say(who, "Skin updated from Mojang.");
                }
            });
        });
    }

    void randomSkin(Player who, Player t) {
        String cur = cfg.getString("skins." + t.getUniqueId());
        List<String> l = new ArrayList<>(pool());
        if (cur != null) l.removeIf(x -> dec(x)[0].equalsIgnoreCase(dec(cur)[0]));
        if (l.isEmpty()) {
            say(who, "No saved skins yet. The pool grows as players change skins.");
            return;
        }
        String e = l.get(new Random().nextInt(l.size()));
        applyEntry(t, e, true);
        say(who, "Random skin: " + dec(e)[0]);
    }

    void listEntries(Player who, List<String> l, String title) {
        if (l.isEmpty()) {
            say(who, title + ": none yet.");
            return;
        }
        List<String> names = new ArrayList<>();
        for (String x : l) names.add(dec(x)[0]);
        say(who, title + ": " + String.join(", ", names) + ChatColor.DARK_GRAY + "  (apply with /skin <name>)");
    }

    /** Re-sends the player to everyone else so they see the new skin. */
    void refresh(Player p) {
        for (Player o : Bukkit.getOnlinePlayers()) if (o != p) o.hidePlayer(pl, p);
        Bukkit.getScheduler().runTaskLater(pl, () -> {
            boolean van = vanished(p);
            for (Player o : Bukkit.getOnlinePlayers()) {
                if (o == p) continue;
                if (van && !o.hasPermission("brineland.admin")) continue; // keep /vanish working
                o.showPlayer(pl, p);
            }
        }, 3L);
    }

    Player other(Player who, String[] a, int i) {
        if (a.length <= i) return who;
        Player t = Bukkit.getPlayerExact(a[i]);
        if (t == null || t == who) {
            if (t == null) say(who, "Player not found (or not a player name).");
            return t == null ? null : who;
        }
        if (!admin(who)) {
            say(who, "You can only change your own skin.");
            return null;
        }
        return t;
    }

    void skinHelp(Player p, String q) {
        String[] h = {
                "/skin <name> - use the skin of a Minecraft account (or a saved skin)",
                "/skin set <name> [player] [variant] - same, for another player (admin)",
                "/skin url <png link> [classic|slim] - use your own skin image",
                "/skin clear (or reset) [player] - back to your own skin",
                "/skin update (or refresh) [player] - fetch recent changes from Mojang",
                "/skin undo (or revert) [player] - go back to your previous skin",
                "/skin random [player] - random skin from the server pool",
                "/skin search <text> - search saved skins",
                "/skin history [player] - recently used skins",
                "/skin favourite - save your current skin; /skin favourites - list them",
                "/skin edit or /skin upload - links to make or upload a skin",
                "/skin gui - pick a skin from online players"};
        for (String x : h) if (q.isEmpty() || x.toLowerCase().contains(q.toLowerCase())) p.sendMessage(ChatColor.GRAY + x);
    }

    void skinCmd(Player p, String[] a) {
        if (a.length == 0 || a[0].equalsIgnoreCase("gui")) {
            openSkinGui(p);
            return;
        }
        String sub = a[0].toLowerCase();
        switch (sub) {
            case "set": {
                if (a.length < 2) {
                    say(p, "Usage: /skin set <name> [player] [variant]");
                    return;
                }
                Player t = other(p, a, 2);
                if (t != null) skinByName(p, t, a[1]);
                return;
            }
            case "url": {
                if (a.length < 2) {
                    say(p, "Usage: /skin url <png link> [classic|slim]");
                    return;
                }
                String v = a.length > 2 && a[2].equalsIgnoreCase("slim") ? "slim" : "classic";
                skinByUrl(p, p, a[1], v);
                return;
            }
            case "clear":
            case "reset": {
                Player t = other(p, a, 1);
                if (t != null) clearSkin(t);
                return;
            }
            case "update":
            case "refresh": {
                Player t = other(p, a, 1);
                if (t != null) updateSkin(p, t);
                return;
            }
            case "undo":
            case "revert": {
                Player t = other(p, a, 1);
                if (t != null) undoSkin(t);
                return;
            }
            case "random": {
                Player t = other(p, a, 1);
                if (t != null) randomSkin(p, t);
                return;
            }
            case "search": {
                if (a.length < 2) {
                    say(p, "Usage: /skin search <text>");
                    return;
                }
                List<String> r = new ArrayList<>();
                for (String x : pool()) if (dec(x)[0].toLowerCase().contains(a[1].toLowerCase())) r.add(x);
                listEntries(p, r.size() > 15 ? r.subList(0, 15) : r, "Matching skins");
                return;
            }
            case "history": {
                Player t = other(p, a, 1);
                if (t != null) listEntries(p, cfg.getStringList("history." + t.getUniqueId()), "Recent skins");
                return;
            }
            case "favourite":
            case "favorite": {
                String cur = cfg.getString("skins." + p.getUniqueId());
                if (cur == null) {
                    say(p, "Apply a skin first, then run /skin favourite.");
                    return;
                }
                List<String> f = cfg.getStringList("fav." + p.getUniqueId());
                f.removeIf(x -> dec(x)[0].equalsIgnoreCase(dec(cur)[0]));
                f.add(0, cur);
                cfg.set("fav." + p.getUniqueId(), f);
                save();
                say(p, "Saved '" + dec(cur)[0] + "' to your favourites.");
                return;
            }
            case "favourites":
            case "favorites": {
                Player t = other(p, a, 1);
                if (t != null) listEntries(p, cfg.getStringList("fav." + t.getUniqueId()), "Favourite skins");
                return;
            }
            case "edit":
            case "upload":
                p.sendMessage(Component.text("[Brineland] ", NamedTextColor.AQUA)
                        .append(Component.text("Click to open MineSkin (make/upload a skin), then use /skin url <png link>",
                                NamedTextColor.YELLOW).clickEvent(ClickEvent.openUrl("https://mineskin.org"))));
                return;
            case "help":
                skinHelp(p, a.length > 1 ? a[1] : "");
                return;
            default:
                skinByName(p, p, a[0]);
        }
    }

    // ------------------------------------------------------------ parrot / particles
    void setParrot(Player p, String variant, boolean store) {
        Parrot.Variant v;
        try {
            v = Parrot.Variant.valueOf(variant.toUpperCase());
        } catch (Exception e) {
            say(p, "Parrots: " + String.join(", ", PARROTS).toLowerCase());
            return;
        }
        Parrot par = p.getWorld().spawn(p.getLocation(), Parrot.class, x -> {
            x.setVariant(v);
            x.setSilent(true);
        });
        p.setShoulderEntityLeft(par);
        par.remove();
        if (store) {
            cfg.set("parrots." + p.getUniqueId(), v.name());
            save();
        }
    }

    void removeParrot(Player p) {
        p.setShoulderEntityLeft(null);
        cfg.set("parrots." + p.getUniqueId(), null);
        save();
    }

    Particle trail(String name) {
        switch (name.toUpperCase()) {
            case "HEART": return Particle.HEART;
            case "FLAME": return Particle.FLAME;
            case "END_ROD": return Particle.END_ROD;
            case "NOTE": return Particle.NOTE;
            case "CLOUD": return Particle.CLOUD;
            case "CRIT": return Particle.CRIT;
            case "SOUL_FIRE_FLAME": return Particle.SOUL_FIRE_FLAME;
            case "SNOWFLAKE": return Particle.SNOWFLAKE;
            default: return null;
        }
    }

    void tickFx() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            String u = p.getUniqueId().toString();
            String t = cfg.getString("trails." + u);
            if (t != null && !p.isDead() && !hidden(p)) {
                Particle pt = trail(t);
                if (pt != null) p.getWorld().spawnParticle(pt, p.getLocation().add(0, 1.0, 0), 4, 0.35, 0.5, 0.35, 0.01);
            }
            String par = cfg.getString("parrots." + u);
            long now = System.currentTimeMillis();
            if (par != null && p.getShoulderEntityLeft() == null && !p.isDead() && !p.isSwimming() && !p.isGliding()
                    && parrotCd.getOrDefault(p.getUniqueId(), 0L) < now) {
                parrotCd.put(p.getUniqueId(), now + 8000);
                setParrot(p, par, false);
            }
        }
    }

    // ------------------------------------------------------------ GUIs
    ItemStack icon(Material m, String name, String... lore) {
        ItemStack it = new ItemStack(m != null ? m : Material.PAPER);
        ItemMeta im = it.getItemMeta();
        im.setDisplayName(name);
        if (lore.length > 0) {
            List<String> l = new ArrayList<>();
            for (String x : lore) l.add(ChatColor.GRAY + x);
            im.setLore(l);
        }
        it.setItemMeta(im);
        return it;
    }

    void openSkinGui(Player p) {
        CG g = new CG();
        g.type = "skin";
        g.inv = Bukkit.createInventory(g, 54, ChatColor.DARK_AQUA + "Skins - click a player to copy");
        int i = 0;
        for (Player o : Bukkit.getOnlinePlayers()) {
            if (i >= 45) break;
            ItemStack it = new ItemStack(Material.PLAYER_HEAD);
            SkullMeta sm = (SkullMeta) it.getItemMeta();
            sm.setOwningPlayer(o);
            sm.setDisplayName(ChatColor.AQUA + o.getName());
            it.setItemMeta(sm);
            g.inv.setItem(i++, it);
            g.data.add(o.getUniqueId().toString());
        }
        g.inv.setItem(47, icon(Material.ENDER_EYE, ChatColor.GREEN + "Random skin"));
        g.inv.setItem(49, icon(Material.BARRIER, ChatColor.RED + "Back to my own skin"));
        g.inv.setItem(51, icon(Material.ARROW, ChatColor.YELLOW + "Undo last skin"));
        p.openInventory(g.inv);
    }

    void openAccGui(Player p) {
        CG g = new CG();
        g.type = "acc";
        g.inv = Bukkit.createInventory(g, 36, ChatColor.DARK_PURPLE + "Accessories: parrots and particles");
        Material[] eggs = {Material.RED_DYE, Material.BLUE_DYE, Material.GREEN_DYE, Material.CYAN_DYE, Material.GRAY_DYE};
        for (int i = 0; i < PARROTS.length; i++) {
            g.inv.setItem(i + 2, icon(eggs[i], ChatColor.GREEN + PARROTS[i].toLowerCase() + " parrot", "Sits on your shoulder."));
            g.data.add("parrot:" + PARROTS[i]);
        }
        Material[] tm = {Material.PINK_DYE, Material.BLAZE_POWDER, Material.END_ROD, Material.NOTE_BLOCK, Material.WHITE_WOOL,
                Material.IRON_SWORD, Material.SOUL_LANTERN, Material.SNOWBALL};
        for (int i = 0; i < TRAILS.length; i++) {
            g.inv.setItem(18 + i, icon(tm[i], ChatColor.LIGHT_PURPLE + TRAILS[i].toLowerCase().replace('_', ' ') + " particles"));
            g.data.add("trail:" + TRAILS[i]);
        }
        g.inv.setItem(31, icon(Material.BARRIER, ChatColor.RED + "Remove parrot and particles"));
        p.openInventory(g.inv);
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        if (e.getInventory().getHolder() instanceof CG) e.setCancelled(true);
    }

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        if (!(e.getInventory().getHolder() instanceof CG g)) return;
        e.setCancelled(true);
        if (!(e.getWhoClicked() instanceof Player p)) return;
        if (e.getClickedInventory() != e.getInventory()) return;
        int i = e.getSlot();
        if (g.type.equals("skin")) {
            if (i == 47) {
                p.closeInventory();
                randomSkin(p, p);
                return;
            }
            if (i == 49) {
                p.closeInventory();
                clearSkin(p);
                return;
            }
            if (i == 51) {
                p.closeInventory();
                undoSkin(p);
                return;
            }
            if (i < 0 || i >= g.data.size()) return;
            p.closeInventory();
            Player t = Bukkit.getPlayer(UUID.fromString(g.data.get(i)));
            ProfileProperty tx = t == null ? null : tex(t.getPlayerProfile());
            if (tx == null) {
                say(p, "That player is offline or has no skin data.");
                return;
            }
            applySkin(p, t.getName(), tx, true);
            say(p, "You now use " + t.getName() + "'s skin. Others see it now; rejoin to see it on yourself.");
            return;
        }
        if (i == 31) {
            p.closeInventory();
            removeParrot(p);
            cfg.set("trails." + p.getUniqueId(), null);
            save();
            say(p, "Parrot and particles removed.");
            return;
        }
        int idx = i >= 2 && i < 2 + PARROTS.length ? i - 2 : i >= 18 && i < 18 + TRAILS.length ? PARROTS.length + (i - 18) : -1;
        if (idx < 0 || idx >= g.data.size()) return;
        String[] x = g.data.get(idx).split(":", 2);
        p.closeInventory();
        if (x[0].equals("parrot")) {
            setParrot(p, x[1], true);
            say(p, "A parrot landed on your shoulder!");
        } else {
            cfg.set("trails." + p.getUniqueId(), x[1]);
            save();
            say(p, "Particle trail on: " + x[1].toLowerCase().replace('_', ' ') + ".");
        }
    }

    // ------------------------------------------------------------ API used by the Armory (accessory shop)
    public void equipParrot(Player p, String variant) {
        setParrot(p, variant, true);
    }

    public void equipTrail(Player p, String trail) {
        cfg.set("trails." + p.getUniqueId(), trail.toUpperCase());
        save();
    }

    public void clearAccessories(Player p) {
        removeParrot(p);
        cfg.set("trails." + p.getUniqueId(), null);
        save();
    }

    public String equippedParrot(UUID u) {
        return cfg.getString("parrots." + u);
    }

    public String equippedTrail(UUID u) {
        return cfg.getString("trails." + u);
    }

    // ------------------------------------------------------------ commands
    @Override
    public boolean onCommand(CommandSender s, Command c, String label, String[] a) {
        if (!(s instanceof Player p)) {
            s.sendMessage(Brineland.P + "Players only.");
            return true;
        }
        if (c.getName().equalsIgnoreCase("skin")) {
            skinCmd(p, a);
            return true;
        }
        Brineland main = (Brineland) pl;
        if (a.length == 0 || a[0].equalsIgnoreCase("gui")) {
            main.armory.accessories(p);
            return true;
        }
        String w = a[0].toLowerCase();
        if (w.equals("off")) {
            removeParrot(p);
            cfg.set("trails." + p.getUniqueId(), null);
            save();
            say(p, "Parrot and particles removed.");
        } else if (w.equals("parrot")) {
            if (a.length < 2) say(p, "Parrots: " + String.join(", ", PARROTS).toLowerCase());
            else if (!main.data.ownsAcc(p.getUniqueId(), "parrot:" + a[1].toUpperCase())) say(p, "Buy that parrot in the Accessory room first (/accessories).");
            else setParrot(p, a[1], true);
        } else if (w.equals("particles") || w.equals("trail")) {
            if (a.length < 2 || trail(a[1]) == null) say(p, "Particles: " + String.join(", ", TRAILS).toLowerCase());
            else if (!main.data.ownsAcc(p.getUniqueId(), "trail:" + a[1].toUpperCase())) say(p, "Buy those particles in the Accessory room first (/accessories).");
            else {
                cfg.set("trails." + p.getUniqueId(), a[1].toUpperCase());
                save();
                say(p, "Particle trail on.");
            }
        } else say(p, "Use /accessories, /accessories parrot <color>, /accessories particles <name> or /accessories off.");
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command c, String l, String[] a) {
        List<String> o = new ArrayList<>();
        if (c.getName().equalsIgnoreCase("skin")) {
            if (a.length == 1) {
                o.addAll(Arrays.asList(SKIN_SUBS));
                o.addAll(Tab.players());
                for (String x : pool()) o.add(dec(x)[0]);
            } else if (a.length == 2) {
                String sub = a[0].toLowerCase();
                if (sub.equals("set")) {
                    o.addAll(Tab.players());
                    for (String x : pool()) o.add(dec(x)[0]);
                } else if (Set.of("clear", "reset", "update", "refresh", "undo", "revert", "random", "history", "favourites").contains(sub))
                    o.addAll(Tab.players());
                else if (sub.equals("help")) o.addAll(Arrays.asList(SKIN_SUBS));
            } else if (a.length == 3 && a[0].equalsIgnoreCase("url")) o.addAll(Tab.of("classic", "slim"));
            else if (a.length == 4 && a[0].equalsIgnoreCase("set")) o.addAll(Tab.of("classic", "slim"));
        } else if (a.length == 1) {
            o.addAll(Tab.of("gui", "off", "parrot", "particles"));
        } else if (a.length == 2 && a[0].equalsIgnoreCase("parrot")) for (String x : PARROTS) o.add(x.toLowerCase());
        else if (a.length == 2 && (a[0].equalsIgnoreCase("particles") || a[0].equalsIgnoreCase("trail")))
            for (String x : TRAILS) o.add(x.toLowerCase());
        return Tab.filter(o, a);
    }

    // ------------------------------------------------------------ events
    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        String u = p.getUniqueId().toString();
        // refresh the saved ORIGINAL skin at every login (before our skin is applied),
        // so /skin clear never restores an outdated skin
        ProfileProperty real = tex(p.getPlayerProfile());
        if (real != null) {
            String enc = enc("original", real);
            if (!enc.equals(cfg.getString("orig." + u))) {
                cfg.set("orig." + u, enc);
                save();
            }
        }
        String entry = cfg.getString("skins." + u);
        if (entry != null) {
            PlayerProfile pr = p.getPlayerProfile();
            pr.setProperty(prop(entry));
            p.setPlayerProfile(pr);
            Bukkit.getScheduler().runTaskLater(pl, () -> refresh(p), 20L);
        }
        String par = cfg.getString("parrots." + u);
        if (par != null) Bukkit.getScheduler().runTaskLater(pl, () -> setParrot(p, par, false), 40L);
    }
}
