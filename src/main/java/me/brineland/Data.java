package me.brineland;

import org.bukkit.Bukkit;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.util.*;

/** Saved player data for the shooting game: coins, owned guns/skins, equipped loadout, durability, stats and ELO. */
public class Data {

    public static final int START_COINS = 500;

    final Brineland pl;
    final File file;
    final YamlConfiguration cfg;
    boolean dirty;

    public Data(Brineland pl) {
        this.pl = pl;
        pl.getDataFolder().mkdirs();
        file = new File(pl.getDataFolder(), "players.yml");
        cfg = YamlConfiguration.loadConfiguration(file);
        Bukkit.getScheduler().runTaskTimer(pl, () -> {
            if (dirty) save();
        }, 600, 600);
    }

    public void save() {
        dirty = false;
        try {
            cfg.save(file);
        } catch (IOException e) {
            pl.getLogger().warning("Could not save players.yml: " + e.getMessage());
        }
    }

    String p(UUID u) {
        return "players." + u + ".";
    }

    // ---- coins
    public int coins(UUID u) {
        return cfg.getInt(p(u) + "coins", START_COINS);
    }

    public void setCoins(UUID u, int n) {
        cfg.set(p(u) + "coins", Math.max(0, n));
        dirty = true;
    }

    public void addCoins(UUID u, int n) {
        setCoins(u, coins(u) + n);
    }

    // ---- guns
    public boolean ownsGun(UUID u, String gun) {
        if (gun.equals("knife")) return true;
        Guns.Gun g = Guns.GUNS.get(gun);
        if (g == null) return false;
        return g.price <= 0 || cfg.getStringList(p(u) + "guns").contains(gun);
    }

    public void giveGun(UUID u, String gun) {
        List<String> l = cfg.getStringList(p(u) + "guns");
        if (!l.contains(gun)) l.add(gun);
        cfg.set(p(u) + "guns", l);
        dirty = true;
    }

    public boolean ownsSkin(UUID u, String gun, String skin) {
        return skin.equals("default") || cfg.getStringList(p(u) + "skins." + gun).contains(skin);
    }

    public void giveSkin(UUID u, String gun, String skin) {
        List<String> l = cfg.getStringList(p(u) + "skins." + gun);
        if (!l.contains(skin)) l.add(skin);
        cfg.set(p(u) + "skins." + gun, l);
        dirty = true;
    }

    public String skin(UUID u, String gun) {
        return cfg.getString(p(u) + "equip." + gun, "default");
    }

    public void setSkin(UUID u, String gun, String skin) {
        cfg.set(p(u) + "equip." + gun, skin);
        dirty = true;
    }

    public String primary(UUID u) {
        String s = cfg.getString(p(u) + "primary", "mp5");
        return ownsGun(u, s) ? s : "mp5";
    }

    public String secondary(UUID u) {
        String s = cfg.getString(p(u) + "secondary", "pistol");
        return ownsGun(u, s) ? s : "pistol";
    }

    public void setLoadout(UUID u, String slot, String gun) {
        cfg.set(p(u) + slot, gun);
        dirty = true;
    }

    // ---- accessories (parrots and particle trails bought in the Accessory room)
    public boolean ownsAcc(UUID u, String id) {
        return cfg.getStringList(p(u) + "acc").contains(id);
    }

    public void giveAcc(UUID u, String id) {
        List<String> l = cfg.getStringList(p(u) + "acc");
        if (!l.contains(id)) l.add(id);
        cfg.set(p(u) + "acc", l);
        dirty = true;
    }

    // ---- favourite arena map (0-7, -1 = none)
    public int favMap(UUID u) {
        return cfg.getInt(p(u) + "favmap", -1);
    }

    public void setFavMap(UUID u, int idx) {
        cfg.set(p(u) + "favmap", idx);
        dirty = true;
    }

    // ---- /pay
    public UUID findByName(String name) {
        org.bukkit.entity.Player on = Bukkit.getPlayerExact(name);
        if (on != null) return on.getUniqueId();
        org.bukkit.configuration.ConfigurationSection s = cfg.getConfigurationSection("players");
        if (s != null)
            for (String k : s.getKeys(false))
                if (name.equalsIgnoreCase(cfg.getString("players." + k + ".name", ""))) return UUID.fromString(k);
        return null;
    }

    /** Moves coins between two players. Returns null on success or an error message. */
    public String pay(UUID from, UUID to, int amount) {
        if (from.equals(to)) return "You can't pay yourself.";
        if (amount <= 0) return "The amount must be at least 1.";
        if (coins(from) < amount) return "You only have " + coins(from) + " coins.";
        addCoins(from, -amount);
        addCoins(to, amount);
        return null;
    }

    // ---- stats and ELO
    public int stat(UUID u, String key) {
        return cfg.getInt(p(u) + "stats." + key, 0);
    }

    public void addStat(UUID u, String key, int n) {
        cfg.set(p(u) + "stats." + key, stat(u, key) + n);
        dirty = true;
    }

    public int elo(UUID u) {
        return cfg.getInt(p(u) + "elo", 1000);
    }

    public void setElo(UUID u, int v) {
        cfg.set(p(u) + "elo", Math.max(0, v));
        cfg.set(p(u) + "name", Optional.ofNullable(Bukkit.getOfflinePlayer(u).getName()).orElse("?"));
        dirty = true;
    }

    public void remember(UUID u, String name) {
        cfg.set(p(u) + "name", name);
        dirty = true;
    }

    /** Top players by ELO as "name:elo" pairs. */
    public List<String> top(int n) {
        List<String[]> all = new ArrayList<>();
        ConfigurationSection s = cfg.getConfigurationSection("players");
        if (s != null)
            for (String k : s.getKeys(false))
                all.add(new String[]{cfg.getString("players." + k + ".name", "?"), String.valueOf(cfg.getInt("players." + k + ".elo", 1000))});
        all.sort((x, y) -> Integer.parseInt(y[1]) - Integer.parseInt(x[1]));
        List<String> out = new ArrayList<>();
        for (int i = 0; i < Math.min(n, all.size()); i++) out.add(all.get(i)[0] + ":" + all.get(i)[1]);
        return out;
    }
}
