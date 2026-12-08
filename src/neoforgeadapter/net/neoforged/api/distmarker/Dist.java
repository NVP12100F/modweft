package net.neoforged.api.distmarker;

/**
 * Minimal Dist stub for the metadata-only FML adapter.
 *
 * <p>NeoForge normally gets this enum from the patched game jar, which the
 * installer produces.  The metadata probe does not launch the game, so it
 * supplies the same two constants locally.  This class is never used for
 * runtime side filtering; Phase 3/4 must replace it with the real patched
 * class when the game class source becomes available.
 */
public enum Dist {
    CLIENT,
    DEDICATED_SERVER
}
