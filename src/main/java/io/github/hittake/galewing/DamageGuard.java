package io.github.hittake.galewing;

/**
 * Marks the thread as currently applying damage from a flying blade.
 *
 * <p>A blade hit raises {@code EntityDamageByEntityEvent} of its own. Without a flag the attack
 * listener reads that event as a player's melee hit and runs the blade enchantment again — a second
 * swarm summoned from a hit nobody swung. The plugin has no damage engine of its own to guard, so
 * the flag is local: set around {@code strike()}, read at the top of the listener, nothing else.
 *
 * <p>Thread-local because damage is applied on the server thread today, but nothing in the API
 * promises it stays that way; a plain static boolean would let two threads disagree.
 */
final class DamageGuard {

    private static final ThreadLocal<Integer> DEPTH = ThreadLocal.withInitial(() -> 0);

    private DamageGuard() {
    }

    /** True while this thread is inside a damage call made by a blade. */
    static boolean isBladeDamage() {
        return DEPTH.get() > 0;
    }

    /**
     * Runs {@code action} with the blade flag raised.
     *
     * <p>A counter rather than a boolean, and {@code finally} rather than ordering: a nested call —
     * a mob's own plugin dealing damage from inside our call — must not clear the flag while the
     * outer call is still running.
     */
    static void runGuarded(Runnable action) {
        DEPTH.set(DEPTH.get() + 1);
        try {
            action.run();
        } finally {
            DEPTH.set(DEPTH.get() - 1);
        }
    }
}
