package io.github.hittake.galewing;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The blade flag that stops a summon from summoning another.
 *
 * <p>Two properties matter. It must be clear outside a guarded call, so an ordinary player hit still
 * works. And it must survive nesting, so a damage call that leads to another damage call does not
 * lower the flag early and let the inner event through as an ordinary hit.
 */
class DamageGuardTest {

    @Test
    void flagIsClearByDefault() {
        assertFalse(DamageGuard.isBladeDamage());
    }

    @Test
    void flagIsRaisedForTheDurationOfTheCall() {
        DamageGuard.runGuarded(() -> assertTrue(DamageGuard.isBladeDamage()));
    }

    @Test
    void flagIsClearedAfterwards() {
        DamageGuard.runGuarded(() -> {
        });
        assertFalse(DamageGuard.isBladeDamage());
    }

    @Test
    void flagIsClearedEvenWhenTheCallThrows() {
        try {
            DamageGuard.runGuarded(() -> {
                throw new IllegalStateException("damage call failed");
            });
        } catch (IllegalStateException expected) {
            // The nested call must not leave the flag raised for every later hit on this thread.
        }
        assertFalse(DamageGuard.isBladeDamage(), "a throwing damage call must not strand the flag");
    }

    @Test
    void nestedCallsDoNotClearTheOuterFlag() {
        DamageGuard.runGuarded(() -> {
            DamageGuard.runGuarded(() -> {
            });
            // One level out, the outer call is still in progress.
            assertTrue(DamageGuard.isBladeDamage(), "the inner call must not clear the outer flag");
        });
        assertFalse(DamageGuard.isBladeDamage());
    }

    @Test
    void flagIsPerThread() throws Exception {
        DamageGuard.runGuarded(() -> {
            boolean raised = false;
            try {
                raised = !java.util.concurrent.CompletableFuture
                        .supplyAsync(DamageGuard::isBladeDamage).get();
            } catch (Exception ex) {
                throw new AssertionError(ex);
            }
            assertTrue(raised, "another thread must not see this thread's blade flag");
        });
    }
}
