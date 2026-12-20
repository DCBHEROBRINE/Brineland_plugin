package me.brineland;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.OfflinePlayer;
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

import java.util.*;

/**
 * The Armory: buy guns, gun skins and accessories (parrots, particles) with coins, pick your loadout and favourite map.
 * Opened with /shop, /skins, /loadout, /accessories or by the NPCs in the lobby rooms. Also handles /coins and /pay.
 */
public class Armory implements Listener, CommandExecutor, TabCompleter {

    static class AG implements InventoryHolder {
        String type, arg;
        final Map<Integer, String> map = new HashMap<>();
        Inventory inv;

        public Inventory getInventory() {
            return inv;
        }
    }

    /** the 28 inner slots of a 54-slot menu (rows 2-5, columns 2-8) */
    static final int[] INNER = {10, 11, 12, 13, 14, 15, 16, 19, 20, 21, 22, 23, 24, 25, 28, 29, 30, 31, 32, 33, 34, 37, 38, 39, 40, 41, 42, 43};

    static final String[] PARROTS = {"RED", "BLUE", "GREEN", "CYAN", "GRAY"};
    static final int[] PARROT_PRICE = {600, 700, 800, 900, 1000};
    static final String[] TRAILS = {"HEART", "FLAME", "END_ROD", "NOTE", "CLOUD", "CRIT", "SOUL_FIRE_FLAME", "SNOWFLAKE"};
    static final int[] TRAIL_PRICE = {500, 700, 900, 600, 500, 600, 1200, 1000};

    final Brineland pl;

    public Armory(Brineland pl) {
        this.pl = pl;
        Bukkit.getPluginManager().registerEvents(this, pl);
        for (String c : new String[]{"shop", "loadout", "skins", "coins", "pay"}) {
            PluginCommand pc = pl.getCommand(c);
            if (pc == null) continue;
            pc.setExecutor(this);
            pc.setTabCompleter(this);
        }
    }

    void say(CommandSender s, String m) {
        s.sendMessage(Brineland.P + m);
    }

    // ------------------------------------------------------------ item helpers
    ItemStack model(Material base, String modelName, String name, List<String> lore) {
        ItemStack it = new ItemStack(base);
        ItemMeta im = it.getItemMeta();
        im.setItemModel(new NamespacedKey(pl, modelName));
        im.setDisplayName(name);
        if (lore != null) im.setLore(lore);
        it.setItemMeta(im);
        return it;
    }

    ItemStack icon(String modelName, String name, String... lore) {
        List<String> l = new ArrayList<>();
        for (String x : lore) l.add(ChatColor.GRAY + x);
        return model(Material.PAPER, modelName, name, l);
    }

    ItemStack filler(String modelName) {
        return model(Material.GRAY_STAINED_GLASS_PANE, modelName, " ", null);
    }

    /** dark frame: every empty slot gets a themed pane. */
    void frame(Inventory inv, boolean gold) {
        for (int i = 0; i < inv.getSize(); i++) {
            if (inv.getItem(i) != null) continue;
            boolean edge = i < 9 || i >= inv.getSize() - 9 || i % 9 == 0 || i % 9 == 8;
            inv.setItem(i, filler(edge ? (gold ? "ui_pane_gold" : "ui_pane_edge") : "ui_pane"));
        }
    }

    AG make(String type, String arg, int size, String title) {
        AG g = new AG();
        g.type = type;
        g.arg = arg;
        g.inv = Bukkit.createInventory(g, size, title);
        return g;
    }

    void put(AG g, int slot, ItemStack it, String key) {
        g.inv.setItem(slot, it);
        if (key != null) g.map.put(slot, key);
    }

    String title(String t, Player p) {
        return ChatColor.DARK_GRAY + "" + ChatColor.BOLD + "\u00bb " + ChatColor.GOLD + "" + ChatColor.BOLD + t + ChatColor.DARK_GRAY + "" + ChatColor.BOLD
                + " \u00ab  " + ChatColor.YELLOW + pl.data.coins(p.getUniqueId());
    }

    ItemStack coinItem(Player p) {
        return icon("ui_coin", ChatColor.GOLD + "" + ChatColor.BOLD + pl.data.coins(p.getUniqueId()) + " coins", "Win rounds and matches to earn more.");
    }

    boolean charge(Player p, int price) {
        if (pl.data.coins(p.getUniqueId()) < price) {
            say(p, ChatColor.RED + "Not enough coins. You need " + price + ".");
            p.playSound(p.getLocation(), "block.note_block.bass", 1f, 0.6f);
            return false;
        }
        pl.data.addCoins(p.getUniqueId(), -price);
        p.playSound(p.getLocation(), "entity.player.levelup", 0.7f, 1.4f);
        return true;
    }

