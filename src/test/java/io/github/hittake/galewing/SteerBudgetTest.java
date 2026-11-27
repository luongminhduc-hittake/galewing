package io.github.hittake.galewing;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Location;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The raycast ceiling in {@link Blade#steer}, counted by running the real method.
 *
 * <p>Hand-counting this is what got it wrong once (a previous version claimed 8 because it forgot the
 * straight-line check). The test therefore counts calls through the {@code RaycastSink} seam instead
 * of trusting a comment or a model.
 */
class SteerBudgetTest {

    private static GalewingConfig config(int pathRecomputeTicks) {
        return new GalewingConfig("en", "Galewing",
                new GalewingConfig.Combat(30, 600, 5, 0.5, 1.0),
                new GalewingConfig.Targeting(16, 20, 10),
                new GalewingConfig.Flight(1.6, pathRecomputeTicks, 20),
                new GalewingConfig.Trail(0.35, 1.0, 92, 0.03),
                new GalewingConfig.Effects("END_ROD", "SWEEP_ATTACK", "ENTITY_DROWNED_SHOOT",
                        List.of("BLOCK_BEACON_DEACTIVATE")));
    }

    /** Builds a Blade with a scripted raycast sink and no server lookups wired. */
    private static Blade blade(AtomicInteger calls, boolean alwaysBlocked) {
        return new Blade(Stubs.plugin("galewing"), config(5), null,
                id -> null, id -> null,
                (from, dir, dist) -> {
                    calls.incrementAndGet();
                    return alwaysBlocked;
                });
    }

    private static Blade.Swarm swarm() {
        return new Blade.Swarm(UUID.randomUUID(), 1.0, 30, 600);
    }

    @Test
    void cacheHitCostsOneRaycast() {
        AtomicInteger calls = new AtomicInteger();
        Blade blade = blade(calls, false);
        Blade.Swarm s = swarm();
        s.pathDir = new Vector(1, 0, 0);
        Location from = new Location(Stubs.world(), 0, 64, 0);

        // Sink says "not blocked": the cached direction is checked once and the blade keeps flying.
        boolean broken = blade.steer(v -> { }, from, new Vector(1, 0, 0), s, config(5));

        assertFalse(broken);
        assertEquals(1, calls.get(), "a cached, open direction costs exactly one raycast");
    }

    @Test
    void blockedCacheWithOpenStraightCostsTwo() {
        AtomicInteger calls = new AtomicInteger();
        // Block the cached direction, allow the straight one: the sink cannot tell them apart by
        // position, so count instead by making the first call blocked and the rest open.
        Blade blade = new Blade(Stubs.plugin("galewing"), config(5), null, id -> null, id -> null,
                (from, dir, dist) -> calls.incrementAndGet() == 1);
        Blade.Swarm s = swarm();
        s.pathDir = new Vector(0, 0, 1);
        Location from = new Location(Stubs.world(), 0, 64, 0);

        boolean broken = blade.steer(v -> { }, from, new Vector(1, 0, 0), s, config(5));

        assertFalse(broken);
        assertEquals(2, calls.get(), "cache check + straight line");
    }

    @Test
    void fullSweepIsTheCeiling() {
        AtomicInteger calls = new AtomicInteger();
        Blade blade = blade(calls, true);
        Blade.Swarm s = swarm();
        s.pathDir = new Vector(0, 0, 1);
        Location from = new Location(Stubs.world(), 0, 64, 0);

        // Everything blocked and a sweep is due: cache + straight + seven candidates.
        boolean broken = blade.steer(v -> { }, from, new Vector(1, 0, 0), s, config(5));

        assertTrue(broken, "no direction works, so the path counts as broken");
        assertEquals(9, calls.get(), "hard ceiling: 1 cache + 1 straight + 7 candidates");
    }

    @Test
    void tooEarlyToSweepCostsThree() {
        AtomicInteger calls = new AtomicInteger();
        Blade blade = blade(calls, true);
        Blade.Swarm s = swarm();
        s.pathDir = new Vector(0, 0, 1);
        // Push the next sweep far into the future so branch 3 runs: its cache re-check is the third
        // call, and the seven-direction sweep does not run at all.
        s.pathRecomputeAt = 100;
        Location from = new Location(Stubs.world(), 0, 64, 0);

        boolean broken = blade.steer(v -> { }, from, new Vector(1, 0, 0), s, config(5));

        assertTrue(broken);
        assertEquals(3, calls.get(), "cache + straight + repeated cache check, no sweep");
    }

    @Test
    void successfulSweepStillCostsAtMostNine() {
        AtomicInteger calls = new AtomicInteger();
        // Only the fifth checked direction is open: the loop still tests all seven, which is the
        // point — the ceiling is the whole sweep, not the first success.
        Blade blade = new Blade(Stubs.plugin("galewing"), config(5), null, id -> null, id -> null,
                (from, dir, dist) -> calls.incrementAndGet() != 5);
        Blade.Swarm s = swarm();
        s.pathDir = new Vector(0, 0, 1);
        Location from = new Location(Stubs.world(), 0, 64, 0);

        boolean broken = blade.steer(v -> { }, from, new Vector(1, 0, 0), s, config(5));

        assertFalse(broken, "one candidate worked");
        assertEquals(9, calls.get());
    }

    @Test
    void sweepRespectsTheConfiguredPeriod() {
        AtomicInteger calls = new AtomicInteger();
        Blade blade = blade(calls, true);
        Blade.Swarm s = swarm();
        s.pathDir = new Vector(0, 0, 1);
        Location from = new Location(Stubs.world(), 0, 64, 0);

        blade.steer(v -> { }, from, new Vector(1, 0, 0), s, config(50));

        // A sweep happened, so the deadline moved by the configured period rather than a constant.
        assertEquals(50, s.pathRecomputeAt - 0, "period comes from config");
        assertEquals(9, calls.get());
    }
}
