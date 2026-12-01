package com.undyingdominion.game;

/**
 * One unit's guard duty (docs/design/bodyguards.md §3): it screens the commander {@code commanderId} from
 * the attacker {@code attackerId}, from its place {@code slot} in the line, until {@code untilTick}.
 * Lives only in the engine: not saved, not on the wire.
 */
record Guard(int commanderId, int attackerId, int slot, long untilTick) {
}
