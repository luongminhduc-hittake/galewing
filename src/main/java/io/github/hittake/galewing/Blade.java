package io.github.hittake.galewing;

import io.papermc.paper.math.Rotations;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Enemy;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.ShulkerBullet;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.EquipmentSlotGroup;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

/**
 * The blade: a sword enchantment that leaves the player's hand and hunts.
 *
 * <p><b>Mechanic.</b> The flying body is an invisible {@link ShulkerBullet}; the visible part is an
 * invisible {@link ArmorStand} holding the player's own sword. One activation: hover for
 * {@code combat.windup-ticks} beside the player, then fly at the nearest target within
 * {@code targeting.radius}, setting velocity straight at the target's centre every tick with
 * magnitude {@code flight.speed}. When the line is blocked, {@link #steer} keeps a cached detour
 * direction (a full sweep of seven directions at most once every
 * {@code flight.path-recompute-ticks}) until the target is hit, the swarm expires, or the blade
 * runs out of candidates.
 *
 * <p><b>The sword leaves the hand.</b> That is core behaviour, not decoration: the stand carries
 * <i>the player's actual sword</i>, and the original is stored in the player's persistent data so
 * that a crash, a logout or a death cannot destroy it. It is handed back when the swarm ends, on
 * login, and on respawn.
 *
 * <p><b>Damage.</b> The sword's real attack damage (the configured player base plus the item's
 * {@code ATTACK_DAMAGE} {@code ADD_NUMBER} modifier) plus Sharpness
 * {@code 1.0 + 0.5 * (level - 1)}, multiplied once by {@code combat.damage-scale} inside
 * {@link #computeDamage}. The result is fixed when the swarm starts, so swapping the sword or
 * reloading the config cannot change the damage of a blade already in the air.
 *
 * <p><b>Recursion.</b> A blade hit raises {@code EntityDamageByEntityEvent} of its own. Without a
 * guard the attack listener would read it as a player hit and summon a second swarm. Every damage
 * call from here is wrapped in {@link DamageGuard}, and the listener returns immediately while that
 * guard is raised.
 */
public final class Blade {

    /** Phase of one swarm. */
    enum Phase { WINDUP, HUNT, IDLE }

    /** State of one swarm. */
    static final class Swarm {
        final UUID user;
        /** Fixed at activation; a reload never touches a swarm already in the air. */
        final double damage;
        /** Also fixed at activation, so reload cannot stretch or cut a running swarm. */
        final int windupTicks;
        final int lifetimeTicks;
        Phase phase = Phase.WINDUP;
        UUID standId;
        /** Entity id of the {@link ShulkerBullet} acting as the flying body. */
        UUID bulletId;
        /** Locked target: kept until it dies, despawns, or leaves the radius. */
        UUID targetId;
        int age;
        /** Earliest tick allowed to call {@code damage(...)} — the hit rhythm, not an activation cooldown. */
        int nextStrikeAt = Integer.MIN_VALUE;
        /** Rotation about the vertical axis while flying, degrees, plus {@link #SPIN_DEGREES_PER_TICK} per tick. */
        float spinYaw;
        /** Consecutive block hits while chasing the target. */
        int wallHits;
        /** Times the bullet passed through an entity that was not the target (no damage, counted only). */
        int phasedHits;
        /** Bullet position on the previous tick, to detect a stationary bullet. */
        Location lastBulletPos;
        /**
         * Trail position on the previous tick; {@code null} means there is no segment to join.
         *
         * <p>Reset wherever the bullet disappears or jumps (spawn/remove/hold/idle). Otherwise the
         * first emission after a respawn joins the old point to the new one and draws a line of
         * particles across space.
         */
        Location lastTrail;
        int stalledTicks;
        /** Targets in rotation order, sorted by distance to the player when scanned. */
        final List<UUID> rotation = new ArrayList<>();
        int rotationIndex;
        int refreshAt;

        /**
         * Cached flight direction, normalised; {@code null} means none, so a sweep is due.
         *
         * <p>A blocked path is no longer a reason to drop a target: the direction is remembered and
         * followed until it stops working.
         */
        Vector pathDir;
        /** Tick at which the direction may be swept again. */
        int pathRecomputeAt;
        /** Distance to the target on the previous tick, to detect circling without closing. */
        double lastTargetDistance = Double.MAX_VALUE;
        /** Consecutive ticks without closing distance. */
        int noProgressTicks;
        /**
         * Per-target retry rhythm: {@code UUID → tick before which no new path is started}.
         *
         * <p>Not a ban. The target stays in {@code rotation} and is still chosen when it is the only
         * candidate; the value only spaces out <i>starting a new path</i> so a blocked target does
         * not spawn and destroy a bullet every tick. A single map entry per target means two
         * unreachable mobs do not overwrite each other's deadline.
         *
         * <p>Cleared in three places: {@link #pruneRotation} (dead or out of range),
         * {@link #refreshRotation} (after the list is rebuilt), and {@link #end}.
         */
        final Map<UUID, Integer> detourRetryAt = new HashMap<>();

        Swarm(UUID user, double damage, int windupTicks, int lifetimeTicks) {
            this.user = user;
            this.damage = damage;
            this.windupTicks = windupTicks;
            this.lifetimeTicks = lifetimeTicks;
        }
    }

    // ------------------------------------------------------------------ internal tuning
    //
    // These stay out of config.yml on purpose. Each is either internal geometry that only makes
    // sense as a set, or a threshold whose wrong value breaks the blade quietly.

    /**
     * A segment longer than this is treated as a teleport, and no particles are joined across it.
     *
     * <p>Without it, a stale point left over from a respawn would be joined to the new position and
     * draw a line of particles of arbitrary length.
     */
    static final double TRAIL_MAX_SEGMENT = 4.0;

    /** Consecutive block hits before the locked target is dropped. */
    static final int WALL_HIT_LIMIT = 3;

    /** Consecutive ticks with almost no movement before the bullet counts as stuck. */
    static final int STALL_TICKS = 6;

    static final double STALL_EPSILON = 0.05;

    /** Blade spin while flying: 45°/tick = 2.5 turns per second at 20 TPS. */
    static final float SPIN_DEGREES_PER_TICK = 45f;

    static final float TAU_DEGREES = 360f;

    /** Right-arm pose in degrees. Fixed by in-game experiment. */
    static final Rotations POSE_HOLD = Rotations.ofDegrees(0, 0, 90);

    /** Idle stand offset, in the player's frame. */
    static final double IDLE_FWD = 1.0;

    static final double IDLE_LEFT = 0.8;

    static final double IDLE_Y = 0.35;

    /** How far the stand sits below the bullet while flying, so the blade cuts across the body. */
    static final double HUNT_STAND_DROP = 1.1;

    static final double HUNT_LIFT_STEP = 0.1;

    static final double SPOT_STEP = 0.5;

    static final int SPOT_BLOCK_STEPS = 5;

    static final double IDLE_SPOT_STEP = 0.25;

    static final int IDLE_SPOT_STEPS = 4;

    static final int SPOT_ENTITY_STEPS = 6;

    static final double ENTITY_CLEARANCE = 0.5;

    static final double ARROW_CLEARANCE = 0.4;

    private final Plugin plugin;
    /** Swapped by reload. Read once per tick, never from {@link Swarm} or per-swarm code. */
    private volatile GalewingConfig cfg;
    private volatile GalewingMessages messages;

    /**
     * Test of "is a block in the way" — the only seam onto {@code World}.
     *
     * <p>It exists so {@link #steer} can be measured by counting calls and controlling geometry
     * without a server: {@code World.rayTraceBlocks} only exists on a real world, and the raycast
     * budget is a hard constraint, so it has to be observable. Production always uses
     * {@link #worldRaycast}; no other branch calls {@code rayTraceBlocks}.
     */
    @FunctionalInterface
    interface RaycastSink {
        /**
         * @return {@code true} if {@code dir × dist} from {@code from} is blocked by a block
         */
        boolean blocked(Location from, Vector dir, double dist);
    }

    private final RaycastSink raycast;
    private final Function<UUID, Player> players;
    private final Function<UUID, Entity> entities;
    private final Map<UUID, Swarm> active = new HashMap<>();
    /**
     * Bullet → swarm. This is the whole protection against handling somebody else's bullet:
     * {@code ProjectileHitEvent} fires for every projectile, so filtering by {@code instanceof}
     * would be wrong.
     */
    private final Map<UUID, Swarm> bulletOwners = new HashMap<>();
    private int now;
    /** Key holding the sword that left the hand — the anti-loss net. */
    private final NamespacedKey storedSwordKey;
    /** Key marking an item as a Galewing blade. The only thing {@link #carriesEnchant} reads. */
    private final NamespacedKey bladeKey;
    private int taskId = -1;

    /** Resolved particle and sound names, filled lazily from config strings. */
    private final Map<String, Particle> particleCache = new HashMap<>();
    private final Map<String, Sound> soundCache = new HashMap<>();
    private final java.util.Set<String> warnedCosmetics = new java.util.HashSet<>();

    public Blade(Plugin plugin, GalewingConfig cfg, GalewingMessages messages) {
        this(plugin, cfg, messages, Bukkit::getPlayer, Bukkit::getEntity);
    }

    /**
     * The two lookups the shutdown path needs, injected so behaviour can be exercised without a
     * running server. They default to the real server call in the public constructor.
     */
    Blade(Plugin plugin, GalewingConfig cfg, GalewingMessages messages,
          Function<UUID, Player> players, Function<UUID, Entity> entities) {
        this(plugin, cfg, messages, players, entities, Blade::worldRaycast);
    }

