package com.hellish;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.*;

public class Hellish extends JavaPlugin implements TabExecutor, Listener {

    private final Map<UUID, BukkitTask> active = new HashMap<>();
    private final Map<UUID, Double> angles = new HashMap<>();

    @Override
    public void onEnable() {
        getCommand("hellish").setExecutor(this);
        getCommand("hellish").setTabCompleter(this);
        getServer().getPluginManager().registerEvents(this, this);
    }

    @Override
    public void onDisable() {
        for (UUID id : new ArrayList<>(active.keySet())) {
            Player p = getServer().getPlayer(id);
            stopHellish(id, p);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        stopHellish(e.getPlayer().getUniqueId(), e.getPlayer());
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        // /hellish text <player> <message...>
        if (args.length >= 1 && args[0].equalsIgnoreCase("text")) {
            if (args.length < 3) {
                sender.sendMessage(Component.text("Usage: /hellish text <player> <message>", NamedTextColor.RED));
                return true;
            }
            Player target = getServer().getPlayerExact(args[1]);
            if (target == null) {
                sender.sendMessage(Component.text("That player isn't online.", NamedTextColor.RED));
                return true;
            }
            String msg = String.join(" ", Arrays.copyOfRange(args, 2, args.length));
            Component bar = Component.text(" Overlord " + msg + " ", NamedTextColor.RED);

            // Action bar only lasts ~3s, so resend it for about 5 seconds.
            new org.bukkit.scheduler.BukkitRunnable() {
                int ticks = 0;
                @Override
                public void run() {
                    if (!target.isOnline() || ticks >= 100) { cancel(); return; }
                    target.sendActionBar(bar);
                    ticks += 20;
                }
            }.runTaskTimer(this, 0L, 20L);
            return true;
        }

        // /hellish  (toggle particle form)
        if (!(sender instanceof Player player)) {
            sender.sendMessage("Only players can use /hellish.");
            return true;
        }

        UUID id = player.getUniqueId();
        if (active.containsKey(id)) {
            stopHellish(id, player);
            player.sendMessage(Component.text("You return to your mortal form.", NamedTextColor.GRAY));
        } else {
            startHellish(player);
            player.sendMessage(Component.text("You are Hellish.", NamedTextColor.DARK_RED));
        }
        return true;
    }

    private void startHellish(Player player) {
        UUID id = player.getUniqueId();
        player.setInvisible(true); // not a potion effect
        angles.put(id, 0.0);

        Particle.DustOptions red = new Particle.DustOptions(Color.fromRGB(200, 0, 0), 1.6f);

        BukkitTask task = getServer().getScheduler().runTaskTimer(this, () -> {
            if (!player.isOnline()) { stopHellish(id, player); return; }

            double a = angles.getOrDefault(id, 0.0) + 0.35;
            angles.put(id, a);

            Location base = player.getLocation();

            // Two spinning helixes (opposite directions) wrapped around the body
            for (int i = 0; i < 12; i++) {
                double t = a + i * (Math.PI * 2 / 12);
                double y = (i / 12.0) * 1.9;
                double r = 0.7 - Math.abs(y - 0.95) * 0.2;

                Location l1 = base.clone().add(Math.cos(t) * r, y, Math.sin(t) * r);
                Location l2 = base.clone().add(Math.cos(-t) * r, 1.9 - y, Math.sin(-t) * r);

                player.getWorld().spawnParticle(Particle.DUST, l1, 1, 0, 0, 0, 0, red);
                player.getWorld().spawnParticle(Particle.FLAME, l2, 1, 0, 0, 0, 0.0);
            }

            // Dense swirling core so you read as a "body" of particles
            for (int i = 0; i < 6; i++) {
                double t = -a * 2 + i * (Math.PI / 3);
                Location core = base.clone().add(Math.cos(t) * 0.25, 0.3 + (i * 0.28), Math.sin(t) * 0.25);
                player.getWorld().spawnParticle(Particle.SOUL_FIRE_FLAME, core, 1, 0, 0, 0, 0.0);
            }
        }, 0L, 1L);

        active.put(id, task);
    }

    private void stopHellish(UUID id, Player player) {
        BukkitTask task = active.remove(id);
        if (task != null) task.cancel();
        angles.remove(id);
        if (player != null) player.setInvisible(false);
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command cmd, String alias, String[] args) {
        if (args.length == 1) {
            return "text".startsWith(args[0].toLowerCase()) ? List.of("text") : List.of();
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("text")) {
            List<String> names = new ArrayList<>();
            for (Player p : getServer().getOnlinePlayers()) {
                if (p.getName().toLowerCase().startsWith(args[1].toLowerCase())) names.add(p.getName());
            }
            return names;
        }
        return List.of();
    }
}
