package me.brineland;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.*;

/** The Armory: buy guns, buy and equip skins, repair guns and pick your loadout. Opened with /shop or by the lobby NPCs. */
public class Armory implements Listener, CommandExecutor, TabCompleter {

    static class AG implements InventoryHolder {
        String type, arg;
        List<String> data = new ArrayList<>();
        Inventory inv;

        public Inventory getInventory() {
            return inv;
        }
    }

    final Brineland pl;

    public Armory(Brineland pl) {
        this.pl = pl;
        Bukkit.getPluginManager().registerEvents(this, pl);
        for (String c : new String[]{"shop", "loadout", "skins", "coins"}) {
            PluginCommand pc = pl.getCommand(c);
            if (pc == null) continue;
            pc.setExecutor(this);
            pc.setTabCompleter(this);
        }
    }

    void say(CommandSender s, String m) {
        s.sendMessage(Brineland.P + m);
    }

    ItemStack item(Material m, String name, String... lore) {
        ItemStack it = new ItemStack(m);
        ItemMeta im = it.getItemMeta();
        im.setDisplayName(name);
        List<String> l = new ArrayList<>();
        for (String x : lore) l.add(ChatColor.GRAY + x);
        im.setLore(l);
        it.setItemMeta(im);
        return it;
    }

    ItemStack model(String modelName, String name, List<String> lore) {
        ItemStack it = new ItemStack(Material.STICK);
        ItemMeta im = it.getItemMeta();
        im.setItemModel(new NamespacedKey("brineland", modelName));
        im.setDisplayName(name);
        im.setLore(lore);
        it.setItemMeta(im);
        return it;
    }

    AG make(String type, String arg, int size, String title) {
        AG g = new AG();
        g.type = type;
        g.arg = arg;
        g.inv = Bukkit.createInventory(g, size, title);
        return g;
    }

    String coinLine(Player p) {
        return ChatColor.GOLD + "" + pl.data.coins(p.getUniqueId()) + " coins";
    }

    // ------------------------------------------------------------ menus
    public void main(Player p) {
        AG g = make("main", "", 27, ChatColor.DARK_GRAY + "Armory  " + ChatColor.GOLD + pl.data.coins(p.getUniqueId()) + " coins");
        g.inv.setItem(10, model("ak47_gold", ChatColor.GOLD + "" + ChatColor.BOLD + "Weapons", Arrays.asList(ChatColor.GRAY + "Buy guns and choose your loadout.")));
        g.inv.setItem(12, model("m4_neon", ChatColor.AQUA + "" + ChatColor.BOLD + "Skins", Arrays.asList(ChatColor.GRAY + "Buy and equip gun skins.")));
        g.inv.setItem(14, item(Material.ANVIL, ChatColor.GREEN + "" + ChatColor.BOLD + "Repair", "Fix worn-out guns."));
        g.inv.setItem(16, item(Material.PLAYER_HEAD, ChatColor.YELLOW + "" + ChatColor.BOLD + "Your stats", statsLore(p)));
        g.inv.setItem(22, item(Material.GOLD_INGOT, coinLine(p), "Earn coins by winning rounds and matches."));
        p.openInventory(g.inv);
    }

    String[] statsLore(Player p) {
        UUID u = p.getUniqueId();
        Data d = pl.data;
        return new String[]{"ELO: " + d.elo(u), "Wins: " + d.stat(u, "wins") + "  Losses: " + d.stat(u, "losses"),
                "Kills: " + d.stat(u, "kills") + "  Deaths: " + d.stat(u, "deaths"),
                "Primary: " + Guns.GUNS.get(d.primary(u)).name, "Secondary: " + Guns.GUNS.get(d.secondary(u)).name};
    }

