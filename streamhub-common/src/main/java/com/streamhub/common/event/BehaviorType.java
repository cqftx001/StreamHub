package com.streamhub.common.event;

/** Viewing behaviour reported by the client; feeds the hot score (flow ②). */
public enum BehaviorType {
    /** Playback started. */
    PLAY,
    /** Watched to the end. */
    FINISH,
    /** How long the video stayed on screen; see {@link BehaviorEvent#dwellMillis()}. */
    DWELL
}
