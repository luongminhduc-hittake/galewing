package io.github.hittake.galewing;

import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;

/**
 * Wires events into {@link Blade}: the attack trigger plus the five lifecycle hooks.
 *
 * <p>The attack trigger is separate from the lifecycle hooks because it is the only one that decides
 * whether a swarm starts, and because it is the piece most likely to be got wrong — its conditions
 * are copied from {@code CombatListener} of the engine this enchantment used to live in, where the
 * trigger was a filtered, shared listener. Getting one condition wrong changes behaviour silently:
 * a sweep attack that never fires, or PvP that does.
 */
public final class BladeListener implements Listener {

    private final Blade blade;

    public BladeListener(Blade blade) {
        this.blade = blade;
    }

    /**
     * The attack trigger.
     *
     * <p>{@code HIGHEST} and {@code ignoreCancelled = true}: a hit cancelled by a protection plugin
     * must run no enchantment at all — least of all one that takes the sword out of the player's
     * hand. This matches the engine's own listener priority.
     *
     * <p>Listens for {@link EntityDamageByEntityEvent} rather than {@link EntityDamageEvent} because
     * only the former carries the damager, and the trigger needs to know who hit whom.
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent event) {
        // Damage this plugin deals is not a player hit. Reading it as one would run the trigger again
        // and summon a second swarm from a hit nobody swung.
        if (DamageGuard.isBladeDamage()) {
            return;
        }
        Entity attacked = event.getEntity();
        Entity attacker = event.getDamager();
        if (!shouldFireAttack(isMelee(event), attacker, attacked)) {
            return;
        }
        blade.start((Player) attacker, attacked);
    }

    /**
     * The four conditions of a melee hit from a player, copied from {@code shouldFireAttack}.
     *
     * <p>Each one earns its place:
     * <ol>
     *   <li><b>the cause is a melee attack</b> — {@code ENTITY_ATTACK} or {@code ENTITY_SWEEP_ATTACK}.
     *       A bow hit or a projectile belongs to a different trigger, and without this the blade
     *       would fire on every arrow;</li>
     *   <li><b>the hit was not cancelled</b> — enforced by {@code ignoreCancelled = true} on the
     *       handler above, which is the same thing the engine's annotation did;</li>
     *   <li><b>the damager is a player</b> — a mob hitting a mob is not an activation;</li>
     *   <li><b>the player is not the victim</b> — a swept attack can legitimately come back at the
     *       attacker, and their own enchantment must not fire on themselves.</li>
     * </ol>
     *
     * <p>The victim-side conditions (a {@code LivingEntity}, not an {@code ArmorStand}, not a
     * {@code Player}) live in {@link Blade#start}, not here, so they are enforced on every entry
     * point and not only on this one.
     *
     * <p>Pure and static so every case is checkable without a server.
     */
    static boolean shouldFireAttack(boolean melee, Entity attacker, Entity victim) {
        if (!melee) {
            return false;
        }
        return attacker instanceof Player hitter && !hitter.equals(victim);
    }

    /** {@code ENTITY_ATTACK} or {@code ENTITY_SWEEP_ATTACK}, exactly as the engine defined melee. */
    static boolean isMelee(EntityDamageEvent event) {
        return event.getCause() == EntityDamageEvent.DamageCause.ENTITY_ATTACK
                || event.getCause() == EntityDamageEvent.DamageCause.ENTITY_SWEEP_ATTACK;
    }

    /**
     * {@code LOWEST} + {@code ignoreCancelled = false}: must run before region-protection plugins,
     * and the bullet must be cleaned up even when another plugin cancels the event, or it hangs.
     */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onProjectileHit(ProjectileHitEvent event) {
        blade.onProjectileHit(event);
    }

    /** No sword is returned here: {@code PlayerQuitEvent} runs right as the server saves player data. */
    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        blade.onQuit(event.getPlayer());
    }

    /** Nor here: vanilla is about to drop the whole inventory at the death location. */
    @EventHandler
    public void onDeath(PlayerDeathEvent event) {
        blade.onDeath(event.getEntity());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        blade.returnStoredSword(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRespawn(PlayerRespawnEvent event) {
        blade.returnStoredSword(event.getPlayer());
    }
}