    void weapons(Player p) {
        UUID u = p.getUniqueId();
        AG g = make("weapons", "", 27, ChatColor.DARK_GRAY + "Weapons  " + ChatColor.GOLD + pl.data.coins(u) + " coins");
        int i = 0;
        for (Guns.Gun gun : Guns.GUNS.values()) {
            boolean owned = pl.data.ownsGun(u, gun.id);
            boolean eq = gun.id.equals(pl.data.primary(u)) || gun.id.equals(pl.data.secondary(u));
            List<String> l = new ArrayList<>();
            l.add(Guns.rarityColor(gun.rarity) + gun.rarity + ChatColor.GRAY + " " + gun.slot);
            l.add(ChatColor.GRAY + "Damage " + ChatColor.WHITE + gun.dmg + (gun.pellets > 1 ? " x" + gun.pellets : "") + (gun.burst > 1 ? " x" + gun.burst : "")
                    + ChatColor.GRAY + "  Mag " + ChatColor.WHITE + gun.mag + ChatColor.GRAY + "  Range " + ChatColor.WHITE + (int) gun.range);
            l.add(ChatColor.GRAY + "Durability " + ChatColor.WHITE + pl.data.dur(u, gun.id) + "/" + gun.maxDur);
            l.add("");
            if (eq) l.add(ChatColor.GREEN + "EQUIPPED  " + ChatColor.GRAY + "(click to re-equip)");
            else if (owned) l.add(ChatColor.GREEN + "OWNED - click to equip as " + gun.slot);
            else l.add(ChatColor.YELLOW + "Price: " + ChatColor.GOLD + gun.price + " coins" + ChatColor.GRAY + " - click to buy");
            g.inv.setItem(i, model(Guns.modelId(gun.id, pl.data.skin(u, gun.id)), Guns.skinColor(pl.data.skin(u, gun.id)) + "" + ChatColor.BOLD + gun.name, l));
            g.data.add(gun.id);
            i++;
        }
        g.inv.setItem(22, item(Material.ARROW, ChatColor.YELLOW + "Back"));
        p.openInventory(g.inv);
    }

    void skinPick(Player p) {
        UUID u = p.getUniqueId();
        AG g = make("skinpick", "", 27, ChatColor.DARK_GRAY + "Pick a gun for skins");
        int i = 0;
        for (Guns.Gun gun : Guns.GUNS.values()) {
            if (!pl.data.ownsGun(u, gun.id)) continue;
            g.inv.setItem(i++, model(Guns.modelId(gun.id, pl.data.skin(u, gun.id)), Guns.skinColor(pl.data.skin(u, gun.id)) + "" + ChatColor.BOLD + gun.name,
                    Arrays.asList(ChatColor.GRAY + "Current skin: " + Guns.skinColor(pl.data.skin(u, gun.id)) + Guns.skinDef(pl.data.skin(u, gun.id))[1], ChatColor.GREEN + "Click to see skins")));
            g.data.add(gun.id);
        }
        g.inv.setItem(26, item(Material.ARROW, ChatColor.YELLOW + "Back"));
        g.inv.setItem(25, model("knife_default", ChatColor.WHITE + "" + ChatColor.BOLD + "Combat Knife", Arrays.asList(ChatColor.GREEN + "Click to see skins")));
        g.data.add("knife");
        p.openInventory(g.inv);
    }

    void skinMenu(Player p, String gun) {
        UUID u = p.getUniqueId();
        String name = gun.equals("knife") ? "Combat Knife" : Guns.GUNS.get(gun).name;
        AG g = make("skins", gun, 18, ChatColor.DARK_GRAY + name + " skins  " + ChatColor.GOLD + pl.data.coins(u));
        for (int i = 0; i < Guns.SKINS.length; i++) {
            String[] s = Guns.SKINS[i];
            boolean owned = pl.data.ownsSkin(u, gun, s[0]);
            boolean eq = pl.data.skin(u, gun).equals(s[0]);
            List<String> l = new ArrayList<>();
            l.add(eq ? ChatColor.GREEN + "EQUIPPED" : owned ? ChatColor.GREEN + "Owned - click to equip"
                    : ChatColor.YELLOW + "Price: " + ChatColor.GOLD + s[3] + " coins" + ChatColor.GRAY + " - click to buy");
            g.inv.setItem(i, model(Guns.modelId(gun, s[0]), Guns.skinColor(s[0]) + "" + ChatColor.BOLD + s[1], l));
            g.data.add(s[0]);
        }
        g.inv.setItem(17, item(Material.ARROW, ChatColor.YELLOW + "Back"));
        p.openInventory(g.inv);
    }