    // ------------------------------------------------------------ menus
    public void main(Player p) {
        AG g = make("main", "", 27, title("ARMORY", p));
        put(g, 10, icon("ui_weapons", ChatColor.GOLD + "" + ChatColor.BOLD + "Weapons", "Buy guns and choose your loadout."), "weapons");
        put(g, 12, icon("ui_skins", ChatColor.AQUA + "" + ChatColor.BOLD + "Gun Skins", "Buy and equip skins."), "skins");
        put(g, 14, icon("ui_acc", ChatColor.LIGHT_PURPLE + "" + ChatColor.BOLD + "Accessories", "Parrots and particle trails."), "acc");
        put(g, 16, icon("ui_map", ChatColor.GREEN + "" + ChatColor.BOLD + "Favourite Map", "Pick the arena you like most."), "map");
        put(g, 4, coinItem(p), null);
        frame(g.inv, true);
        p.openInventory(g.inv);
    }

    void weapons(Player p) {
        UUID u = p.getUniqueId();
        AG g = make("weapons", "", 54, title("WEAPONS", p));
        List<Guns.Gun> order = new ArrayList<>();
        for (Guns.Gun x : Guns.GUNS.values()) if (x.slot.equals("secondary")) order.add(x);
        for (Guns.Gun x : Guns.GUNS.values()) if (x.slot.equals("primary")) order.add(x);
        for (int i = 0; i < order.size() && i < INNER.length; i++) {
            Guns.Gun gun = order.get(i);
            boolean owned = pl.data.ownsGun(u, gun.id);
            boolean eq = gun.id.equals(pl.data.primary(u)) || gun.id.equals(pl.data.secondary(u));
            String skin = pl.data.skin(u, gun.id);
            List<String> l = new ArrayList<>();
            l.add(Guns.rarityColor(gun.rarity) + gun.rarity + ChatColor.GRAY + " " + gun.slot);
            l.add(ChatColor.GRAY + "Damage " + ChatColor.WHITE + gun.dmg + (gun.pellets > 1 ? " x" + gun.pellets : "") + (gun.burst > 1 ? " x" + gun.burst : ""));
            l.add(ChatColor.GRAY + "Magazine " + ChatColor.WHITE + gun.mag + ChatColor.GRAY + "   Range " + ChatColor.WHITE + (int) gun.range);
            l.add("");
            if (eq) l.add(ChatColor.GREEN + "" + ChatColor.BOLD + "EQUIPPED");
            else if (owned) l.add(ChatColor.GREEN + "Owned " + ChatColor.GRAY + "- click to equip as " + gun.slot);
            else l.add(ChatColor.YELLOW + "Price: " + ChatColor.GOLD + gun.price + " coins" + ChatColor.GRAY + " - click to buy");
            put(g, INNER[i], model(Material.STICK, Guns.modelId(gun.id, skin), Guns.skinColor(skin) + "" + ChatColor.BOLD + gun.name, l), gun.id);
        }
        put(g, 4, coinItem(p), null);
        put(g, 49, icon("ui_back", ChatColor.YELLOW + "" + ChatColor.BOLD + "Back"), "back");
        frame(g.inv, false);
        p.openInventory(g.inv);
    }

    void skinPick(Player p) {
        UUID u = p.getUniqueId();
        AG g = make("skinpick", "", 54, title("SKINS", p));
        int i = 0;
        for (Guns.Gun gun : Guns.GUNS.values()) {
            if (!pl.data.ownsGun(u, gun.id) || i >= INNER.length - 1) continue;
            String skin = pl.data.skin(u, gun.id);
            put(g, INNER[i++], model(Material.STICK, Guns.modelId(gun.id, skin), Guns.skinColor(skin) + "" + ChatColor.BOLD + gun.name,
                    Arrays.asList(ChatColor.GRAY + "Skin: " + Guns.skinColor(skin) + Guns.skinDef(skin)[1], ChatColor.GREEN + "Click to see skins")), gun.id);
        }
        String ks = pl.data.skin(u, "knife");
        put(g, INNER[i], model(Material.STICK, "knife_" + ks, Guns.skinColor(ks) + "" + ChatColor.BOLD + "Combat Knife",
                Arrays.asList(ChatColor.GRAY + "Skin: " + Guns.skinColor(ks) + Guns.skinDef(ks)[1], ChatColor.GREEN + "Click to see skins")), "knife");
        put(g, 4, coinItem(p), null);
        put(g, 49, icon("ui_back", ChatColor.YELLOW + "" + ChatColor.BOLD + "Back"), "back");
        frame(g.inv, false);
        p.openInventory(g.inv);
    }

