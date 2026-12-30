package com.audiopile.app.playback;

/** Converts cover art-relative drags into axis-locked transport or precise volume changes. */
public final class PlaybackGesture {
    public enum Transport { NONE, PREVIOUS, NEXT }
    public record Geometry(float height, float touchSlop, float swipeDistance) {}
    public record Volume(int current, int minimum, int maximum) {}

    private enum Axis { UNDECIDED, HORIZONTAL, VERTICAL }
    private final float startX;
    private final float startY;
    private final Geometry geometry;
    private final Volume volume;
    private Axis axis = Axis.UNDECIDED;

    public PlaybackGesture(float startX, float startY, Geometry geometry, Volume volume) {
        this.startX = startX;
        this.startY = startY;
        this.geometry = geometry;
        this.volume = volume;
    }

    /** Map vertical travel to discrete system-volume steps relative to the starting level.
     * A full cover-height drag spans the volume range; horizontal drags return no volume update.
     */
    public int volumeAt(float x, float y) {
        lockAxis(x, y);
        if (axis != Axis.VERTICAL || volume.maximum() <= volume.minimum()) return -1;
        int delta = Math.round((startY - y) * (volume.maximum() - volume.minimum())
                / Math.max(1, geometry.height()));
        return Math.max(volume.minimum(), Math.min(volume.maximum(), volume.current() + delta));
    }

    /** Skip one track only when a released horizontal drag crosses the deliberate-swipe threshold.
     * Vertical drags stay volume-only even if the pointer later moves sideways.
     */
    public Transport release(float x, float y) {
        lockAxis(x, y);
        if (axis != Axis.HORIZONTAL || Math.abs(x - startX) < geometry.swipeDistance()) return Transport.NONE;
        return x < startX ? Transport.PREVIOUS : Transport.NEXT;
    }

    /** Horizontal travel from the start point once the drag is locked horizontal, otherwise zero.
     * Lets the cover art follow the finger only for transport swipes.
     */
    public float horizontalOffset(float x, float y) {
        lockAxis(x, y);
        return axis == Axis.HORIZONTAL ? x - startX : 0f;
    }

    /** Whether the current horizontal travel would skip a track if released now. */
    public boolean pastSwipeThreshold(float x, float y) {
        return Math.abs(horizontalOffset(x, y)) >= geometry.swipeDistance();
    }

    public boolean isTap() { return axis == Axis.UNDECIDED; }

    private void lockAxis(float x, float y) {
        if (axis != Axis.UNDECIDED) return;
        float dx = Math.abs(x - startX);
        float dy = Math.abs(y - startY);
        if (Math.max(dx, dy) > geometry.touchSlop()) axis = dx > dy ? Axis.HORIZONTAL : Axis.VERTICAL;
    }
}