    int repairCost(int cur, int max) {
        return Math.max(1, (int) Math.ceil((max - cur) / 10.0));
    }

    void repair(Player p) {
        UUID u = p.getUniqueId();
        AG g = make("repair", "", 27, ChatColor.DARK_GRAY + "Repair  " + ChatColor.GOLD + pl.data.coins(u) + " coins");
        int i = 0, total = 0;
        for (Guns.Gun gun : Guns.GUNS.values()) {
            if (!pl.data.ownsGun(u, gun.id)) continue;
            int cur = pl.data.dur(u, gun.id);
            List<String> l = new ArrayList<>();
            l.add(ChatColor.GRAY + "Durability: " + pl.guns.bar(cur, gun.maxDur) + ChatColor.GRAY + " " + cur + "/" + gun.maxDur);
            if (cur >= gun.maxDur) l.add(ChatColor.GREEN + "Perfect condition");
            else {
                int cost = repairCost(cur, gun.maxDur);
                total += cost;
                l.add(ChatColor.YELLOW + "Repair cost: " + ChatColor.GOLD + cost + " coins" + ChatColor.GRAY + " - click");
            }
            g.inv.setItem(i++, model(Guns.modelId(gun.id, pl.data.skin(u, gun.id)), ChatColor.WHITE + "" + ChatColor.BOLD + gun.name, l));
            g.data.add(gun.id);
        }
        g.inv.setItem(24, item(Material.ANVIL, ChatColor.GREEN + "Repair everything", "Total: " + total + " coins"));
        g.inv.setItem(26, item(Material.ARROW, ChatColor.YELLOW + "Back"));
        p.openInventory(g.inv);
    }

