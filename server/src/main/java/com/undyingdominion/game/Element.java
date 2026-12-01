package com.undyingdominion.game;

/**
 * What a hit is made of. A unit type can be immune to some elements (takes nothing) and resist others
 * (takes half); see docs/design/elements.md §3 for where this sits in the damage order.
 */
public enum Element { PHYSICAL, FIRE, ICE, LIGHTNING, WIND, HOLY }
