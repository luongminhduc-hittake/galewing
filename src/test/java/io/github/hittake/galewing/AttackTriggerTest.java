package io.github.hittake.galewing;

import java.lang.reflect.Proxy;
import java.util.UUID;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The four attack-trigger conditions, one test per condition plus the combinations that only fail
 * when two of them interact.
 *
 * <p>These are copied from the engine's shared {@code CombatListener}, where a wrong condition was
 * invisible: a sweep attack that never fires, or a hit on oneself that does. Neither shows up as an
 * exception, which is exactly why each condition is asserted alone.
 */
class AttackTriggerTest {

    /** A player stub. Only {@code equals} matters to the gate. */
    private static Player player(UUID id) {
        return (Player) Proxy.newProxyInstance(Player.class.getClassLoader(),
                new Class[]{Player.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "toString" -> "Player[" + id + "]";
                    case "hashCode" -> id.hashCode();
                    case "equals" -> args != null && args[0] instanceof Player other
                            && ((Player) args[0]).getUniqueId().equals(id);
                    default -> null;
                });
    }

    private static Entity mob() {
        return (Entity) Proxy.newProxyInstance(Entity.class.getClassLoader(),
                new Class[]{Entity.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> UUID.fromString("00000000-0000-0000-0000-0000000000aa");
                    case "toString" -> "Zombie";
                    case "hashCode" -> 1;
                    default -> null;
                });
    }

    @Test
    void playerMeleeHitFires() {
        assertTrue(BladeListener.shouldFireAttack(true, player(UUID.randomUUID()), mob()));
    }

    @Test
    void nonMeleeDoesNotFire() {
        // A bow shot reaches the listener through a different trigger; without this the blade would
        // fire on every arrow.
        assertFalse(BladeListener.shouldFireAttack(false, player(UUID.randomUUID()), mob()));
    }

    @Test
    void nonPlayerDamagerDoesNotFire() {
        assertFalse(BladeListener.shouldFireAttack(true, mob(), mob()));
    }

    @Test
    void noDamagerDoesNotFire() {
        assertFalse(BladeListener.shouldFireAttack(true, null, mob()));
    }

    @Test
    void hittingYourselfDoesNotFire() {
        // A swept attack can come back at the attacker; their own enchantment must not fire.
        UUID id = UUID.randomUUID();
        Player self = player(id);
        assertFalse(BladeListener.shouldFireAttack(true, self, self));
    }

    @Test
    void hittingAnotherPlayerDoesFireTheTrigger() {
        // The trigger itself allows PvP; the victim filter in Blade.start is what refuses it. The
        // split matters: the trigger decides "was this a player's melee hit", the start decides
        // "is this a valid victim", and only one of them rejects a player victim.
        Player attacker = player(UUID.randomUUID());
        Player victim = player(UUID.randomUUID());
        assertTrue(BladeListener.shouldFireAttack(true, attacker, victim));
    }

    @Test
    void nullVictimWithPlayerAttackerFires() {
        // EntityDamageByEntityEvent always has a victim, but the gate must not assume it.
        assertTrue(BladeListener.shouldFireAttack(true, player(UUID.randomUUID()), null));
    }
}
