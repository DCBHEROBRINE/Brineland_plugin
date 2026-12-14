package me.brineland;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.*;

/** Small helpers for tab completion. */
final class Tab {
    private Tab() {
    }

    static List<String> players() {
        List<String> l = new ArrayList<>();
        for (Player p : Bukkit.getOnlinePlayers()) l.add(p.getName());
        return l;
    }

    static List<String> filter(Collection<String> opts, String[] a) {
        String last = a.length == 0 ? "" : a[a.length - 1].toLowerCase();
        List<String> r = new ArrayList<>();
        for (String o : opts) if (o.toLowerCase().startsWith(last)) r.add(o);
        return r;
    }

    static List<String> of(String... o) {
        return Arrays.asList(o);
    }
}
