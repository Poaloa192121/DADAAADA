package com.hellish;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Color;
import org.bukkit.FluidCollisionMode;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.RecipeChoice;
import org.bukkit.inventory.ShapelessRecipe;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.Team;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public class Hellish extends JavaPlugin implements TabExecutor, Listener {

    // ===== Easy settings =====
    private static final long COOLDOWN_MS = 60_000L;   // 60 second cooldown (each ability has its own)
    private static final double BLAST_DAMAGE = 8.0;    // 4 hearts, true damage
    private static final double BURN_DAMAGE = 6.0;     // 3 hearts, true damage
    private static final int BURN_TICKS = 100;         // 5 seconds of fire
    private static final double RANGE = 30.0;          // how far the fire shoots
    private static final int LIFT_BLOCKS = 5;          // how high /hellfire lifts people
    private static final int HOVER_TICKS = 50;         // how long they hover (2.5s)
    // =========================

    private final Map<UUID, BukkitTask> active = new HashMap<>();
    private final Map<UUID, Double> angles = new HashMap<>();

    private final Map<UUID, Long> blastCooldown = new HashMap<>();
    private final Map<UUID, Long> burnCooldown = new HashMap<>();
    private final Set<UUID> hovering = new HashSet<>();

    private NamespacedKey shardKey;
    private NamespacedKey recipeKey;

    @Override
    public void onEnable() {
        getCommand("hellish").setExecutor(this);
        getCommand("hellish").setTabCompleter(this);
        getCommand("hellfire").setExecutor(this);
        getCommand("hellfire").setTabCompleter(this);
        getServer().getPluginManager().registerEvents(this, this);

        shardKey = new NamespacedKey(this, "hellfire_shard");
        recipeKey = new NamespacedKey(this, "hellfire_shard_recipe");

        // 3 plain echo shards (anywhere in the crafting grid) -> 1 Hellfire Shard
        ShapelessRecipe recipe = new ShapelessRecipe(recipeKey, createHellfireShard());
        RecipeChoice plainShard = new RecipeChoice.ExactChoice(new ItemStack(Material.ECHO_SHARD));
        recipe.addIngredient(plainShard);
        recipe.addIngredient(plainShard);
        recipe.addIngredient(plainShard);
        getServer().addRecipe(recipe);
    }

    @Override
    public void onDisable() {
        for (UUID id : new ArrayList<>(active.keySet())) {
            stopHellish(id, getServer().getPlayer(id));
        }
        for (UUID id : new ArrayList<>(hovering)) {
            Player p = getServer().getPlayer(id);
            if (p != null) p.setGravity(true);
        }
        hovering.clear();
        getServer().removeRecipe(recipeKey);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        Player p = e.getPlayer();
        stopHellish(p.getUniqueId(), p);
        if (hovering.remove(p.getUniqueId())) p.setGravity(true);
    }

    // ---------------------------------------------------------------
    // Commands
    // ---------------------------------------------------------------

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {

        if (cmd.getName().equalsIgnoreCase("hellfire")) {
            return handleHellfire(sender, args);
        }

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

            // The action bar fades after ~3s, so resend it for about 5 seconds.
            new BukkitRunnable() {
                int ticks = 0;

                @Override
                public void run() {
                    if (!target.isOnline() || ticks >= 100) {
                        cancel();
                        return;
                    }
                    target.sendActionBar(bar);
                    ticks += 20;
                }
            }.runTaskTimer(this, 0L, 20L);
            return true;
        }

        // /hellish (toggle particle form)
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

    // ---------------------------------------------------------------
    // /hellish particle form
    // ---------------------------------------------------------------

    private void startHellish(Player player) {
        UUID id = player.getUniqueId();
        player.setInvisible(true); // not a potion effect
        hideNameTag(player);
        angles.put(id, 0.0);

        Particle.DustOptions red = new Particle.DustOptions(Color.fromRGB(200, 0, 0), 1.6f);

        BukkitTask task = getServer().getScheduler().runTaskTimer(this, () -> {
            if (!player.isOnline()) {
                stopHellish(id, player);
                return;
            }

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

            // Dense swirling core so you read as a body of particles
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
        if (player != null) {
            player.setInvisible(false);
            showNameTag(player);
        }
    }

    private static final String TEAM_NAME = "hellish_hidden";

    private void hideNameTag(Player player) {
        Scoreboard board = getServer().getScoreboardManager().getMainScoreboard();
        Team team = board.getTeam(TEAM_NAME);
        if (team == null) team = board.registerNewTeam(TEAM_NAME);
        team.setOption(Team.Option.NAME_TAG_VISIBILITY, Team.OptionStatus.NEVER);
        team.addEntry(player.getName());
    }

    private void showNameTag(Player player) {
        Scoreboard board = getServer().getScoreboardManager().getMainScoreboard();
        Team team = board.getTeam(TEAM_NAME);
        if (team != null) team.removeEntry(player.getName());
    }

    // ---------------------------------------------------------------
    // /hellfire <player>  -> lift 5 blocks, echo shard flies into them
    // ---------------------------------------------------------------

    private boolean handleHellfire(CommandSender sender, String[] args) {
        if (args.length < 1) {
            sender.sendMessage(Component.text("Usage: /hellfire <player>", NamedTextColor.RED));
            return true;
        }
        Player target = getServer().getPlayerExact(args[0]);
        if (target == null) {
            sender.sendMessage(Component.text("That player isn't online.", NamedTextColor.RED));
            return true;
        }
        if (hovering.contains(target.getUniqueId())) {
            sender.sendMessage(Component.text("They're already being lifted.", NamedTextColor.RED));
            return true;
        }
        liftAndGiveShard(target);
        return true;
    }

    private void liftAndGiveShard(Player target) {
        UUID id = target.getUniqueId();
        Location start = target.getLocation();

        // How many blocks up is clear (max LIFT_BLOCKS)
        int height = 0;
        for (int i = 1; i <= LIFT_BLOCKS; i++) {
            Block feet = start.clone().add(0, i, 0).getBlock();
            Block head = start.clone().add(0, i + 1, 0).getBlock();
            if (!feet.isPassable() || !head.isPassable()) break;
            height = i;
        }
        if (height > 0) {
            target.teleport(start.clone().add(0, height, 0));
        }

        hovering.add(id);
        target.setGravity(false);
        target.setVelocity(new Vector(0, 0, 0));

        ItemStack echoShardIcon = new ItemStack(Material.ECHO_SHARD);

        new BukkitRunnable() {
            int tick = 0;

            @Override
            public void run() {
                if (!target.isOnline() || target.isDead()) {
                    hovering.remove(id);
                    target.setGravity(true);
                    cancel();
                    return;
                }
                tick++;
                World w = target.getWorld();
                Location center = target.getLocation().add(0, 1.0, 0);

                // Echo shards spiral inward and "go into" the player
                double radius = 3.0 * (1.0 - (tick / (double) HOVER_TICKS));
                for (int i = 0; i < 6; i++) {
                    double ang = tick * 0.4 + i * (Math.PI / 3);
                    Location p = center.clone().add(Math.cos(ang) * radius, Math.sin(tick * 0.3 + i) * 0.4, Math.sin(ang) * radius);
                    w.spawnParticle(Particle.ITEM, p, 1, 0, 0, 0, 0, echoShardIcon);
                    w.spawnParticle(Particle.END_ROD, p, 1, 0, 0, 0, 0.0);
                }

                if (tick >= HOVER_TICKS) {
                    // Shard goes in: add it to their inventory
                    Map<Integer, ItemStack> leftover = target.getInventory().addItem(new ItemStack(Material.ECHO_SHARD));
                    for (ItemStack extra : leftover.values()) {
                        w.dropItemNaturally(target.getLocation(), extra);
                    }
                    w.spawnParticle(Particle.FLAME, center, 40, 0.4, 0.6, 0.4, 0.05);
                    w.spawnParticle(Particle.END_ROD, center, 30, 0.4, 0.6, 0.4, 0.1);
                    w.playSound(center, Sound.BLOCK_BEACON_ACTIVATE, 1f, 1.5f);

                    hovering.remove(id);
                    target.setGravity(true);
                    cancel();
                }
            }
        }.runTaskTimer(this, 0L, 1L);
    }

    // ---------------------------------------------------------------
    // Hellfire Shard item + abilities
    // ---------------------------------------------------------------

    private ItemStack createHellfireShard() {
        ItemStack item = new ItemStack(Material.ECHO_SHARD);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(Component.text("Hellfire Shard", NamedTextColor.DARK_RED)
                .decoration(TextDecoration.ITALIC, false));
        meta.lore(List.of(
                Component.text("Right-click: Hellfire Blast (4 hearts)", NamedTextColor.RED)
                        .decoration(TextDecoration.ITALIC, false),
                Component.text("Sneak + right-click: Burning Strike (3 hearts + fire)", NamedTextColor.GOLD)
                        .decoration(TextDecoration.ITALIC, false)
        ));
        meta.setEnchantmentGlintOverride(true);
        meta.getPersistentDataContainer().set(shardKey, PersistentDataType.BYTE, (byte) 1);
        item.setItemMeta(meta);
        return item;
    }

    @EventHandler
    public void onInteract(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND) return;
        if (e.getAction() != Action.RIGHT_CLICK_AIR && e.getAction() != Action.RIGHT_CLICK_BLOCK) return;

        ItemStack item = e.getItem();
        if (item == null || !item.hasItemMeta()) return;
        if (!item.getItemMeta().getPersistentDataContainer().has(shardKey, PersistentDataType.BYTE)) return;

        e.setCancelled(true);
        Player p = e.getPlayer();
        fire(p, p.isSneaking());
    }

    private void fire(Player p, boolean burning) {
        UUID id = p.getUniqueId();
        Map<UUID, Long> cooldowns = burning ? burnCooldown : blastCooldown;
        String name = burning ? "Burning Strike" : "Hellfire Blast";

        long now = System.currentTimeMillis();
        Long ready = cooldowns.get(id);
        if (ready != null && now < ready) {
            long secs = (ready - now + 999) / 1000;
            p.sendActionBar(Component.text(name + " ready in " + secs + "s", NamedTextColor.RED));
            return;
        }
        cooldowns.put(id, now + COOLDOWN_MS);

        Location eye = p.getEyeLocation();
        Vector dir = eye.getDirection();
        World w = p.getWorld();

        RayTraceResult result = w.rayTrace(
                eye, dir, RANGE, FluidCollisionMode.NEVER, true, 0.4,
                en -> en instanceof LivingEntity
                        && !en.equals(p)
                        && !(en instanceof Player pl
                        && (pl.getGameMode() == GameMode.SPECTATOR || pl.getGameMode() == GameMode.CREATIVE))
        );

        double dist = RANGE;
        LivingEntity target = null;
        if (result != null) {
            dist = result.getHitPosition().distance(eye.toVector());
            if (result.getHitEntity() instanceof LivingEntity le) target = le;
        }

        // Draw the fire beam
        Particle beam = burning ? Particle.SOUL_FIRE_FLAME : Particle.FLAME;
        for (double d = 1.0; d <= dist; d += 0.4) {
            Location l = eye.clone().add(dir.clone().multiply(d));
            w.spawnParticle(beam, l, 3, 0.05, 0.05, 0.05, 0.01);
        }
        w.playSound(p.getLocation(), Sound.ENTITY_BLAZE_SHOOT, 1f, burning ? 0.7f : 1f);

        if (target != null) {
            trueDamage(target, p, burning ? BURN_DAMAGE : BLAST_DAMAGE);
            if (burning) target.setFireTicks(BURN_TICKS);
            w.spawnParticle(Particle.FLAME, target.getLocation().add(0, 1, 0), 30, 0.3, 0.5, 0.3, 0.05);
        }
    }

    /** Damage that ignores armor and enchantments. Kills (and totem pops) still work. */
    private void trueDamage(LivingEntity target, Player source, double amount) {
        double health = target.getHealth();
        if (health <= amount) {
            target.damage(1000.0, source); // lethal hit, so kills and totems behave normally
        } else {
            target.setHealth(health - amount);
            target.playHurtAnimation(0f);
            target.getWorld().playSound(target.getLocation(), Sound.ENTITY_PLAYER_HURT, 1f, 1f);
        }
    }

    // ---------------------------------------------------------------
    // Tab complete
    // ---------------------------------------------------------------

    @Override
    public List<String> onTabComplete(CommandSender sender, Command cmd, String alias, String[] args) {
        if (cmd.getName().equalsIgnoreCase("hellfire")) {
            return args.length == 1 ? playerNames(args[0]) : List.of();
        }
        if (args.length == 1) {
            return "text".startsWith(args[0].toLowerCase()) ? List.of("text") : List.of();
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("text")) {
            return playerNames(args[1]);
        }
        return List.of();
    }

    private List<String> playerNames(String prefix) {
        List<String> names = new ArrayList<>();
        for (Player p : getServer().getOnlinePlayers()) {
            if (p.getName().toLowerCase().startsWith(prefix.toLowerCase())) names.add(p.getName());
        }
        return names;
    }
}

Block 2 goes into plugin.yml (src/main/resources/plugin.yml). Delete everything in the file, then paste this:

yaml
name: Hellish
version: 1.0.0
main: com.hellish.Hellish
api-version: '1.21'
description: Hellish particle form, Overlord messages, and the Hellfire Shard.
commands:
  hellish:
    description: Toggle hellish particle form, or send an Overlord message.
    usage: /hellish | /hellish text <player> <message>
    permission: hellish.use
  hellfire:
    description: Lift a player 5 blocks and fuse an echo shard into them.
    usage: /hellfire <player>
    permission: hellfire.use
permissions:
  hellish.use:
    description: Allows use of /hellish
    default: op
  hellfire.use:
    description: Allows use of /hellfire
    default: op