    /** Full form, including the raycast seam — used by tests. */
    Blade(Plugin plugin, GalewingConfig cfg, GalewingMessages messages,
          Function<UUID, Player> players, Function<UUID, Entity> entities, RaycastSink raycast) {
        this.plugin = plugin;
        this.cfg = cfg;
        this.messages = messages;
        this.players = players;
        this.entities = entities;
        this.raycast = raycast;
        this.storedSwordKey = new NamespacedKey(plugin, "stored_sword");
        this.bladeKey = new NamespacedKey(plugin, "blade");
    }

    /** Applies a validated configuration and language. Swarms already flying keep their own. */
    public void reconfigure(GalewingConfig newConfig, GalewingMessages newMessages) {
        this.cfg = newConfig;
        this.messages = newMessages;
    }

    /** Current configuration, for the command layer. */
    public GalewingConfig config() {
        return cfg;
    }

    /** Starts the ticker. Called once at enable. */
    public void startTicker() {
        if (taskId == -1) {
            taskId = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 1L, 1L).getTaskId();
        }
    }

    // ------------------------------------------------------------------ activation

    /**
     * Body of the attack trigger, once the listener has decided this really is a player's melee hit.
     *
     * @param p    the player who just attacked
     * @param hero the victim of that hit
     * @return {@code true} if a swarm actually started
     */
    public boolean start(Player p, Entity hero) {
        GalewingConfig c = cfg;
        if (!(hero instanceof LivingEntity target)) {
            return false;
        }
        if (target instanceof ArmorStand) {
            return false;
        }
        // Only mobs. A player is never a valid victim, so PvP never activates the blade.
        if (target instanceof Player) {
            return false;
        }
        ItemStack held = p.getInventory().getItemInMainHand();
        if (!carriesEnchant(held)) {
            plugin.getLogger().log(Level.FINE,
                    "Galewing: main hand of " + p.getUniqueId() + " is not a Galewing blade"
                            + " — not activating.");
            return false;
        }
        UUID id = p.getUniqueId();
        // At most one swarm per player.
        if (active.containsKey(id)) {
            return false;
        }
        // A sword already in PDC means one is waiting to be returned. Overwriting would destroy it.
        if (hasStoredSword(p)) {
            plugin.getLogger().log(Level.WARNING,
                    "Galewing: " + id + " still has a sword in PDC — refusing to activate so it is"
                            + " not lost.");
            return false;
        }

        ItemStack sword = held.clone();
        // Checked again on the clone: this is the stack about to leave the hand.
        if (!carriesEnchant(sword)) {
            return false;
        }

        Location spawnAt = idlePos(p);
        ArmorStand stand;
        try {
            stand = p.getWorld().spawn(spawnAt, ArmorStand.class, st -> configureStand(st, sword));
        } catch (Exception ex) {
            plugin.getLogger().log(Level.WARNING,
                    "Galewing: could not spawn the ArmorStand for " + id, ex);
            return false;
        }
        if (stand == null) {
            plugin.getLogger().warning(
                    "Galewing: ArmorStand spawn returned null for " + id + " — chunk not loaded?");
            return false;
        }

        Swarm s = new Swarm(id, computeDamage(sword, c),
                c.combat().windupTicks(), c.combat().lifetimeTicks());
        s.standId = stand.getUniqueId();
        stand.setRotation(p.getYaw() + 180f, 0f);
        active.put(id, s);

        if (!takeSword(p, sword)) {
            active.remove(id);
            try {
                stand.remove();
            } catch (Exception ex) {
                plugin.getLogger().log(Level.WARNING,
                        "Galewing: could not remove the ArmorStand after a cancelled activation "
                                + id, ex);
            }
            return false;
        }

        p.getWorld().playSound(spawnAt, sound("BLOCK_BEACON_POWER_SELECT", Sound.BLOCK_BEACON_POWER_SELECT),
                1f, 2f);
        plugin.getLogger().info("[galewing] start player=" + p.getName()
                + " victim=" + target.getType().getKey()
                + " damage=" + String.format(Locale.ROOT, "%.2f", s.damage)
                + " at=" + fmt(spawnAt));
        return true;
    }

    /** Stand setup: invisible, arms on, no gravity, no plate, cannot be robbed. */
    private void configureStand(ArmorStand stand, ItemStack sword) {
        stand.setVisible(false);
        stand.setArms(true);
        stand.setBasePlate(false);
        stand.setMarker(false);
        stand.setSmall(false);
        stand.setGravity(false);
        stand.setSilent(true);
        stand.setInvulnerable(true);
        stand.setPersistent(false);
        // Stop players from taking or replacing the sword in the stand's hand.
        stand.setDisabledSlots(EquipmentSlot.HAND);
        stand.getEquipment().setItemInMainHand(sword);
        stand.setRightArmRotations(POSE_HOLD);
    }

    // ------------------------------------------------------------------ take / return the sword

    /**
     * Takes the sword out of the main hand and stores it in the player's persistent data: write the
     * PDC first, clear the hand second.
     *
     * <p>The order is a safety constraint, not style. A crash between the two steps with the order
     * reversed destroys the item.
     */
    private boolean takeSword(Player p, ItemStack sword) {
        if (sword == null || sword.isEmpty()) {
            return false;
        }
        PersistentDataContainer pdc = p.getPersistentDataContainer();
        try {
            byte[] bytes = sword.serializeAsBytes();
            pdc.set(storedSwordKey, PersistentDataType.BYTE_ARRAY, bytes);
        } catch (Exception ex) {
            plugin.getLogger().log(Level.WARNING,
                    "Galewing: could not write the sword to the PDC of " + p.getUniqueId()
                            + " — leaving it in the hand.", ex);
            return false;
        }
        if (!hasStoredSword(p)) {
            try {
                pdc.remove(storedSwordKey);
            } catch (Exception ignored) {
                // Not being able to remove an empty key is harmless: hasStoredSword still reports false.
            }
            plugin.getLogger().log(Level.WARNING,
                    "Galewing: the PDC did not keep the sword of " + p.getUniqueId()
                            + " — leaving it in the hand.");
            return false;
        }
        try {
            p.getInventory().setItemInMainHand(ItemStack.of(Material.AIR));
            return true;
        } catch (Exception ex) {
            plugin.getLogger().log(Level.WARNING,
                    "Galewing: could not clear the main hand of " + p.getUniqueId()
                            + " — rechecking so the sword cannot be duplicated.", ex);
            try {
                ItemStack still = p.getInventory().getItemInMainHand();
                if (still != null && !still.getType().isAir()) {
                    pdc.remove(storedSwordKey);
                }
            } catch (Exception nested) {
                plugin.getLogger().log(Level.WARNING,
                        "Galewing: could not recheck the hand of " + p.getUniqueId()
                                + " — keeping the PDC, a spare sword may be returned.", nested);
            }
            return false;
        }
    }

    /** Whether the player's PDC holds a sword waiting to be returned. */
    private boolean hasStoredSword(Player p) {
        try {
            return p.getPersistentDataContainer().has(storedSwordKey, PersistentDataType.BYTE_ARRAY);
        } catch (Exception ex) {
            plugin.getLogger().log(Level.WARNING,
                    "Galewing: could not read the PDC of " + p.getUniqueId(), ex);
            return true;
        }
    }

    private ItemStack readStoredSword(Player p) {
        try {
            byte[] bytes = p.getPersistentDataContainer()
                    .get(storedSwordKey, PersistentDataType.BYTE_ARRAY);
            if (bytes == null) {
                return null;
            }
            return ItemStack.deserializeBytes(bytes);
        } catch (Exception ex) {
            plugin.getLogger().log(Level.WARNING,
                    "Galewing: could not read the sword from the PDC of " + p.getUniqueId(), ex);
            return null;
        }
    }

    private void clearStoredSword(Player p) {
        try {
            p.getPersistentDataContainer().remove(storedSwordKey);
        } catch (Exception ex) {
            plugin.getLogger().log(Level.WARNING,
                    "Galewing: could not clear the stored sword of " + p.getUniqueId()
                            + " — a spare sword may be returned on the next login.", ex);
        }
    }

    /** Returns the sword in the order main hand → inventory → ground. */
    private void returnSword(Player p, ItemStack sword) {
        if (p == null || !p.isOnline()) {
            return;
        }
        if (sword == null || sword.isEmpty()) {
            clearStoredSword(p);
            return;
        }
        GalewingMessages msg = messages;
        try {
            ItemStack mainHand = p.getInventory().getItemInMainHand();
            if (mainHand == null || mainHand.getType().isAir()) {
                p.getInventory().setItemInMainHand(sword);
                clearStoredSword(p);
                p.sendActionBar(msg.component("sword.returned"));
                return;
            }
            Map<Integer, ItemStack> leftover = p.getInventory().addItem(sword);
            if (leftover == null || leftover.isEmpty()) {
                clearStoredSword(p);
                p.sendActionBar(msg.component("sword.returned"));
                return;
            }
            ItemStack rest = leftover.values().stream().findFirst().orElse(sword);
            p.getWorld().dropItemNaturally(p.getLocation(), rest);
            clearStoredSword(p);
            p.sendActionBar(msg.component("sword.inventory-full"));
            plugin.getLogger().info("Galewing: inventory of " + p.getUniqueId()
                    + " is full — the sword dropped on the ground.");
        } catch (Exception ex) {
            plugin.getLogger().log(Level.WARNING,
                    "Galewing: could not return the sword to " + p.getUniqueId()
                            + " — keeping it in the PDC for a later attempt.", ex);
        }
    }

    /** Returns a sword held in the PDC, if there is one. Used on join and respawn. */
    public boolean returnStoredSword(Player p) {
        if (!hasStoredSword(p)) {
            return false;
        }
        ItemStack sword = readStoredSword(p);
        if (sword == null) {
            plugin.getLogger().log(Level.WARNING,
                    "Galewing: the stored sword of " + p.getUniqueId()
                            + " cannot be read — keeping the key, needs manual handling.");
            return true;
        }
        returnSword(p, sword);
        return true;
    }

    // ------------------------------------------------------------------ tick loop

    void tick() {
        now++;
        // One read for the whole tick: two swarms in the same tick can never see two different
        // configurations, and a reload cannot land halfway through the loop.
        GalewingConfig snapshot = cfg;
        for (Map.Entry<UUID, Swarm> entry : List.copyOf(active.entrySet())) {
            try {
                tickOne(entry.getKey(), entry.getValue(), snapshot);
            } catch (Exception ex) {
                plugin.getLogger().log(Level.WARNING,
                        "Galewing tick failed for " + entry.getKey(), ex);
                end(entry.getKey(), false);
            }
        }
    }

    private void tickOne(UUID user, Swarm s, GalewingConfig c) {
        s.age++;
        if (lifetimeOver(s)) {
            end(user, true);
            return;
        }
        Player p = players.apply(user);
        if (p == null || !p.isOnline() || p.isDead()) {
            end(user, false);
            return;
        }
        ArmorStand stand = liveStand(s, p);
        if (stand == null) {
            end(user, false);
            return;
        }
        switch (s.phase) {
            case WINDUP -> tickWindup(user, s, p, stand, c);
            case IDLE -> tickIdle(s, p, stand, c);
            case HUNT -> tickHunt(user, s, p, stand, c);
        }
    }

    private void tickWindup(UUID user, Swarm s, Player p, ArmorStand stand, GalewingConfig c) {
        showIdle(stand, p);
        if (s.age < s.windupTicks) {
            return;
        }
        launch(user, s, stand, selectTarget(s, p, c), c);
    }

    /**
     * IDLE: wait for a target, and launch as soon as one exists.
     *
     * <p>Two differences from a ban-based design, both consequences of not banning: a living target
     * in range always comes back from {@link #selectTarget}, so "idle with an enemy next to you"
     * does not exist; and a target whose path just failed is retried on the thinned rhythm of
     * {@code targeting.detour-retry-ticks} rather than every tick, which is a CPU ceiling, not a ban.
     */
    private void tickIdle(Swarm s, Player p, ArmorStand stand, GalewingConfig c) {
        LivingEntity t = selectTarget(s, p, c);
        showIdle(stand, p);
        if (t == null) {
            return;
        }
        if (retryThrottled(s, t)) {
            return;
        }
        launch(s.user, s, stand, t, c);
    }

    /** Whether this exact target is still inside its own retry window. */
    private boolean retryThrottled(Swarm s, LivingEntity t) {
        return retryThrottled(s.detourRetryAt.get(t.getUniqueId()), now);
    }

    /**
     * The thinned rhythm for one target, pure: a target that just failed a path may be retried only
     * after its own deadline.
     *
     * <p>{@code retryAt == null} means "this mob never failed a path", so there is nothing to wait
     * for. Keying on the mob's UUID is what gives each mob its own deadline; a single shared slot
     * would let two unreachable mobs overwrite each other's rhythm.
     */
    static boolean retryThrottled(Integer retryAt, int at) {
        return retryAt != null && at < retryAt;
    }

    private void tickHunt(UUID user, Swarm s, Player p, ArmorStand stand, GalewingConfig c) {
        ShulkerBullet bullet = asBullet(s.bulletId == null ? null : entities.apply(s.bulletId));
        if (bullet == null || !bullet.isValid()) {
            removeBullet(s);
            resetStall(s);
            LivingEntity t = selectTarget(s, p, c);
            if (t != null) {
                // Same gate as resume(): without it this branch re-creates a bullet on the very next
                // tick after resume() decided to hold, so holding would last one tick and the
                // spawn/fly/hit/remove churn would return.
                if (!maySpawnBullet(now, s.nextStrikeAt)) {
                    holdAtTarget(s, stand, t, c);
                    return;
                }
                spawnBulletAt(user, s, stand.getLocation(), t);
                return;
            }
            toIdle(s, p, stand);
            return;
        }
        if (isStalled(s, bullet)) {
            stuck(user, s, p, stand, c);
            return;
        }
        LivingEntity t = selectTarget(s, p, c);
        if (t == null) {
            toIdle(s, p, stand);
            return;
        }
        aim(bullet, t);
        if (homingSpeed(s, bullet, t, c)) {
            stuck(user, s, p, stand, c);
            return;
        }
        showHunting(s, stand, bullet);
        trail(s, bullet.getLocation(), c);
    }

    /**
     * Sets velocity straight at the target centre with magnitude {@code flight.speed} every tick;
     * when a block is in the way, {@link #steer} picks another direction.
     *
     * @return {@code true} if every direction was blocked this tick
     */
    private boolean homingSpeed(Swarm s, ShulkerBullet bullet, LivingEntity target, GalewingConfig c) {
        try {
            Location from = bullet.getLocation();
            Vector to = target.getLocation()
                    .add(0, target.getHeight() / 2, 0)
                    .toVector()
                    .subtract(from.toVector());
            if (to.lengthSquared() < 1e-6) {
                return false;
            }
            return steer(bullet::setVelocity, from, to.normalize(), s, c);
        } catch (Exception ex) {
            plugin.getLogger().log(Level.WARNING,
                    "Galewing: could not set velocity on bullet " + bullet.getUniqueId(), ex);
            return false;
        }
    }

    /**
     * Picks this tick's flight direction, with a cache and a hard raycast ceiling.
     *
     * <ol>
     *   <li>a cached direction ({@code s.pathDir}) costs <b>one</b> raycast to check;</li>
     *   <li>if it is blocked, absent, or has not closed distance for
     *       {@code flight.no-progress-ticks}, <b>one sweep</b> over {@link #detourCandidates} (at
     *       most seven directions), and only once
     *       {@code flight.path-recompute-ticks} have passed;</li>
     *   <li>if no direction works, report failure so the caller changes target.</li>
     * </ol>
     *
     * <p><b>The ceiling is 9 raycasts per tick</b>, counted over the real branches: cache check
     * (1) + straight line (1) + sweep (7) = 9. The brute-force-maximum branch list is
     * {@code 1 + 1 + 1 + 7 = 10}, but the extra cache re-check (branch 3) only runs while a sweep is
     * still too early, and in that tick the sweep does not run — so the real maximum is 9.
     *
     * <p>Hand-counting is what got this wrong once, so {@code SteerBudgetTest} runs this very method
     * and counts the calls.
     *
     * @return {@code true} if the flight path counts as broken on this tick
     */
    boolean steer(Consumer<Vector> velocity, Location from, Vector dir, Swarm s, GalewingConfig c) {
        double speed = c.flight().speed();

        // (1) One raycast: is the cached direction still flyable?
        if (s.pathDir != null && !blockedIn(from, s.pathDir, speed)) {
            if (progressed(s, from, c)) {
                // Copy before scaling: `pathDir` is the unit vector kept for the cache, and
                // Vector#multiply mutates in place. Scaling the cache itself would make it grow by
                // speed every tick, so the bullet would accelerate while every raycast still checked
                // a one-step distance.
                velocity.accept(s.pathDir.clone().multiply(speed));
                return false;
            }
            // Flyable but not getting closer: the detour is a circle, not a route. Fall through to a
            // recompute instead of keeping a direction that never arrives.
        }

        // (2) Straight is free in the common case and needs no cache entry.
        if (!blockedIn(from, dir, speed)) {
            s.pathDir = null;
            velocity.accept(dir.clone().multiply(speed));
            return false;
        }

        // (3) Recompute, rate-limited. Two raycasts spent so far (cache check + straight).
        if (now < s.pathRecomputeAt) {
            // Too soon to sweep again. Keep the cache if it was flyable-but-not-closing; otherwise
            // report failure so the caller moves on rather than hovering.
            if (s.pathDir != null && !blockedIn(from, s.pathDir, speed)) {
                velocity.accept(s.pathDir.clone().multiply(speed));
                return false;
            }
            return true;
        }

        s.pathRecomputeAt = now + c.flight().pathRecomputeTicks();
        Vector best = null;
        double bestScore = Double.MAX_VALUE;
        Location targetCentre = from.clone().add(dir.clone().multiply(speed));
        for (Vector alt : detourCandidates(dir)) {
            if (alt == null) {
                continue;
            }
            if (blockedIn(from, alt, speed)) {
                continue;
            }
            // Prefer the direction whose next step lands closest to the straight line towards the
            // target. That is the cheap stand-in for pathfinding: no graph, no per-tick search.
            double score = from.clone().add(alt.clone().multiply(speed))
                    .distanceSquared(targetCentre);
            if (score < bestScore) {
                bestScore = score;
                best = alt;
            }
        }
        if (best == null) {
            s.pathDir = null;
            s.noProgressTicks = 0;
            plugin.getLogger().log(Level.FINE,
                    "Galewing: bullet blocked in all " + detourCandidates(dir).length
                            + " directions at " + from.toVector());
            return true;
        }
        s.pathDir = best.clone();
        s.noProgressTicks = 0;
        velocity.accept(best.clone().multiply(speed));
        return false;
    }

    /**
     * Seven alternative directions when the straight line is blocked: up, ±45°, ±90°, down, and an
     * up-and-forward diagonal.
     *
     * <p>The diagonal exists for the case that matters most: a mob on a ledge one block up, where
     * the straight line clips the side of the ledge and neither pure-up nor pure-side gets through.
     * It must keep a horizontal component — a pure vertical vector would climb the wall and never
     * close the horizontal gap.
     *
     * <p>A direction parallel to {@code dir} <b>stays in the array</b>: when {@code dir} is vertical,
     * {@code out[0] = (0,1,0)} is exactly it. It is rejected by {@link #blockedIn} on the first
     * attempt (that direction was just proven blocked) and costs one raycast. Not pre-filtering keeps
     * the array a fixed seven slots and puts filtering in the one place that actually knows which
     * directions are open.
     */
    static Vector[] detourCandidates(Vector dir) {
        Vector flat = new Vector(dir.getX(), 0, dir.getZ());
        boolean horizontal = flat.lengthSquared() > 1e-9;
        Vector[] out = new Vector[7];
        int i = 0;
        out[i++] = new Vector(0, 1, 0);
        if (horizontal) {
            Vector unit = flat.clone().normalize();
            out[i++] = rotateY(unit, Math.toRadians(45));
            out[i++] = rotateY(unit, Math.toRadians(-45));
            out[i++] = rotateY(unit, Math.toRadians(90));
            out[i++] = rotateY(unit, Math.toRadians(-90));
        }
        out[i++] = new Vector(0, -1, 0);
        if (horizontal) {
            out[i++] = flat.clone().normalize().multiply(0.5)
                    .add(new Vector(0, 0.5, 0)).normalize();
        }
        while (i < out.length) {
            out[i++] = null;
        }
        return out;
    }

    /** Rotates a horizontal unit vector about the vertical axis. */
    static Vector rotateY(Vector unit, double radians) {
        double cos = Math.cos(radians);
        double sin = Math.sin(radians);
        return new Vector(
                unit.getX() * cos - unit.getZ() * sin,
                0,
                unit.getX() * sin + unit.getZ() * cos).normalize();
    }

    /**
     * Updates the "not closing distance" counter and returns {@code true} while the blade is still
     * closing.
     *
     * <p>An unblocked direction can still be a long dead end: the bullet flies, but it circles away.
     * Without this counter that direction would be cached for the rest of the swarm's life.
     */
    private boolean progressed(Swarm s, Location from, GalewingConfig c) {
        double distance = from.distanceSquared(bulletTargetLocation(s, from));
        if (distance < s.lastTargetDistance - 1e-6) {
            s.lastTargetDistance = distance;
            s.noProgressTicks = 0;
            return true;
        }
        s.noProgressTicks++;
        s.lastTargetDistance = distance;
        return s.noProgressTicks < c.flight().noProgressTicks();
    }

    /** Last known target centre, used by the progress counter; {@code from} when there is none. */
    private Location bulletTargetLocation(Swarm s, Location from) {
        Entity e = s.targetId == null ? null : entities.apply(s.targetId);
        return e == null ? from : e.getLocation();
    }

    /** Whether any block sits on {@code from → from + dir × dist}. */
    private boolean blockedIn(Location from, Vector dir, double dist) {
        return raycast.blocked(from, dir, dist);
    }

    /**
     * The real raycast, using {@code World.rayTraceBlocks}.
     *
     * <p>{@code FluidCollisionMode.NEVER} so water is not an obstacle (the bullet flies through it),
     * and {@code ignorePassableBlocks = true} so grass, flowers and vines do not block. Only
     * {@code getHitBlock() != null} counts as blocked — a target standing on the line must still be
     * reachable.
     *
     * <p>Any error (world unloaded, chunk not loaded) answers {@code false}: better to fly straight
     * and let the watchdog catch it than to stand still because one raycast threw.
     */
    static boolean worldRaycast(Location from, Vector dir, double dist) {
        try {
            World world = from.getWorld();
            if (world == null) {
                return false;
            }
            RayTraceResult hit = world.rayTraceBlocks(
                    from, dir, dist, FluidCollisionMode.NEVER, true);
            return hit != null && hit.getHitBlock() != null;
        } catch (Exception ignored) {
            return false;
        }
    }

    /** Aims the bullet; only calls {@code setTarget} when the target actually changed. */
    private static void aim(ShulkerBullet bullet, LivingEntity t) {
        Entity current = bullet.getTarget();
        if (current != null && current.getUniqueId().equals(t.getUniqueId())) {
            return;
        }
        bullet.setTarget(t);
        try {
            bullet.setFlightSteps(0);
        } catch (Exception ignored) {
            // Not required for movement; a failure here must not kill the tick.
        }
    }

    /** Updates the watchdog and returns {@code true} if the bullet counts as stuck. */
    private static boolean isStalled(Swarm s, ShulkerBullet bullet) {
        Location pos = bullet.getLocation();
        if (s.lastBulletPos == null || s.lastBulletPos.getWorld() != pos.getWorld()) {
            s.lastBulletPos = pos.clone();
            s.stalledTicks = 0;
            return false;
        }
        if (s.lastBulletPos.distanceSquared(pos) < STALL_EPSILON * STALL_EPSILON) {
            s.stalledTicks++;
        } else {
            s.stalledTicks = 0;
        }
        s.lastBulletPos = pos.clone();
        return s.stalledTicks >= STALL_TICKS;
    }

    private static void resetStall(Swarm s) {
        s.lastBulletPos = null;
        s.stalledTicks = 0;
    }

    /**
     * The bullet cannot reach the target: <b>ban nobody</b>, move to the next target or retry after
     * {@code targeting.detour-retry-ticks}.
     *
     * <p>The target <b>stays</b> in {@code rotation} — it is alive and valid, only the path to it is
     * broken — and the pointer advances so another mob is flown to in the same tick. If it is the
     * only target, {@link #currentRotationTarget} still returns it and the thinned rhythm only spaces
     * out <i>starting</i> a new path. The cached direction is dropped because it is broken.
     */
    private void stuck(UUID user, Swarm s, Player p, ArmorStand stand, GalewingConfig c) {
        UUID detour = s.targetId;
        if (detour != null) {
            s.detourRetryAt.put(detour, now + c.targeting().detourRetryTicks());
        }
        s.pathDir = null;
        s.noProgressTicks = 0;
        s.lastTargetDistance = Double.MAX_VALUE;
        plugin.getLogger().log(Level.FINE,
                "Galewing: path to target broken (stalled=" + s.stalledTicks + ", wallHits="
                        + s.wallHits + ") for " + user + ", changing target instead of banning "
                        + detour + " (rotation=" + s.rotation.size() + ")");
        s.rotationIndex = pointerAfterFailedPath(s.rotationIndex, s.rotation.size());
        toIdle(s, p, stand);
    }

    /** WINDUP over, or IDLE with a target: spawn the bullet at the stand and play the launch sound. */
    private boolean launch(UUID user, Swarm s, ArmorStand stand, LivingEntity t, GalewingConfig c) {
        if (t == null) {
            s.phase = Phase.IDLE;
            return false;
        }
        s.phase = Phase.HUNT;
        if (spawnBulletAt(user, s, stand.getLocation(), t) == null) {
            return false;
        }
        playLaunchSounds(stand.getWorld(), stand.getLocation(), c);
        return true;
    }

    // ------------------------------------------------------------------ bullet

    private ShulkerBullet spawnBulletAt(UUID user, Swarm s, Location base, LivingEntity target) {
        Player p = players.apply(user);
        World world = base.getWorld();
        if (p == null || world == null) {
            return null;
        }
        Location loc = freeSpot(world,
                outsideHitbox(spawnBox(target.getBoundingBox()), base, p.getLocation()),
                p, s.standId);
        if (loc == null) {
            plugin.getLogger().warning("Galewing: no clear spot to spawn the bullet for " + user);
            end(user, false);
            return null;
        }
        ShulkerBullet bullet;
        try {
            bullet = world.spawn(loc, ShulkerBullet.class);
            if (bullet == null) {
                plugin.getLogger().warning(
                        "Galewing: ShulkerBullet spawn returned null for " + user
                                + " — chunk not loaded?");
                end(user, false);
                return null;
            }
            s.bulletId = bullet.getUniqueId();
            bulletOwners.put(s.bulletId, s);
            resetStall(s);
            // A new bullet at a new position: the trail must not be joined from where the old one was.
            s.lastTrail = null;
            s.lastBulletPos = bullet.getLocation().clone();
            // Fully hidden: ShulkerBullet is not a LivingEntity, so setInvisible does nothing.
            bullet.setVisibleByDefault(false);
            bullet.setSilent(true);
            bullet.setPersistent(false);
            bullet.setInvulnerable(true);
            bullet.setTarget(target);
            bullet.setFlightSteps(0);
        } catch (Exception ex) {
            plugin.getLogger().log(Level.WARNING,
                    "Galewing: could not spawn the bullet for " + user, ex);
            removeBullet(s);
            end(user, false);
            return null;
        }
        return bullet;
    }

    /**
     * The box the spawn point must leave: the target hitbox grown by {@link #ARROW_CLEARANCE}.
     *
     * <p>Growing all six faces means "outside the box" also means "at least that far from the real
     * hitbox", so the bullet always lives at least one tick before it can touch the target — without
     * it, spawn→touch→spawn would repeat with no strike in between.
     */
    static BoundingBox spawnBox(BoundingBox hitbox) {
        return hitbox.clone().expand(ARROW_CLEARANCE);
    }

    /**
     * Pushes the spawn point out of the target hitbox, towards the player.
     *
     * <p>Takes the box <b>already grown</b>: the caller passes the expanded box, which is the
     * boundary to leave, not the raw mob hitbox. Splitting the parameter this way is what makes the
     * geometry checkable without a server.
     */
    static Location outsideHitbox(BoundingBox box, Location base, Location toward) {
        if (!box.contains(base.toVector())) {
            return base;
        }
        Vector out = toward.toVector().subtract(box.getCenter());
        if (out.lengthSquared() < 1e-9) {
            return base;
        }
        out.normalize();
        double cx = box.getWidthX() / 2;
        double cy = box.getHeight() / 2;
        double cz = box.getWidthZ() / 2;
        double exit = Math.min(
                cx / Math.max(Math.abs(out.getX()), 1e-9),
                Math.min(cy / Math.max(Math.abs(out.getY()), 1e-9),
                        cz / Math.max(Math.abs(out.getZ()), 1e-9)));
        return box.getCenter().add(out.multiply(exit)).toLocation(base.getWorld());
    }

    /** Bullet spawn point: step back towards the player until the block is clear and no entity sits there. */
    private static Location freeSpot(World world, Location base, Player p, UUID selfId) {
        Location loc = base.clone();
        Vector back = p.getLocation().toVector().subtract(loc.toVector());
        if (back.lengthSquared() > 1e-9) {
            back.normalize().multiply(SPOT_STEP);
        }
        Location clear = null;
        for (int i = 0; i <= SPOT_BLOCK_STEPS; i++) {
            if (world.getBlockAt(loc).isPassable()) {
                clear = loc.clone();
                break;
            }
            if (i == SPOT_BLOCK_STEPS) {
                break;
            }
            loc.add(back);
        }
        if (clear == null) {
            return null;
        }
        Location best = clear;
        for (int i = 0; i <= SPOT_ENTITY_STEPS; i++) {
            boolean passable = world.getBlockAt(best).isPassable();
            if (passable) {
                if (!entityAt(world, best, p, selfId)) {
                    return best;
                }
                clear = best;
            }
            best = best.clone().add(back);
        }
        return clear;
    }

    private static boolean entityAt(World world, Location loc, Player p, UUID selfId) {
        Collection<Entity> near = world.getNearbyEntities(loc, ENTITY_CLEARANCE, ENTITY_CLEARANCE,
                ENTITY_CLEARANCE);
        Vector at = loc.toVector();
        for (Entity e : near) {
            if (!(e instanceof LivingEntity le)) {
                continue;
            }
            if (le.getUniqueId().equals(p.getUniqueId())) {
                continue;
            }
            if (selfId != null && selfId.equals(le.getUniqueId())) {
                continue;
            }
            if (!le.isValid() || le.isDead()) {
                continue;
            }
            if (le.getBoundingBox().expand(ENTITY_CLEARANCE).contains(at)) {
                return true;
            }
        }
        return false;
    }

    /** Removes the bullet from the map BEFORE calling {@code remove()} on the entity. */
    private void removeBullet(Swarm s) {
        UUID bulletId = s.bulletId;
        s.bulletId = null;
        // The bullet is gone, so the old trail mark is meaningless; joining it would draw a line
        // of particles across space.
        s.lastTrail = null;
        if (bulletId == null) {
            return;
        }
        bulletOwners.remove(bulletId);
        try {
            Entity bullet = entities.apply(bulletId);
            if (bullet != null) {
                bullet.remove();
            }
        } catch (Exception ex) {
            plugin.getLogger().log(Level.WARNING,
                    "Galewing: could not remove bullet " + bulletId, ex);
        }
    }

    // ------------------------------------------------------------------ collisions

    /**
     * Receives {@code ProjectileHitEvent} for a bullet fired by one of our swarms.
     *
     * <p>Cancelling is mandatory: a vanilla {@link ShulkerBullet} deals damage and applies
     * levitation. We deal that damage ourselves, so the vanilla path has to be blocked.
     */
    public void onProjectileHit(org.bukkit.event.entity.ProjectileHitEvent event) {
        // One read for the whole handler: the same reason as tick(). A reload must not make the strike
        // and the relaunch inside one collision use two different configurations.
        GalewingConfig c = cfg;
        Entity projectile = event.getEntity();
        UUID bulletId = projectile.getUniqueId();
        Swarm s = bulletOwners.get(bulletId);
        if (s == null) {
            return;
        }
        bulletOwners.remove(bulletId);
        if (!bulletId.equals(s.bulletId)) {
            dropProjectile(event, bulletId);
            return;
        }
        Entity hitEntity = event.getHitEntity();
        if (hitEntity instanceof ArmorStand hitStand
                && s.standId != null && s.standId.equals(hitStand.getUniqueId())) {
            // Hitting the stand that carries the sword: not a real collision.
            if (s.bulletId != null) {
                bulletOwners.put(s.bulletId, s);
            }
            try {
                event.setCancelled(true);
            } catch (Exception ex) {
                plugin.getLogger().log(Level.WARNING,
                        "Galewing: could not cancel the stand collision " + bulletId, ex);
            }
            return;
        }

        if (hitEntity != null
                && (s.targetId == null || !s.targetId.equals(hitEntity.getUniqueId()))) {
            // Through an entity that is not the target: no damage, no levitation, the bullet flies on.
            // Re-putting the map is mandatory — the removal above took it out, and without it the
            // next collision of the same bullet lands on s == null and vanilla handles it.
            if (s.bulletId != null) {
                bulletOwners.put(s.bulletId, s);
            }
            s.phasedHits++;
            try {
                event.setCancelled(true);
            } catch (Exception ex) {
                plugin.getLogger().log(Level.WARNING,
                        "Galewing: could not cancel the pass-through collision " + bulletId, ex);
            }
            return;
        }

        s.bulletId = null;
        dropProjectile(event, bulletId);

        UUID abandoned = null;
        boolean struck = false;
        if (hitEntity instanceof LivingEntity t
                && s.targetId != null && s.targetId.equals(t.getUniqueId())) {
            s.wallHits = 0;
            if (strikeTarget(s, t, c)) {
                abandoned = t.getUniqueId();
                struck = true;
            }
        } else if (event.getHitBlock() != null && s.targetId != null) {
            s.wallHits++;
            if (s.wallHits >= WALL_HIT_LIMIT) {
                abandoned = s.targetId;
                s.targetId = null;
                s.wallHits = 0;
            }
        }
        resume(s, abandoned, struck, c);
    }

    private void dropProjectile(org.bukkit.event.entity.ProjectileHitEvent event, UUID bulletId) {
        try {
            event.setCancelled(true);
            event.getEntity().remove();
        } catch (Exception ex) {
            plugin.getLogger().log(Level.WARNING,
                    "Galewing: could not remove projectile " + bulletId, ex);
        }
    }

    /** A strike that lands: gate on {@code combat.strike-cooldown-ticks} → damage → effects. */
    private boolean strikeTarget(Swarm s, LivingEntity t, GalewingConfig c) {
        Player p = players.apply(s.user);
        if (p == null || !isSelectableTarget(t, p)) {
            s.targetId = null;
            s.wallHits = 0;
            return false;
        }
        if (!dueForStrike(now, s.nextStrikeAt)) {
            return false;
        }
        s.nextStrikeAt = now + c.combat().strikeCooldownTicks();
        try {
            strike(p, t, s.damage);
        } catch (Exception ex) {
            plugin.getLogger().log(Level.WARNING,
                    "Galewing: damage() threw for " + s.user, ex);
        }
        purgeLevitation(t);
        impact(t, c);
        s.targetId = null;
        s.wallHits = 0;
        s.rotationIndex = advancePointer(s.rotationIndex, s.rotation.size());
        return true;
    }

    /** Hit rhythm: exactly {@code now >= nextStrikeAt}. */
    static boolean dueForStrike(int now, int nextStrikeAt) {
        return now >= nextStrikeAt;
    }

    /**
     * Whether a new bullet may be created on this tick.
     *
     * <p>A bullet exists only to fly to the target and strike. Before the strike rhythm is due,
     * creating one only makes it touch the target in one or two ticks, get removed, and let
     * {@code resume} hold the stand — the loop that made the blade hover on the mob's face.
     *
     * <p>The same rule serves <b>both</b> creation sites ({@code resume} and the respawn branch of
     * {@link #tickHunt}), because gating only one of them is exactly how that hover came back.
     *
     * <p>This does not change when damage lands: {@code nextStrikeAt} is still set only inside
     * {@link #strikeTarget}, so the hit rhythm remains {@code combat.strike-cooldown-ticks}.
     */
    static boolean maySpawnBullet(int now, int nextStrikeAt) {
        // Deliberately the same comparison as dueForStrike: two separate expressions would let the
        // spawn gate and the damage gate drift apart.
        return dueForStrike(now, nextStrikeAt);
    }

    /**
     * Whether the sole target survives a {@code skip}.
     *
     * <p>Keep it when it was <b>just struck</b> (keep hitting until it dies), release it when it was
     * dropped for <b>hitting a wall {@link #WALL_HIT_LIMIT} times</b> — the new bullet would spawn
     * where the stand already is, right against the wall that just blocked it, and ram that wall
     * until the swarm expires.
     *
     * <p>Pure, because this decision was once found to be missing a branch and a decision like that
     * must be checkable with two values in and one out.
     */
    static boolean keepSoleTargetAfterSkip(boolean justStruck) {
        return justStruck;
    }

    /**
     * The pointer after the path to the current target broke: advance one step if another target
     * exists.
     *
     * <p>It does not advance when there is a single target — the pointer would come back to itself,
     * which is correct: the only mob must be retried, not dropped. The list is <b>not</b> filtered,
     * so the mob that just failed a path is still a candidate next round.
     */
    static int pointerAfterFailedPath(int index, int size) {
        return size > 1 ? advancePointer(index, size) : index;
    }

    /** The rotation pointer advances one step and wraps. */
    static int advancePointer(int index, int size) {
        if (size <= 0) {
            return 0;
        }
        return (index + 1) % size;
    }

    /**
     * Ticks from activation to the moment {@code end()} returns the sword.
     *
     * <p>{@code tickOne} increments {@code age} before comparing, and compares with {@code >=}, so
     * {@code end()} runs at age {@code windup + lifetime + 1}. This helper keeps that {@code +1} in
     * one place instead of repeating it wherever the number is needed.
     */
    static int lifetimeTicks(Swarm s) {
        return s.windupTicks + s.lifetimeTicks + 1;
    }

    static boolean lifetimeOver(Swarm s) {
        return s.age >= lifetimeTicks(s);
    }

    /** Removes levitation that vanilla {@link ShulkerBullet} may have applied. */
    private void purgeLevitation(LivingEntity t) {
        try {
            if (t.hasPotionEffect(PotionEffectType.LEVITATION)) {
                t.removePotionEffect(PotionEffectType.LEVITATION);
            }
        } catch (Exception ex) {
            plugin.getLogger().log(Level.WARNING,
                    "Galewing: could not remove levitation from " + t.getUniqueId(), ex);
        }
    }

    /** Relaunch from where the stand is; back to IDLE when there is no target. */
    private void resume(Swarm s, UUID abandoned, boolean justStruck, GalewingConfig c) {
        Player p = players.apply(s.user);
        if (p == null || !p.isOnline() || p.isDead()) {
            end(s.user, false);
            return;
        }
        ArmorStand stand = liveStand(s, p);
        if (stand == null) {
            end(s.user, false);
            return;
        }
        LivingEntity t = selectTarget(s, p, abandoned, justStruck, c);
        if (t == null) {
            toIdle(s, p, stand);
            return;
        }
        // Gate the rhythm BEFORE creating anything. A blade that has already reached the victim
        // re-spawns a bullet the moment it is consumed; without this check that is a full
        // spawn → fly → hit → remove cycle every tick while the strike gate says "not due".
        if (!maySpawnBullet(now, s.nextStrikeAt)) {
            // Stay where we are, keep the stand on the victim, do not spawn. The bullet is already
            // gone, so the sword waits in place for the next beat.
            s.phase = Phase.HUNT;
            removeBullet(s);
            resetStall(s);
            holdAtTarget(s, stand, t, c);
            return;
        }
        s.phase = Phase.HUNT;
        removeBullet(s);
        resetStall(s);
        spawnBulletAt(s.user, s, stand.getLocation(), t);
    }

    /**
     * Holds the stand where it is on the target when the strike rhythm is not due yet.
     *
     * <p>No bullet, no teleport back to the player: the blade stands still on the mob exactly as
     * while striking, it is just that no entity is created and destroyed to pass the time.
     */
    private void holdAtTarget(Swarm s, ArmorStand stand, LivingEntity target, GalewingConfig c) {
        Location at = huntStandSpot(target.getLocation().clone()
                .add(0, target.getHeight() / 2, 0));
        // Copy before teleporting: afterwards the stand is at the new point and the "segment" to
        // draw would measure zero.
        Location from = stand.getLocation().clone();
        Location to = at.clone();
        stand.teleport(at);
        // No bullet in flight, so the next emission must not join from where the old one was.
        s.lastTrail = null;
        trailAcross(from, to, c);
        s.spinYaw = spinNext(s.spinYaw);
        stand.setRotation(s.spinYaw, 0f);
    }

    /**
     * Draws particles along the jump the stand makes from one target to the next.
     *
     * <p>{@link #trail} only runs while a bullet is in flight, and during the ticks spent holding on
     * a target there is no bullet — so a target change would be a jump with no particles. This fills
     * that jump.
     *
     * <p>Points inside solid blocks are <b>skipped</b>, not routed around: the requirement is that no
     * particle appears inside a block. {@code lastTrail} is untouched — the join mark must stay
     * {@code null} because no bullet is in flight to join.
     */
    private void trailAcross(Location from, Location to, GalewingConfig c) {
        if (from == null || to == null || from.getWorld() == null
                || from.getWorld() != to.getWorld()) {
            return;
        }
        double dist = from.distance(to);
        int points = jumpPointCount(dist, c.trail().jumpMin(), c.trail().spacing(),
                c.trail().jumpMaxPoints());
        if (points == 0) {
            return;
        }
        Vector step = to.toVector().subtract(from.toVector()).multiply(1.0 / points);
        Location cursor = from.clone();
        World world = from.getWorld();
        for (int i = 0; i < points; i++) {
            cursor.add(step);
            try {
                if (world.getBlockAt(cursor).getType().isSolid()) {
                    continue;
                }
            } catch (Exception ignored) {
                // Reading a block only to filter particles: if it fails, skip that point.
                continue;
            }
            emitTrail(cursor, c);
        }
    }

    /**
     * Particle count for one drawn segment, pure so it can be asserted by number.
     *
     * <p>Three rules, each with a failure it prevents:
     * <ul>
     *   <li>a segment shorter than {@code jumpMin} is not drawn at all — while holding on one target
     *       the stand moves a few hundredths of a block per tick, and drawing those is both
     *       meaningless and a division by almost zero;</li>
     *   <li>the count is capped at {@code jumpMaxPoints}, so a wild coordinate cannot become
     *       thousands of particles in one tick;</li>
     *   <li>the result is never below 1 for a segment that <i>is</i> drawn, so
     *       {@code 1.0 / points} is always safe.</li>
     * </ul>
     *
     * @return the number of particles to emit, or 0 when the segment is not drawn
     */
    static int jumpPointCount(double distance, double jumpMin, double spacing, int maxPoints) {
        if (distance < jumpMin) {
            return 0;
        }
        int points = (int) Math.ceil(distance / spacing);
        if (points > maxPoints) {
            points = maxPoints;
        }
        return Math.max(points, 1);
    }

    // ------------------------------------------------------------------ targeting

    private LivingEntity selectTarget(Swarm s, Player p, GalewingConfig c) {
        return selectTarget(s, p, null, false, c);
    }

    /**
     * Picks the rotating target (round-robin), not the nearest.
     *
     * @param skip       target to exclude from this round (just struck), or {@code null}
     * @param justStruck {@code true} when the target was skipped because it was just struck: then a
     *                   sole target is kept so it can be hit until it dies. The wall-hit branch
     *                   ({@code false}) must let go.
     */
    private LivingEntity selectTarget(Swarm s, Player p, UUID skip, boolean justStruck,
                                      GalewingConfig c) {
        if (now >= s.refreshAt || s.rotation.isEmpty()
                || s.rotationIndex >= s.rotation.size()) {
            refreshRotation(s, p, c);
        }
        pruneRotation(s, p, c);
        LivingEntity chosen = currentRotationTarget(s, skip, justStruck);
        s.targetId = chosen == null ? null : chosen.getUniqueId();
        return chosen;
    }

    private void refreshRotation(Swarm s, Player p, GalewingConfig c) {
        UUID previous = s.rotation.isEmpty() || s.rotationIndex >= s.rotation.size()
                ? null : s.rotation.get(s.rotationIndex);
        Location origin = p.getLocation();
        double radius = c.targeting().radius();
        // The API call gets a copy: a world implementation that mutated the Location it is handed
        // would otherwise move the origin the distance checks below are measured from.
        Collection<Entity> near = p.getWorld().getNearbyEntities(
                origin.clone(), radius, radius, radius);
        List<LivingEntity> candidates = new ArrayList<>();
        for (Entity e : near) {
            if (!(e instanceof LivingEntity t)) {
                continue;
            }
            if (!isSelectableTarget(t, p)) {
                continue;
            }
            if (t.getLocation().distanceSquared(origin) > radius * radius) {
                continue;
            }
            candidates.add(t);
        }
        candidates.sort(Comparator
                .comparingDouble((LivingEntity t) -> t.getLocation().distanceSquared(origin))
                .thenComparingInt(Entity::getEntityId));
        s.rotation.clear();
        for (LivingEntity t : candidates) {
            s.rotation.add(t.getUniqueId());
        }
        s.refreshAt = now + c.targeting().rotationRefreshTicks();
        s.rotationIndex = previous == null ? 0 : s.rotation.indexOf(previous);
        if (s.rotationIndex < 0) {
            s.rotationIndex = 0;
        }
        // Same reason as pruneRotation: a deadline is only meaningful for a mob that can still be
        // picked. This also drops deadlines that survived because the mob left and came back.
        s.detourRetryAt.keySet().retainAll(s.rotation);
    }

    private void pruneRotation(Swarm s, Player p, GalewingConfig c) {
        // Read once per tick instead of once per rotation entry: this runs every tick, so a swarm of
        // N targets paid N getLocation() calls whose answer cannot differ within the same call.
        Location origin = p.getLocation();
        double radius = c.targeting().radius();
        for (int i = s.rotation.size() - 1; i >= 0; i--) {
            UUID id = s.rotation.get(i);
            Entity e = entities.apply(id);
            boolean keep = e instanceof LivingEntity t
                    && isSelectableTarget(t, p)
                    && t.getLocation().distanceSquared(origin) <= radius * radius;
            if (keep) {
                continue;
            }
            s.rotation.remove(i);
            // Nothing outside the rotation can be chosen, so its retry deadline has no reader left:
            // dropping it here keeps the map from accumulating a mob that died or walked away.
            s.detourRetryAt.remove(id);
            if (i < s.rotationIndex) {
                s.rotationIndex--;
            }
        }
        if (s.rotationIndex < 0) {
            s.rotationIndex = 0;
        }
    }

    /**
     * The target at the current pointer, with the sole-target rule.
     *
     * <p>When {@code rotation} holds exactly one target and it is {@code skip}ped, two branches must
     * behave differently:
     * <ul>
     *   <li><b>just struck ({@code justStruck == true})</b> → keep it and hit it until it dies.</li>
     *   <li><b>hit a wall {@link #WALL_HIT_LIMIT} times ({@code justStruck == false})</b> →
     *       <b>release it, return {@code null}</b>. Keeping it means the new bullet spawns where the
     *       stand already is, right against the wall that just blocked it, rams that wall and
     *       {@code resume}s again — until the swarm expires with no strike. {@code stuck()} does not
     *       run on this path, so the thinned rhythm does not apply; not releasing means no ceiling
     *       other than the swarm's lifetime.</li>
     * </ul>
     *
     * <p><b>A broken path does not come here.</b> {@code stuck()} goes through {@code toIdle}, and
     * {@code tickIdle} reselects with {@code skip == null}, so it does not depend on
     * {@code justStruck} and a sole target behind an obstacle is still retried.
     */
    private LivingEntity currentRotationTarget(Swarm s, UUID skip, boolean justStruck) {
        if (s.rotation.isEmpty()) {
            return null;
        }
        if (s.rotationIndex >= s.rotation.size()) {
            s.rotationIndex = 0;
        }
        UUID id = s.rotation.get(s.rotationIndex);
        if (skip != null && skip.equals(id)) {
            if (s.rotation.size() == 1) {
                // The only target: keep it only when it was just struck. The wall-hit branch must
                // let go, or the blade re-spawns into the same wall until the swarm expires.
                return keepSoleTargetAfterSkip(justStruck) ? liveById(id) : null;
            }
            s.rotationIndex = (s.rotationIndex + 1) % s.rotation.size();
            id = s.rotation.get(s.rotationIndex);
        }
        return liveById(id);
    }

    private LivingEntity liveById(UUID id) {
        Entity e = entities.apply(id);
        return e instanceof LivingEntity t && t.isValid() && !t.isDead() && t.getHealth() > 0
                ? t : null;
    }

    /** Target filter: only {@link Enemy}, no players, no named mobs, alive, not invulnerable, same world. */
    static boolean isSelectableTarget(LivingEntity t, Player p) {
        if (!(t instanceof Enemy)) {
            return false;
        }
        if (t instanceof Player) {
            return false;
        }
        if (t.customName() != null) {
            return false;
        }
        if (!t.isValid() || t.isDead() || t.getHealth() <= 0) {
            return false;
        }
        if (t.isMarkedInvulnerable()) {
            return false;
        }
        return t.getWorld() == p.getWorld();
    }

    private ArmorStand liveStand(Swarm s, Player p) {
        ArmorStand stand = asStand(s.standId == null ? null : entities.apply(s.standId));
        if (stand == null || !stand.isValid() || stand.getWorld() != p.getWorld()) {
            return null;
        }
        return stand;
    }

    // ------------------------------------------------------------------ stand

    /** Back to IDLE: drop the bullet, reset the spin, teleport the stand back, restore the pose. */
    private void toIdle(Swarm s, Player p, ArmorStand stand) {
        removeBullet(s);
        s.targetId = null;
        s.wallHits = 0;
        resetStall(s);
        s.lastTrail = null;
        s.phase = Phase.IDLE;
        s.spinYaw = 0f;
        stand.setRightArmRotations(POSE_HOLD);
        stand.setRotation(p.getYaw() + 180f, 0f);
        showIdle(stand, p);
    }

    private static void showIdle(ArmorStand stand, Player p) {
        stand.teleport(idlePos(p));
    }

    /** Flying: the stand follows the bullet every tick and the sword spins about the vertical axis. */
    private static void showHunting(Swarm s, ArmorStand stand, ShulkerBullet bullet) {
        stand.teleport(huntStandSpot(bullet.getLocation()));
        s.spinYaw = spinNext(s.spinYaw);
        stand.setRotation(s.spinYaw, 0f);
    }

    /** Accumulated spin: +45° per tick, kept in [0,360). */
    static float spinNext(float yaw) {
        float next = yaw + SPIN_DEGREES_PER_TICK;
        while (next >= TAU_DEGREES) {
            next -= TAU_DEGREES;
        }
        return next;
    }

    /** Stand position while flying: the bullet position dropped by {@link #HUNT_STAND_DROP}, lifted while inside solid blocks. */
    private static Location huntStandSpot(Location bulletAt) {
        Location target = bulletAt.clone().subtract(0, HUNT_STAND_DROP, 0);
        try {
            World world = target.getWorld();
            if (world == null) {
                return target;
            }
            Location probe = target.clone();
            double lifted = 0;
            while (lifted <= HUNT_STAND_DROP) {
                if (world.getBlockAt(probe).isPassable()) {
                    return probe;
                }
                lifted += HUNT_LIFT_STEP;
                probe = probe.clone().add(0, HUNT_LIFT_STEP, 0);
            }
            return target.add(0, HUNT_STAND_DROP, 0);
        } catch (Exception ignored) {
            return target;
        }
    }

    /** Stand position while idle: left of the player, in front, at waist height. */
    private static Location idlePos(Player p) {
        double theta = Math.toRadians(p.getYaw());
        Vector left = new Vector(Math.cos(theta), 0, Math.sin(theta));
        Vector fwd = new Vector(-Math.sin(theta), 0, Math.cos(theta));
        Location at = p.getLocation()
                .add(left.multiply(IDLE_LEFT))
                .add(fwd.multiply(IDLE_FWD))
                .add(0, IDLE_Y, 0);
        return clearStandSpot(p, at);
    }

    private static Location clearStandSpot(Player p, Location at) {
        World world = p.getWorld();
        Location best = at.clone();
        Vector back = p.getLocation().toVector().subtract(best.toVector());
        back.setY(0);
        if (back.lengthSquared() > 1e-9) {
            back.normalize().multiply(IDLE_SPOT_STEP);
        }
        for (int i = 0; i <= IDLE_SPOT_STEPS; i++) {
            if (world.getBlockAt(best).isPassable()
                    && world.getBlockAt(best.clone().add(0, 1, 0)).isPassable()) {
                return best;
            }
            best = best.clone().add(back);
        }
        return best;
    }

    // ------------------------------------------------------------------ effects

    /** The strike: sweep particle, redstone dust, drowned shoot sound. */
    private void impact(LivingEntity t, GalewingConfig c) {
        try {
            World world = t.getWorld();
            Location at = t.getLocation();
            world.spawnParticle(particle(c.effects().impactParticle(), Particle.SWEEP_ATTACK),
                    at.clone().add(0, 1.5, 0), 5, 0.2, 0.2, 0.2, 0.1);
            world.spawnParticle(Particle.ITEM, at.clone().add(0, 1.0, 0),
                    100, 0.2, 1.0, 0.2, 0.1, ItemStack.of(Material.REDSTONE));
            world.playSound(at,
                    sound(c.effects().impactSound(), Sound.ENTITY_DROWNED_SHOOT), 1f, 1f);
        } catch (Exception ex) {
            plugin.getLogger().log(Level.WARNING, "Galewing effect failed", ex);
        }
    }

    /**
     * Particle trail along the bullet's actual flight path.
     *
     * <p>Called every tick from {@link #tickHunt} with the <b>bullet</b> position (not the stand —
     * the stand is dropped by {@link #HUNT_STAND_DROP} and lifted again by
     * {@code huntStandSpot} next to terrain). The previous mark is joined to the new one with
     * {@code ceil(distance / spacing)} evenly spread particles, so the trail is continuous instead
     * of one clump per tick. A segment longer than {@link #TRAIL_MAX_SEGMENT} (teleport, respawn)
     * emits at the end point only.
     */
    private void trail(Swarm s, Location at, GalewingConfig c) {
        if (at == null || at.getWorld() == null) {
            return;
        }
        Location prev = s.lastTrail;
        if (prev == null || prev.getWorld() != at.getWorld()
                || prev.distanceSquared(at) > TRAIL_MAX_SEGMENT * TRAIL_MAX_SEGMENT) {
            emitTrail(at, c);
            s.lastTrail = at.clone();
            return;
        }
        int points = (int) Math.ceil(prev.distance(at) / c.trail().spacing());
        if (points < 1) {
            // distance() == 0 (bullet standing still): still emit one particle, and never divide by zero.
            points = 1;
        }
        Vector step = at.toVector().subtract(prev.toVector()).multiply(1.0 / points);
        Location cursor = prev.clone();
        for (int i = 0; i < points; i++) {
            cursor.add(step);
            emitTrail(cursor, c);
        }
        s.lastTrail = at.clone();
    }

    private void emitTrail(Location at, GalewingConfig c) {
        try {
            double spread = c.trail().spread();
            at.getWorld().spawnParticle(particle(c.effects().trailParticle(), Particle.END_ROD),
                    at, 1, spread, spread, spread, 0.0);
        } catch (Exception ignored) {
            // The trail is decoration.
        }
    }

    /** Launch sound: only when the blade starts flying, not on every strike. */
    private void playLaunchSounds(World world, Location at, GalewingConfig c) {
        try {
            for (String name : c.effects().launchSounds()) {
                world.playSound(at, sound(name, Sound.ENTITY_DROWNED_SHOOT), 1f, 2f);
            }
        } catch (Exception ignored) {
            // Sound is decoration.
        }
    }

    private static void farewell(World world, Location at) {
        try {
            for (int i = 0; i < 3; i++) {
                world.playSound(at, Sound.ENTITY_ENDER_EYE_DEATH, 1f, 1f);
            }
            world.spawnParticle(Particle.END_ROD, at, 200, 0.0, 0.0, 0.0, 0.1);
        } catch (Exception ignored) {
            // Sound and particles are decoration.
        }
    }

    /**
     * Deals damage once per strike, inside {@link DamageGuard}.
     *
     * <p>The guard exists to stop <b>recursion</b>: a blade hit raises a new
     * {@code EntityDamageByEntityEvent}, and without the guard the attack listener would read it as
     * a player's melee hit, run the owner's attack enchantments — including this one — and summon a
     * second swarm from a swing nobody made.
     */
    void strike(Player p, LivingEntity t, double damage) {
        DamageGuard.runGuarded(() -> t.damage(damage, p));
    }

    // ------------------------------------------------------------------ lifecycle

    public void onQuit(Player p) {
        end(p.getUniqueId(), false, false);
    }

    public void onDeath(Player p) {
        end(p.getUniqueId(), false, false);
    }

    /**
     * Strike damage: the sword's real attack damage plus Sharpness, then multiplied by
     * {@code combat.damage-scale}.
     *
     * <p>No event reading, no crit/Strength/potion — the same formula a plain sword swing would not
     * give you.
     */
    static double computeDamage(ItemStack sword, GalewingConfig c) {
        double dmg = attackDamage(sword, c);
        Enchantment sharp = sharpness();
        if (sharp != null) {
            int lvl = sword.getEnchantmentLevel(sharp);
            if (lvl > 0) {
                dmg += 1.0 + 0.5 * (lvl - 1);
            }
        }
        return dmg * c.combat().damageScale();
    }

    /**
     * Real attack damage of {@code stack} held in the main hand: the configured player base plus
     * every {@code ATTACK_DAMAGE} {@code ADD_NUMBER} modifier on the item, read from the item's own
     * data component. Only when the item carries no such component does it fall back to the
     * {@link Material} default modifier.
     */
    static double attackDamage(ItemStack stack, GalewingConfig c) {
        double base = c.combat().playerBaseAttackDamage();
        if (stack == null || stack.isEmpty()) {
            return base;
        }
        double sum = 0.0;
        var component = stack.getData(
                io.papermc.paper.datacomponent.DataComponentTypes.ATTRIBUTE_MODIFIERS);
        if (component != null) {
            for (var entry : component.modifiers()) {
                if (isMainhandAttackDamage(entry.attribute(), entry.modifier(), entry.getGroup())) {
                    sum += entry.modifier().getAmount();
                }
            }
        } else {
            Material type = stack.getType();
            if (type.isItem()) {
                for (var entry : type.getDefaultAttributeModifiers(EquipmentSlot.HAND).entries()) {
                    if (isMainhandAttackDamage(entry.getKey(), entry.getValue(),
                            entry.getValue().getSlotGroup())) {
                        sum += entry.getValue().getAmount();
                    }
                }
            }
        }
        return base + sum;
    }

    private static boolean isMainhandAttackDamage(
            Attribute attribute, AttributeModifier modifier, EquipmentSlotGroup group) {
        return Attribute.ATTACK_DAMAGE.equals(attribute)
                && modifier.getOperation() == AttributeModifier.Operation.ADD_NUMBER
                && group.test(EquipmentSlot.HAND);
    }

    /** Sharpness, or {@code null} if the registry is not ready. */
    private static Enchantment sharpness() {
        try {
            return RegistryAccess.registryAccess()
                    .getRegistry(RegistryKey.ENCHANTMENT)
                    .get(NamespacedKey.minecraft("sharpness"));
        } catch (Exception ex) {
            return null;
        }
    }

    /**
     * Whether the item is a Galewing blade.
     *
     * <p>Reads the persistent data container and nothing else. Deliberately independent of the
     * enchantment registry: on the first start after installing, the datapack has not been read yet,
     * so the enchantment does not exist. Reading the registry there would answer {@code false}
     * silently and the blade would do nothing with no log line anywhere.
     */
    boolean carriesEnchant(ItemStack stack) {
        if (stack == null || stack.isEmpty() || !stack.hasItemMeta()) {
            return false;
        }
        try {
            ItemMeta meta = stack.getItemMeta();
            if (meta == null) {
                return false;
            }
            return meta.getPersistentDataContainer().has(bladeKey, PersistentDataType.BYTE);
        } catch (Exception ex) {
            return false;
        }
    }

    // ------------------------------------------------------------------ cleanup

    /**
     * Ends one swarm: bullet → stand → entry, then the sword.
     *
     * @param expired {@code true} when the lifetime ran out — play the farewell effect
     */
    private void end(UUID user, boolean expired) {
        end(user, expired, true);
    }

    /**
     * @param returnSword {@code false} when the player just died or quit: the inventory is about to
     *                    be dropped or saved, so the PDC keeps the sword and it is returned on
     *                    login or respawn
     */
    private void end(UUID user, boolean expired, boolean returnSword) {
        Swarm s = active.get(user);
        if (s == null) {
            return;
        }
        Location farewellAt = null;
        World farewellWorld = null;
        ArmorStand stand = asStand(s.standId == null ? null : entities.apply(s.standId));
        if (stand != null) {
            farewellAt = stand.getLocation();
            farewellWorld = stand.getWorld();
        }
        removeBullet(s);
        removeStand(s, "of " + user);
        // The swarm is dropped from `active` just below, which takes the map with it; clearing here
        // makes the intent explicit and covers a future refactor that keeps the Swarm around.
        s.detourRetryAt.clear();
        active.remove(user);
        if (returnSword) {
            Player owner = players.apply(user);
            if (owner != null && owner.isOnline()) {
                returnStoredSword(owner);
            }
        }
        if (expired && farewellAt != null) {
            farewell(farewellWorld, farewellAt);
        }
        plugin.getLogger().info("[galewing] end player=" + user + " expired=" + expired
                + " returned=" + returnSword + " phased=" + s.phasedHits);
    }

    private void removeStand(Swarm s, String who) {
        if (s.standId == null) {
            return;
        }
        try {
            Entity d = entities.apply(s.standId);
            if (d != null) {
                d.remove();
            }
        } catch (Exception ex) {
            plugin.getLogger().log(Level.WARNING,
                    "Galewing: could not remove the ArmorStand " + s.standId + " " + who, ex);
        }
    }

    /**
     * Cleans up bullets and stands left behind when the plugin shuts down, and returns the sword to
     * every player still online.
     *
     * <p>Called from {@code onDisable}: a plugin that stops mid-flight must not leave a stand holding
     * a sword nobody can get back, and must not strand the original in a PDC with no plugin left to
     * read it.
     */
    public void cleanup() {
        for (Swarm s : List.copyOf(active.values())) {
            removeBullet(s);
            removeStand(s, "(cleanup)");
            try {
                Player owner = players.apply(s.user);
                if (owner != null && owner.isOnline()) {
                    returnStoredSword(owner);
                }
            } catch (Exception ex) {
                plugin.getLogger().log(Level.WARNING,
                        "Galewing: could not return the sword during cleanup for " + s.user, ex);
            }
        }
        active.clear();
        bulletOwners.clear();
    }

    /** Number of swarms in flight; used by logs. */
    public int activeCount() {
        return active.size();
    }

    // ------------------------------------------------------------------ cosmetic name resolution

    /**
     * Resolves a configured particle name, once.
     *
     * <p>{@code Particle} is a plain Java enum, so {@code valueOf} works with no registry. An
     * unknown name warns once and falls back, because a typo in a particle name must not stop the
     * blade from flying.
     */
    private Particle particle(String name, Particle fallback) {
        Particle cached = particleCache.get(name);
        if (cached != null) {
            return cached;
        }
        try {
            Particle p = Particle.valueOf(name);
            particleCache.put(name, p);
            return p;
        } catch (RuntimeException ex) {
            if (warnedCosmetics.add("particle:" + name)) {
                plugin.getLogger().warning("effects: unknown particle '" + name
                        + "' — using " + fallback.getKey());
            }
            particleCache.put(name, fallback);
            return fallback;
        }
    }

    /**
     * Resolves a configured sound name, once.
     *
     * <p>{@code Sound} is an {@code OldEnum} whose {@code valueOf} and {@code key} are both marked for
     * removal, so the name is translated to its registry key — upper snake case to dotted lower case,
     * which is exactly how Bukkit derives the two — and looked up in the sound registry. An unknown
     * name warns once and falls back; sound is decoration and must never stop the blade from flying.
     */
    private Sound sound(String name, Sound fallback) {
        Sound cached = soundCache.get(name);
        if (cached != null) {
            return cached;
        }
        try {
            Sound found = RegistryAccess.registryAccess()
                    .getRegistry(RegistryKey.SOUND_EVENT)
                    .get(NamespacedKey.minecraft(
                            name.toLowerCase(Locale.ROOT).replace('_', '.')));
            if (found != null) {
                soundCache.put(name, found);
                return found;
            }
        } catch (Exception ignored) {
            // Registry not reachable: fall through to the fallback below.
        }
        if (warnedCosmetics.add("sound:" + name)) {
            plugin.getLogger().warning("effects: unknown sound '" + name
                    + "' — using the default");
        }
        soundCache.put(name, fallback);
        return fallback;
    }

    private static ShulkerBullet asBullet(Entity e) {
        return e instanceof ShulkerBullet bullet ? bullet : null;
    }

    private static ArmorStand asStand(Entity e) {
        return e instanceof ArmorStand stand ? stand : null;
    }

    private static String fmt(Location at) {
        return at == null ? "null"
                : String.format(Locale.ROOT, "%.1f,%.1f,%.1f",
                        at.getX(), at.getY(), at.getZ());
    }
}
