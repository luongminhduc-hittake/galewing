package io.github.hittake.galewing;

import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Particle counts for a drawn segment: the numbers the trail renders with.
 *
 * <p>All three cases are the ones a wrong formula breaks visibly — a segment that should be skipped is
 * drawn, a long jump becomes a particle storm, or the divisor becomes zero.
 */
class TrailMathTest {

    /** The shipped defaults: spacing 0.35, jump-min 1.0, cap 92. */
    private static int points(double distance) {
        return Blade.jumpPointCount(distance, 1.0, 0.35, 92);
    }

    @Test
    void shortSegmentIsNotDrawn() {
        assertEquals(0, points(0.5), "below jump-min: no particles");
        assertEquals(0, points(0.0), "zero-length segment: no particles, and no division by zero");
        assertEquals(0, points(0.99));
    }

    @Test
    void segmentAtTheThresholdIsDrawn() {
        // 1.0 / 0.35 = 2.857 → 3 points.
        assertEquals(3, points(1.0), "distance equal to jump-min is drawn");
    }

    @Test
    void longestRealSegmentHitsTheCap() {
        // Two targets both inside a 16-block radius are at most 32 blocks apart:
        // ceil(32 / 0.35) = 92, which is exactly the cap.
        assertEquals(92, points(32.0));
    }

    @Test
    void absurdDistanceIsCapped() {
        assertEquals(92, points(10_000.0), "a wild coordinate cannot become thousands of particles");
    }

    @Test
    void normalSegmentScalesWithDistance() {
        // ceil(4 / 0.35) = 12.
        assertEquals(12, points(4.0));
    }

    @Test
    void capIsHonouredWhenConfiguredLower() {
        assertEquals(5, Blade.jumpPointCount(100.0, 1.0, 0.35, 5));
    }

    @Test
    void zeroMinimumDrawsEvenTinySegments() {
        assertEquals(1, Blade.jumpPointCount(0.0, 0.0, 0.35, 92),
                "with jump-min 0 a zero-length segment still yields one point, never zero");
    }

    // ------------------------------------------------------------------ geometry used by steering

    @Test
    void detourCandidatesAreSevenNormalisedDirections() {
        Vector[] candidates = Blade.detourCandidates(new Vector(1, 0, 0));
        assertEquals(7, candidates.length);
        for (Vector v : candidates) {
            assertEquals(1.0, v.length(), 1e-9, "every candidate is a unit vector");
        }
    }

    @Test
    void verticalDirectionLeavesUnusedDiagonalSlotsEmpty() {
        // A purely vertical heading has no horizontal frame, so only up and down remain and the
        // array's tail is null rather than a duplicated direction.
        Vector[] candidates = Blade.detourCandidates(new Vector(0, 1, 0));
        int nonNull = 0;
        for (Vector v : candidates) {
            if (v != null) {
                nonNull++;
            }
        }
        assertEquals(2, nonNull, "up and down only");
        assertEquals(new Vector(0, 1, 0), candidates[0], "the first candidate is straight up");
        assertEquals(new Vector(0, -1, 0), candidates[1]);
    }

    @Test
    void rotateYKeepsUnitLengthAndStaysHorizontal() {
        Vector rotated = Blade.rotateY(new Vector(1, 0, 0), Math.toRadians(90));
        assertEquals(1.0, rotated.length(), 1e-9);
        assertEquals(0.0, rotated.getY(), 1e-9);
        assertEquals(1.0, rotated.getZ(), 1e-9);
    }

    @Test
    void spinWrapsInsideOneTurn() {
        assertEquals(45f, Blade.spinNext(0f));
        assertEquals(0f, Blade.spinNext(315f));
        assertEquals(45f, Blade.spinNext(360f), "a full turn wraps to zero before adding");
        assertEquals(90f, Blade.spinNext(405f), "an out-of-range input still lands inside [0,360)");
    }

    @Test
    void rotationPointerAdvancesAndWraps() {
        assertEquals(1, Blade.advancePointer(0, 3));
        assertEquals(0, Blade.advancePointer(2, 3));
        assertEquals(0, Blade.advancePointer(0, 0), "empty list must not divide by zero");
        assertEquals(0, Blade.pointerAfterFailedPath(0, 1), "a sole target is retried, not skipped");
        assertEquals(1, Blade.pointerAfterFailedPath(0, 2));
    }

    @Test
    void strokeRhythmGatesAreTheSameComparison() {
        assertEquals(true, Blade.dueForStrike(10, 10));
        assertEquals(false, Blade.dueForStrike(9, 10));
        assertEquals(Blade.dueForStrike(9, 10), Blade.maySpawnBullet(9, 10),
                "the spawn gate and the damage gate must never drift apart");
    }

    @Test
    void lifetimeIncludesTheWindupAndTheFinalTick() {
        // The counter increments before comparing, so end() runs on windup + lifetime + 1.
        Blade.Swarm swarm = new Blade.Swarm(java.util.UUID.randomUUID(), 1.0, 30, 600);
        assertEquals(631, Blade.lifetimeTicks(swarm));
        swarm.age = 630;
        assertEquals(false, Blade.lifetimeOver(swarm));
        swarm.age = 631;
        assertEquals(true, Blade.lifetimeOver(swarm));
    }

    @Test
    void retryThrottleOnlyWaitsForATargetThatAlreadyFailed() {
        assertEquals(false, Blade.retryThrottled(null, 100), "never failed: no wait");
        assertEquals(true, Blade.retryThrottled(110, 100), "still inside its window");
        assertEquals(false, Blade.retryThrottled(100, 100), "deadline reached: retry");
    }

    @Test
    void spawnBoxGrowsTheHitboxOnEverySide() {
        var box = org.bukkit.util.BoundingBox.of(
                new org.bukkit.util.Vector(0, 0, 0), new org.bukkit.util.Vector(1, 2, 1));
        var grown = Blade.spawnBox(box);
        assertEquals(-Blade.ARROW_CLEARANCE, grown.getMinX(), 1e-9);
        assertEquals(1 + Blade.ARROW_CLEARANCE, grown.getMaxX(), 1e-9);
    }

    @Test
    void outsideHitboxPushesToTheEdgeTowardsThePlayer() {
        var box = org.bukkit.util.BoundingBox.of(
                new org.bukkit.util.Vector(-0.5, 0, -0.5), new org.bukkit.util.Vector(0.5, 2, 0.5));
        org.bukkit.Location inside = new org.bukkit.Location(null, 0, 1, 0);
        org.bukkit.Location player = new org.bukkit.Location(null, 5, 1, 0);
        var result = Blade.outsideHitbox(box, inside, player);
        assertEquals(true, result.getX() >= 0.5 - 1e-6, "pushed out on the +X side: " + result);
    }
}
