package me.kemikgolem;

import net.md_5.bungee.api.ChatMessageType;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.Arrow;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.SpectralArrow;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.projectiles.ProjectileSource;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public final class KemikGolemPlugin extends JavaPlugin implements Listener, CommandExecutor, TabCompleter {

    private static final String PREFIX = "§8[§5KemikGolem§8] §7";
    private final List<GolemBoss> bosses = new ArrayList<>();

    @Override
    public void onEnable() {
        saveDefaultConfig();
        getServer().getPluginManager().registerEvents(this, this);
        PluginCommand cmd = getCommand("kemikgolem");
        if (cmd != null) {
            cmd.setExecutor(this);
            cmd.setTabCompleter(this);
        }
        getLogger().info("KemikGolem v" + getDescription().getVersion() + " yüklendi | Sunucu: "
                + Bukkit.getVersion() + " | Bukkit API: " + Bukkit.getBukkitVersion());
    }

    @Override
    public void onDisable() {
        for (GolemBoss b : new ArrayList<>(bosses)) {
            b.cleanup();
        }
        bosses.clear();
    }

    float skullScale() {
        return (float) getConfig().getDouble("model.skull-scale", 1.0);
    }

    boolean flipFront() {
        return getConfig().getBoolean("model.flip-front", false);
    }

    void unregister(GolemBoss b) {
        bosses.remove(b);
    }

    // ------------------------------------------------------------------ olaylar

    /**
     * Golem yalnızca kristaller üzerinden hasar alır: hitbox'a gelen her hasar iptal edilir,
     * kristal ise yalnızca bir oyuncunun attığı OK ile patlar.
     */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDamage(EntityDamageEvent e) {
        Entity ent = e.getEntity();
        for (GolemBoss b : new ArrayList<>(bosses)) {
            if (b.isHitbox(ent)) {
                e.setCancelled(true);
                if (e instanceof EntityDamageByEntityEvent) {
                    Entity damager = ((EntityDamageByEntityEvent) e).getDamager();
                    Player p = playerOf(damager);
                    if (p != null) {
                        actionBar(p, "§cGolem'e doğrudan hasar verilmez! §7Kristalleri okla patlat.");
                    }
                    if (damager instanceof Projectile) {
                        damager.remove();
                    }
                }
                return;
            }
            if (b.isCrystal(ent)) {
                e.setCancelled(true);
                if (e instanceof EntityDamageByEntityEvent) {
                    Entity damager = ((EntityDamageByEntityEvent) e).getDamager();
                    if (damager instanceof Arrow || damager instanceof SpectralArrow) {
                        Player shooter = playerOf(damager);
                        if (shooter != null) {
                            ((AbstractArrow) damager).remove();
                            b.crystalShot(ent, shooter);
                        }
                    } else {
                        Player p = playerOf(damager);
                        if (p != null) {
                            actionBar(p, "§dKristal yalnızca §fOK §dile patlatılabilir!");
                        }
                    }
                }
                return;
            }
        }
    }

    private Player playerOf(Entity damager) {
        if (damager instanceof Player) {
            return (Player) damager;
        }
        if (damager instanceof Projectile) {
            ProjectileSource src = ((Projectile) damager).getShooter();
            if (src instanceof Player) {
                return (Player) src;
            }
        }
        return null;
    }

    private void actionBar(Player p, String msg) {
        p.spigot().sendMessage(ChatMessageType.ACTION_BAR, new TextComponent(msg));
    }

    // ------------------------------------------------------------------ komutlar

    @Override
    public boolean onCommand(CommandSender s, Command c, String label, String[] a) {
        if (!s.hasPermission("kemikgolem.admin")) {
            s.sendMessage(PREFIX + "§cYetkin yok.");
            return true;
        }
        if (a.length == 0) {
            s.sendMessage(PREFIX + "Komutlar: §f/kemikgolem spawn §7| §fremove §7| §finfo §7| §fkristal §7| §fkombo <0-4> §7| §fcan <sayı>");
            return true;
        }
        switch (a[0].toLowerCase()) {
            case "spawn": {
                if (!(s instanceof Player)) {
                    s.sendMessage(PREFIX + "§cBu komutu oyun içinden kullan.");
                    return true;
                }
                Player p = (Player) s;
                Vector dir = p.getLocation().getDirection().setY(0);
                if (dir.lengthSquared() < 0.01) {
                    dir = new Vector(0, 0, 1);
                }
                Location base = p.getLocation().add(dir.normalize().multiply(16));
                GolemBoss b = new GolemBoss(this, base);
                bosses.add(b);
                b.start();
                s.sendMessage(PREFIX + "Kemik Golemi çağrılıyor... §8(~10 sn sürer)");
                return true;
            }
            case "remove": {
                int n = bosses.size();
                for (GolemBoss b : new ArrayList<>(bosses)) {
                    b.cleanup();
                }
                bosses.clear();
                s.sendMessage(PREFIX + n + " boss kaldırıldı.");
                return true;
            }
            case "info": {
                s.sendMessage(PREFIX + "Eklenti: §fKemikGolem v" + getDescription().getVersion());
                s.sendMessage(PREFIX + "Sunucu: §f" + Bukkit.getVersion());
                s.sendMessage(PREFIX + "Bukkit API: §f" + Bukkit.getBukkitVersion());
                s.sendMessage(PREFIX + "Aktif boss: §f" + bosses.size());
                for (GolemBoss b : bosses) {
                    s.sendMessage(PREFIX + "§8- §f" + b.describe());
                }
                return true;
            }
            case "kristal": {
                for (GolemBoss b : bosses) {
                    b.forceWave();
                }
                s.sendMessage(PREFIX + "Kristal dalgası tetiklendi (boss aktifse).");
                return true;
            }
            case "kombo": {
                if (a.length < 2) {
                    s.sendMessage(PREFIX + "Kullanım: /kemikgolem kombo <0-4>");
                    return true;
                }
                try {
                    int n = Integer.parseInt(a[1]);
                    boolean ok = false;
                    for (GolemBoss b : bosses) {
                        ok |= b.forceCombo(n);
                    }
                    s.sendMessage(PREFIX + (ok ? "Kombo başlatıldı." : "Kombo başlatılamadı (boss aktif ve boşta olmalı)."));
                } catch (NumberFormatException ex) {
                    s.sendMessage(PREFIX + "§cGeçersiz sayı.");
                }
                return true;
            }
            case "can": {
                if (a.length < 2) {
                    s.sendMessage(PREFIX + "Kullanım: /kemikgolem can <sayı>");
                    return true;
                }
                try {
                    double v = Double.parseDouble(a[1]);
                    for (GolemBoss b : bosses) {
                        b.setHealth(v);
                    }
                    s.sendMessage(PREFIX + "Can ayarlandı.");
                } catch (NumberFormatException ex) {
                    s.sendMessage(PREFIX + "§cGeçersiz sayı.");
                }
                return true;
            }
            default:
                s.sendMessage(PREFIX + "§cBilinmeyen alt komut.");
                return true;
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command c, String alias, String[] a) {
        if (a.length == 1) {
            List<String> out = new ArrayList<>();
            for (String opt : Arrays.asList("spawn", "remove", "info", "kristal", "kombo", "can")) {
                if (opt.startsWith(a[0].toLowerCase())) {
                    out.add(opt);
                }
            }
            return out;
        }
        return new ArrayList<>();
    }
}