    void skinMenu(Player p, String gun) {
        UUID u = p.getUniqueId();
        String name = gun.equals("knife") ? "Combat Knife" : Guns.GUNS.get(gun).name;
        AG g = make("skins", gun, 54, title(name.toUpperCase(), p));
        for (int i = 0; i < Guns.SKINS.length && i < INNER.length; i++) {
            String[] s = Guns.SKINS[i];
            boolean owned = pl.data.ownsSkin(u, gun, s[0]);
            boolean eq = pl.data.skin(u, gun).equals(s[0]);
            List<String> l = new ArrayList<>();
            l.add(eq ? ChatColor.GREEN + "" + ChatColor.BOLD + "EQUIPPED" : owned ? ChatColor.GREEN + "Owned " + ChatColor.GRAY + "- click to equip"
                    : ChatColor.YELLOW + "Price: " + ChatColor.GOLD + s[3] + " coins" + ChatColor.GRAY + " - click to buy");
            put(g, INNER[i], model(Material.STICK, Guns.modelId(gun, s[0]), Guns.skinColor(s[0]) + "" + ChatColor.BOLD + s[1], l), s[0]);
        }
        put(g, 4, coinItem(p), null);
        put(g, 49, icon("ui_back", ChatColor.YELLOW + "" + ChatColor.BOLD + "Back"), "back");
        frame(g.inv, false);
        p.openInventory(g.inv);
    }