    // ------------------------------------------------------------ clicks
    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        if (e.getInventory().getHolder() instanceof AG) e.setCancelled(true);
    }

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        if (!(e.getInventory().getHolder() instanceof AG g)) return;
        e.setCancelled(true);
        if (!(e.getWhoClicked() instanceof Player p) || e.getClickedInventory() != e.getInventory()) return;
        int s = e.getSlot();
        UUID u = p.getUniqueId();
        Data d = pl.data;
        switch (g.type) {
            case "main":
                if (s == 10) weapons(p);
                else if (s == 12) skinPick(p);
                else if (s == 14) repair(p);
                else if (s == 16 || s == 22) main(p);
                break;
            case "weapons": {
                if (s == 22) {
                    main(p);
                    break;
                }
                if (s < 0 || s >= g.data.size()) break;
                Guns.Gun gun = Guns.GUNS.get(g.data.get(s));
                if (!d.ownsGun(u, gun.id)) {
                    if (d.coins(u) < gun.price) {
                        say(p, ChatColor.RED + "Not enough coins. You need " + gun.price + ".");
                        break;
                    }
                    d.addCoins(u, -gun.price);
                    d.giveGun(u, gun.id);
                    say(p, "Bought " + gun.name + "!");
                }
                d.setLoadout(u, gun.slot, gun.id);
                say(p, gun.name + " equipped as your " + gun.slot + " weapon.");
                weapons(p);
                break;
            }
            case "skinpick":
                if (s == 26) main(p);
                else if (s == 25) skinMenu(p, "knife");
                else if (s >= 0 && s < g.data.size() - 1) skinMenu(p, g.data.get(s));
                break;
            case "skins": {
                if (s == 17) {
                    skinPick(p);
                    break;
                }
                if (s < 0 || s >= g.data.size()) break;
                String sk = g.data.get(s);
                if (!d.ownsSkin(u, g.arg, sk)) {
                    int price = Integer.parseInt(Guns.skinDef(sk)[3]);
                    if (d.coins(u) < price) {
                        say(p, ChatColor.RED + "Not enough coins. You need " + price + ".");
                        break;
                    }
                    d.addCoins(u, -price);
                    d.giveSkin(u, g.arg, sk);
                    say(p, "Bought the " + Guns.skinDef(sk)[1] + " skin!");
                }
                d.setSkin(u, g.arg, sk);
                say(p, Guns.skinDef(sk)[1] + " equipped.");
                skinMenu(p, g.arg);
                break;
            }
            case "repair": {
                if (s == 26) {
                    main(p);
                    break;
                }
                List<String> ids = new ArrayList<>();
                if (s == 24) ids.addAll(g.data);
                else if (s >= 0 && s < g.data.size()) ids.add(g.data.get(s));
                int spent = 0;
                for (String id : ids) {
                    Guns.Gun gun = Guns.GUNS.get(id);
                    int cur = d.dur(u, id);
                    if (cur >= gun.maxDur) continue;
                    int cost = repairCost(cur, gun.maxDur);
                    if (d.coins(u) < cost) {
                        say(p, ChatColor.RED + "Not enough coins to repair " + gun.name + " (" + cost + ").");
                        break;
                    }
                    d.addCoins(u, -cost);
                    d.setDur(u, id, gun.maxDur);
                    spent += cost;
                }
                if (spent > 0) say(p, "Repaired for " + spent + " coins.");
                repair(p);
                break;
            }
            default:
                break;
        }
    }

    // ------------------------------------------------------------ commands
    @Override
    public boolean onCommand(CommandSender s, Command c, String label, String[] a) {
        String n = c.getName().toLowerCase();
        if (n.equals("coins")) {
            if (a.length >= 3 && s.hasPermission("brineland.admin")) {
                Player t = Bukkit.getPlayerExact(a[1]);
                if (t == null) {
                    say(s, "Player not found.");
                    return true;
                }
                int v;
                try {
                    v = Integer.parseInt(a[2]);
                } catch (Exception ex) {
                    return false;
                }
                switch (a[0].toLowerCase()) {
                    case "give": pl.data.addCoins(t.getUniqueId(), v); break;
                    case "take": pl.data.addCoins(t.getUniqueId(), -v); break;
                    case "set": pl.data.setCoins(t.getUniqueId(), v); break;
                    default: return false;
                }
                say(s, t.getName() + " now has " + pl.data.coins(t.getUniqueId()) + " coins.");
                return true;
            }
            if (!(s instanceof Player p)) return false;
            say(p, "You have " + coinLine(p));
            return true;
        }
        if (!(s instanceof Player p)) {
            say(s, "Players only.");
            return true;
        }
        if (pl.auth != null && pl.auth.isLocked(p)) {
            say(p, "Log in first.");
            return true;
        }
        String sub = a.length > 0 ? a[0].toLowerCase() : "";
        if (n.equals("loadout") || sub.equals("weapons")) weapons(p);
        else if (n.equals("skins") || sub.equals("skins")) skinPick(p);
        else if (sub.equals("repair")) repair(p);
        else main(p);
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command c, String l, String[] a) {
        List<String> o = new ArrayList<>();
        if (c.getName().equalsIgnoreCase("shop") && a.length == 1) o.addAll(Tab.of("weapons", "skins", "repair"));
        if (c.getName().equalsIgnoreCase("coins")) {
            if (a.length == 1) o.addAll(Tab.of("give", "take", "set"));
            else if (a.length == 2) o.addAll(Tab.players());
        }
        return Tab.filter(o, a);
    }
}
