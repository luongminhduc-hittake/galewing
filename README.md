[English](README.md) | [Tiếng Việt](README.vi.md)

# Galewing

A sword enchantment that leaves your hand and hunts.

![Galewing in action — the enchanted blade leaves the player's hand and hunts down mobs](docs/demo.gif)

[Watch the full 1080p clip](https://github.com/luongminhduc-hittake/galewing/releases/download/v1.0.0/galewing-demo-1080p.mp4)

Galewing turns a normal swing into a summon. The sword lifts out of your hand, flies at the nearest
enemy on its own, weaves around walls, and cuts. It comes back when the hunt is over.

---

## Features

- **The sword leaves your hand.** An invisible stand carries your actual sword — the same item, with
  its enchantments and name — and flies it at the target.
- **It finds a way around obstacles.** When the straight line is blocked, the blade sweeps seven
  alternative directions and follows the best one, instead of stopping at the first wall.
- **It passes through mobs that are not the target.** Only the locked target takes damage; everything
  in between is flown through untouched.
- **The trail is continuous.** Particles are spread along the flown segment, including the jump
  between one target and the next, so the path reads as one line instead of separate clumps.
- **Targets rotate.** The blade cycles through nearby enemies rather than hammering the closest one,
  and a sole target is hit until it dies.
- **No activation cooldown.** The only limit is one swarm per player, so you cannot stack two.
- **The sword is never lost.** The original is stored in your persistent data the moment it leaves
  your hand, and returned when the swarm ends, on login, on respawn, and when the plugin shuts down.

## Installation

1. Drop `Galewing-1.0.0.jar` into your server's `plugins/` folder.
2. Start the server.
3. **Restart the server once after installing.** The enchantment is registered by a datapack, which
   Minecraft reads at world load. `/reload` is not enough.

Galewing writes its datapack automatically to `<world>/datapacks/galewing/`. You do not have to enable
anything in `server.properties`, and you do not have to run `/datapack`.

Requires Paper (or a Paper fork such as Leaf) **26.3+** and Java 25.

Between the first start and the restart the sword already works: a blade given with `/galewing give`
cuts as soon as it is in your hand. The enchantment line in the tooltip and the entry in the
enchanting table appear once the datapack has been read, that is, after the restart.

## Getting the enchantment

| Where | How |
|---|---|
| Command | `/galewing give <player>` gives a Galewing sword |
| Command | `/galewing book <player>` gives an enchanted book |
| Enchanting table | the enchantment is in `#minecraft:in_enchanting_table`, at level 25–45 |
| Loot, trades | the enchantment is in the vanilla loot and trade tags |

## Commands

| Command | Permission | What it does |
|---|---|---|
| `/galewing give <player>` | `galewing.admin` | Give a Galewing sword |
| `/galewing book <player>` | `galewing.admin` | Give an enchanted book of Galewing |
| `/galewing reload` | `galewing.admin` | Reload `config.yml` and the language file |

`galewing.admin` defaults to operators. A player without it gets a refusal message, not silence.

## Configuration

Everything that changes how the blade feels is in `config.yml`:

| Key | Default | What it controls |
|---|---|---|
| `language` | `en` | Message language. Bundled: `en`, `vi` |
| `enchant.display-name` | `Galewing` | Name in the table, on the item, in messages |
| `combat.windup-ticks` | `30` | Ticks the blade hovers before the first launch |
| `combat.lifetime-ticks` | `600` | Ticks the swarm exists |
| `combat.strike-cooldown-ticks` | `5` | Minimum ticks between two blade hits |
| `combat.damage-scale` | `0.5` | Multiplier on the sword's own damage |
| `combat.player-base-attack-damage` | `1.0` | Base attack damage before the sword's modifier |
| `targeting.radius` | `16.0` | Pickup radius, and the leash of the current target |
| `targeting.rotation-refresh-ticks` | `20` | Ticks between rebuilds of the target list |
| `targeting.detour-retry-ticks` | `10` | Retry delay for a target whose path just failed |
| `flight.speed` | `1.6` | Nominal blocks per tick |
| `flight.path-recompute-ticks` | `5` | Ticks between direction sweeps |
| `flight.no-progress-ticks` | `20` | Ticks without closing distance before sweeping again |
| `trail.spacing` | `0.35` | Blocks between trail particles |
| `trail.jump-min` | `1.0` | Segments shorter than this are not drawn |
| `trail.jump-max-points` | `92` | Hard cap on particles per segment |
| `trail.spread` | `0.03` | Random offset per particle |
| `effects.trail-particle` | `END_ROD` | Trail particle |
| `effects.impact-particle` | `SWEEP_ATTACK` | Strike particle |
| `effects.impact-sound` | `ENTITY_DROWNED_SHOOT` | Strike sound |
| `effects.launch-sounds` | beacon/deactivate, drowned shoot, table use ×3 | Launch sounds |

Every value is validated when the file is read. A value outside its range is clamped to the nearest
valid one and a warning names the key, the value read and the value used. A syntax error is the only
case that rejects the file: the configuration already in force keeps running and `/galewing reload`
reports the error.

Apply changes with `/galewing reload`. A swarm already in flight keeps the damage and lifetime it
started with; trail density, speed and targeting values take effect immediately.

## Changing the language

Messages ship in `lang/en.yml` and `lang/vi.yml`. To switch:

1. Set `language: vi` in `config.yml`.
2. Run `/galewing reload`.

A key missing from the selected language falls back to English, so a partial translation is never
visible as a raw key. To add a language, put a file in the jar's `lang/` folder with the same keys as
`en.yml` and set `language` to its name.

## Building

```bash
./gradlew build
```

The jar lands in `build/libs/Galewing-1.0.0.jar`. A tagged push builds it on GitHub Actions and
attaches it to the release.

## License

MIT — see [LICENSE](LICENSE). Author: hittake.