    public void accessories(Player p) {
        UUID u = p.getUniqueId();
        AG g = make("acc", "", 54, title("ACCESSORIES", p));
        String eqParrot = pl.cosmetics == null ? null : pl.cosmetics.equippedParrot(u);
        String eqTrail = pl.cosmetics == null ? null : pl.cosmetics.equippedTrail(u);
        for (int i = 0; i < PARROTS.length; i++) {
            String id = "parrot:" + PARROTS[i];
            boolean owned = pl.data.ownsAcc(u, id);
            boolean eq = PARROTS[i].equals(eqParrot);
            put(g, 10 + i, icon("acc_parrot_" + PARROTS[i].toLowerCase(), ChatColor.GREEN + "" + ChatColor.BOLD + PARROTS[i].charAt(0) + PARROTS[i].substring(1).toLowerCase() + " Parrot",
                    "Sits on your shoulder.", eq ? ChatColor.GREEN + "EQUIPPED" : owned ? ChatColor.GREEN + "Owned - click to equip"
                            : ChatColor.YELLOW + "Price: " + ChatColor.GOLD + PARROT_PRICE[i] + " coins - click to buy"), id);
        }
        int[] trailSlots = {19, 20, 21, 22, 23, 24, 25, 28};
        for (int i = 0; i < TRAILS.length; i++) {
            String id = "trail:" + TRAILS[i];
            boolean owned = pl.data.ownsAcc(u, id);
            boolean eq = TRAILS[i].equals(eqTrail);
            put(g, trailSlots[i], icon("acc_trail_" + TRAILS[i].toLowerCase(), ChatColor.LIGHT_PURPLE + "" + ChatColor.BOLD + TRAILS[i].toLowerCase().replace('_', ' ') + " particles",
                    "A trail that follows you.", eq ? ChatColor.GREEN + "EQUIPPED" : owned ? ChatColor.GREEN + "Owned - click to equip"
                            : ChatColor.YELLOW + "Price: " + ChatColor.GOLD + TRAIL_PRICE[i] + " coins - click to buy"), id);
        }
        put(g, 4, coinItem(p), null);
        put(g, 48, icon("ui_back", ChatColor.YELLOW + "" + ChatColor.BOLD + "Back"), "back");
        put(g, 50, model(Material.BARRIER, "ui_remove", ChatColor.RED + "" + ChatColor.BOLD + "Remove parrot and particles", null), "remove");
        frame(g.inv, false);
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
        String key = g.map.get(e.getSlot());
        if (key == null) return;
        UUID u = p.getUniqueId();
        Data d = pl.data;
        switch (g.type) {
            case "main":
                if (key.equals("weapons")) weapons(p);
                else if (key.equals("skins")) skinPick(p);
                else if (key.equals("acc")) accessories(p);
                else if (key.equals("map") && pl.arena != null) pl.arena.mapMenu(p);
                break;
            case "weapons": {
                if (key.equals("back")) {
                    main(p);
                    break;
                }
                Guns.Gun gun = Guns.GUNS.get(key);
                if (gun == null) break;
                if (!d.ownsGun(u, gun.id)) {
                    if (!charge(p, gun.price)) break;
                    d.giveGun(u, gun.id);
                    say(p, ChatColor.GREEN + "Bought " + gun.name + "!");
                }
                d.setLoadout(u, gun.slot, gun.id);
                say(p, gun.name + " equipped as your " + gun.slot + " weapon.");
                weapons(p);
                break;
            }
            case "skinpick":
                if (key.equals("back")) main(p);
                else skinMenu(p, key);
                break;
            case "skins": {
                if (key.equals("back")) {
                    skinPick(p);
                    break;
                }
                if (!d.ownsSkin(u, g.arg, key)) {
                    if (!charge(p, Integer.parseInt(Guns.skinDef(key)[3]))) break;
                    d.giveSkin(u, g.arg, key);
                    say(p, ChatColor.GREEN + "Bought the " + Guns.skinDef(key)[1] + " skin!");
                }
                d.setSkin(u, g.arg, key);
                say(p, Guns.skinDef(key)[1] + " equipped.");
                skinMenu(p, g.arg);
                break;
            }
            case "acc": {
                if (key.equals("back")) {
                    main(p);
                    break;
                }
                if (key.equals("remove")) {
                    if (pl.cosmetics != null) pl.cosmetics.clearAccessories(p);
                    say(p, "Parrot and particles removed.");
                    accessories(p);
                    break;
                }
                String[] x = key.split(":", 2);
                int price = 0;
                if (x[0].equals("parrot")) for (int i = 0; i < PARROTS.length; i++) if (PARROTS[i].equals(x[1])) price = PARROT_PRICE[i];
                if (x[0].equals("trail")) for (int i = 0; i < TRAILS.length; i++) if (TRAILS[i].equals(x[1])) price = TRAIL_PRICE[i];
                if (!d.ownsAcc(u, key)) {
                    if (!charge(p, price)) break;
                    d.giveAcc(u, key);
                    say(p, ChatColor.GREEN + "Bought it!");
                }
                if (pl.cosmetics != null) {
                    if (x[0].equals("parrot")) pl.cosmetics.equipParrot(p, x[1]);
                    else pl.cosmetics.equipTrail(p, x[1]);
                }
                accessories(p);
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
            say(p, "You have " + ChatColor.GOLD + pl.data.coins(p.getUniqueId()) + " coins.");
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
        if (n.equals("pay")) {
            if (a.length < 2) return false;
            int amount;
            try {
                amount = Integer.parseInt(a[1]);
            } catch (Exception ex) {
                say(p, ChatColor.RED + "'" + a[1] + "' is not a whole number.");
                return true;
            }
            UUID to = pl.data.findByName(a[0]);
            if (to == null) {
                OfflinePlayer o = Bukkit.getOfflinePlayerIfCached(a[0]);
                if (o != null && o.hasPlayedBefore()) to = o.getUniqueId();
            }
            if (to == null) {
                say(p, ChatColor.RED + "Player '" + a[0] + "' was not found.");
                return true;
            }
            String err = pl.data.pay(p.getUniqueId(), to, amount);
            if (err != null) {
                say(p, ChatColor.RED + err);
                return true;
            }
            String toName = Optional.ofNullable(Bukkit.getOfflinePlayer(to).getName()).orElse(a[0]);
            say(p, ChatColor.GREEN + "You paid " + amount + " coins to " + toName + ". You have " + pl.data.coins(p.getUniqueId()) + " left.");
            Player tp = Bukkit.getPlayer(to);
            if (tp != null) {
                say(tp, ChatColor.GREEN + p.getName() + " paid you " + amount + " coins!");
                tp.playSound(tp.getLocation(), "entity.experience_orb.pickup", 1f, 1.3f);
            }
            return true;
        }
        String sub = a.length > 0 ? a[0].toLowerCase() : "";
        if (n.equals("loadout") || sub.equals("weapons")) weapons(p);
        else if (n.equals("skins") || sub.equals("skins")) skinPick(p);
        else if (sub.equals("accessories")) accessories(p);
        else main(p);
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command c, String l, String[] a) {
        List<String> o = new ArrayList<>();
        String n = c.getName().toLowerCase();
        if (n.equals("shop") && a.length == 1) o.addAll(Tab.of("weapons", "skins", "accessories"));
        if (n.equals("pay")) {
            if (a.length == 1) o.addAll(Tab.players());
            else if (a.length == 2) o.addAll(Tab.of("10", "50", "100", "500"));
        }
        if (n.equals("coins")) {
            if (a.length == 1) o.addAll(Tab.of("give", "take", "set"));
            else if (a.length == 2) o.addAll(Tab.players());
        }
        return Tab.filter(o, a);
    }
}
