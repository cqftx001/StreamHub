package com.streamhub.common.port;

/**
 * The one write that crosses modules in flow ①: finishing a PUSH → PULL upgrade. Implemented by the user
 * module, which owns {@code user_stat}; called by the worker only after every follower's pull list holds
 * the author (so the switch can duplicate posts but never drop them).
 */
public interface CreatorUpgradeCommand {

    /**
     * Switches the author to PULL if an upgrade was requested and the author is still PUSH. Idempotent:
     * returns {@code true} only for the call that changed the mode. Never switches back (C1).
     */
    boolean completeUpgrade(long authorId);
}
