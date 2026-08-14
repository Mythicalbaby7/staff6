package com.isaac.livingtribunalstaff;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.entity.LightningStrike;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.RayTraceResult;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public class StaffOfTheLivingTribunal implements Listener, CommandExecutor {

    private static final int COOLDOWN_SECONDS = 25;
    private static final double RANGE = 150.0;
    private static final double STRIKE_DAMAGE = 8.0; // 4 hearts, true damage (bypasses armor/enchants)
    private static final int MAX_USES = 5;

    private final LivingTribunalStaff plugin;
    private final NamespacedKey itemTagKey;
    private final NamespacedKey usesKey;
    private final Map<UUID, Long> cooldownEndMillis = new HashMap<>();
    private final Set<UUID> activeBossBarTasks = new HashSet<>();
    private final Set<UUID> staffLightningBolts = new HashSet<>();

    public StaffOfTheLivingTribunal(LivingTribunalStaff plugin) {
        this.plugin = plugin;
        this.itemTagKey = new NamespacedKey(plugin, "staff_of_the_living_tribunal");
        this.usesKey = new NamespacedKey(plugin, "staff_uses_remaining");
    }

    public ItemStack createStaff() {
        ItemStack staff = new ItemStack(Material.TRIDENT);
        ItemMeta meta = staff.getItemMeta();

        meta.displayName(
                Component.text("Staff of the Living Tribunal")
                        .color(NamedTextColor.GOLD)
                        .decorate(TextDecoration.BOLD)
                        .decoration(TextDecoration.ITALIC, false)
        );

        meta.getPersistentDataContainer().set(itemTagKey, PersistentDataType.BYTE, (byte) 1);
        meta.getPersistentDataContainer().set(usesKey, PersistentDataType.INTEGER, MAX_USES);
        applyLore(meta, MAX_USES);

        // Custom texture/model - requires the companion resource pack to be active client-side.
        meta.setItemModel(new NamespacedKey("customswordmod", "staff_of_the_living_tribunal"));

        staff.setItemMeta(meta);
        return staff;
    }

    private void applyLore(ItemMeta meta, int usesLeft) {
        meta.lore(java.util.List.of(
                Component.text("Right-click to call down judgement.")
                        .color(NamedTextColor.GRAY)
                        .decoration(TextDecoration.ITALIC, false),
                Component.text("Charges: " + usesLeft + "/" + MAX_USES)
                        .color(NamedTextColor.LIGHT_PURPLE)
                        .decoration(TextDecoration.ITALIC, false)
        ));
    }

    private boolean isStaff(ItemStack item) {
        if (item == null || !item.hasItemMeta()) return false;
        ItemMeta meta = item.getItemMeta();
        Byte tag = meta.getPersistentDataContainer().get(itemTagKey, PersistentDataType.BYTE);
        return tag != null && tag == (byte) 1;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("Only players can use this command.");
            return true;
        }
        var leftover = player.getInventory().addItem(createStaff());
        if (!leftover.isEmpty()) {
            player.getWorld().dropItemNaturally(player.getLocation(), createStaff());
        }
        player.sendMessage(Component.text("You have received the Staff of the Living Tribunal.")
                .color(NamedTextColor.GOLD));
        return true;
    }

    // Block the staff's melee attack entirely (no left-click damage)
    @EventHandler
    public void onEntityDamage(EntityDamageByEntityEvent event) {
        if (!(event.getDamager() instanceof Player player)) return;
        ItemStack inHand = player.getInventory().getItemInMainHand();
        if (isStaff(inHand)) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onInteract(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND) return;

        Player player = event.getPlayer();
        ItemStack inHand = event.getItem();
        if (!isStaff(inHand)) return;

        Action action = event.getAction();

        // Block ALL left-click behavior (attacking, block damage) with the staff
        if (action == Action.LEFT_CLICK_AIR || action == Action.LEFT_CLICK_BLOCK) {
            event.setCancelled(true);
            event.setUseItemInHand(Event.Result.DENY);
            return;
        }

        // Right-click: cancel vanilla trident throw/riptide behavior (including the
        // client-side throw wind-up animation), run our ability instead
        if (action == Action.RIGHT_CLICK_AIR || action == Action.RIGHT_CLICK_BLOCK) {
            event.setCancelled(true);
            event.setUseItemInHand(Event.Result.DENY);
            event.setUseInteractedBlock(Event.Result.DENY);
            player.updateInventory();
            handleRightClick(player);
        }
    }

    private void handleRightClick(Player player) {
        UUID id = player.getUniqueId();
        long now = System.currentTimeMillis();
        Long cooldownEnd = cooldownEndMillis.get(id);

        if (cooldownEnd != null && now < cooldownEnd) {
            long secondsLeft = (cooldownEnd - now + 999) / 1000;
            player.sendActionBar(
                    Component.text("Staff recharging: " + secondsLeft + "s")
                            .color(NamedTextColor.RED)
            );
            return;
        }

        // Fire the lightning strike immediately, then consume a charge
        strikeWhereLooking(player);

        if (consumeCharge(player)) {
            cooldownEndMillis.put(id, now + COOLDOWN_SECONDS * 1000L);
            startCooldownBossBar(player);
        }
    }

    // Decrements the staff's remaining charges; breaks and removes it once exhausted.
    // Returns false if the staff broke (so the caller skips starting a cooldown for a gone item).
    private boolean consumeCharge(Player player) {
        ItemStack heldItem = player.getInventory().getItemInMainHand();
        if (!isStaff(heldItem)) return false;

        ItemMeta heldMeta = heldItem.getItemMeta();
        Integer usesLeft = heldMeta.getPersistentDataContainer().get(usesKey, PersistentDataType.INTEGER);
        if (usesLeft == null) usesLeft = MAX_USES;
        usesLeft -= 1;

        if (usesLeft <= 0) {
            player.getInventory().setItemInMainHand(null);
            player.getWorld().playSound(player.getLocation(), Sound.ENTITY_ITEM_BREAK, 1.0f, 1.0f);
            player.sendMessage(
                    Component.text("The Staff of the Living Tribunal crumbles to dust, its power spent.")
                            .color(NamedTextColor.GRAY)
            );
            return false;
        }

        heldMeta.getPersistentDataContainer().set(usesKey, PersistentDataType.INTEGER, usesLeft);
        applyLore(heldMeta, usesLeft);
        heldItem.setItemMeta(heldMeta);
        player.getInventory().setItemInMainHand(heldItem);
        player.sendActionBar(
                Component.text("Charges remaining: " + usesLeft + "/" + MAX_USES)
                        .color(NamedTextColor.LIGHT_PURPLE)
        );
        return true;
    }

    private void strikeWhereLooking(Player player) {
        World world = player.getWorld();
        RayTraceResult result = world.rayTraceBlocks(
                player.getEyeLocation(),
                player.getEyeLocation().getDirection(),
                RANGE
        );

        Location strikeLocation;
        if (result != null && result.getHitBlock() != null) {
            strikeLocation = result.getHitBlock().getLocation().add(0.5, 1.0, 0.5);
        } else {
            strikeLocation = player.getEyeLocation().add(
                    player.getEyeLocation().getDirection().multiply(RANGE)
            );
        }

        LightningStrike bolt = world.strikeLightning(strikeLocation);
        UUID boltId = bolt.getUniqueId();
        staffLightningBolts.add(boltId);
        Bukkit.getScheduler().runTaskLater(plugin, () -> staffLightningBolts.remove(boltId), 20L);
    }

    // Force our staff's lightning to deal exactly STRIKE_DAMAGE, ignoring armor/enchant reduction
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onLightningDamage(EntityDamageByEntityEvent event) {
        if (!(event.getDamager() instanceof LightningStrike bolt)) return;
        if (!staffLightningBolts.contains(bolt.getUniqueId())) return;

        event.setDamage(EntityDamageEvent.DamageModifier.BASE, STRIKE_DAMAGE);
        for (EntityDamageEvent.DamageModifier modifier : EntityDamageEvent.DamageModifier.values()) {
            if (modifier != EntityDamageEvent.DamageModifier.BASE && event.isApplicable(modifier)) {
                event.setDamage(modifier, 0.0);
            }
        }
    }

    private void startCooldownBossBar(Player player) {
        UUID id = player.getUniqueId();
        if (activeBossBarTasks.contains(id)) return; // don't stack multiple bars
        activeBossBarTasks.add(id);

        BossBar bar = Bukkit.createBossBar(
                "Staff of the Living Tribunal: " + COOLDOWN_SECONDS + "s",
                BarColor.PURPLE,
                BarStyle.SOLID
        );
        bar.addPlayer(player);
        bar.setProgress(1.0);

        new BukkitRunnable() {
            int secondsLeft = COOLDOWN_SECONDS;

            @Override
            public void run() {
                secondsLeft--;
                if (secondsLeft <= 0 || !player.isOnline()) {
                    bar.removePlayer(player);
                    activeBossBarTasks.remove(id);
                    cancel();
                    return;
                }
                bar.setProgress(Math.max(0.0, (double) secondsLeft / COOLDOWN_SECONDS));
                bar.setTitle("Staff of the Living Tribunal: " + secondsLeft + "s");
            }
        }.runTaskTimer(plugin, 20L, 20L);
    }
}
