package com.yassernull.robiangameturbo.screen;

import android.view.MotionEvent;

import java.util.HashMap;
import java.util.Map;

/**
 * The game's swipe multiplier (VIRTUAL_TOUCH_SENSITIVITY) for one window's gestures, the same in
 * every environment. Fingers on the right half move faster or slower; the left half stays neutral
 * for movement controls, and two fingers on the right half are a pinch, left as they are.
 */
public final class TouchSensitivity {
    public static final String KEY = "VIRTUAL_TOUCH_SENSITIVITY";

    private final Map<Integer, PointerState> pointers = new HashMap<>();
    private float gestureScale = 1f;

    /** The profile's value as an adjustment from -5 to 10; 0 keeps the touch speed. */
    public static int adjustment(String value) {
        if (value == null) return 0;
        try {
            return Math.max(-5, Math.min(10, Integer.parseInt(value.trim())));
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    /**
     * The event to dispatch for {@code event}: a new one, which the caller recycles after
     * dispatching it, or null to dispatch {@code event} as it is. Call {@link #done} after each
     * dispatch. {@code adjustment} is read at a gesture's first touch; {@code width} is the
     * window's width in pixels.
     */
    public MotionEvent adjust(MotionEvent event, int adjustment, int width) {
        return adjust(event, adjustment, width, 1f);
    }

    /**
     * As {@link #adjust(MotionEvent, int, int)}, with the right half's swipes also multiplied by
     * {@code speed}, read at a gesture's first touch: on a separate screen smaller than the view the
     * game sees each swipe that much shorter. 1 keeps them.
     */
    public MotionEvent adjust(MotionEvent event, int adjustment, int width, float speed) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            pointers.clear();
            gestureScale = gestureScale(adjustment, speed);
            addPointer(event, event.getActionIndex());
            updatePointerScales(event, width);
        } else if (action == MotionEvent.ACTION_POINTER_DOWN) {
            addPointer(event, event.getActionIndex());
        }
        boolean scalesChanged =
                action == MotionEvent.ACTION_POINTER_DOWN && updatePointerScales(event, width);
        boolean transform =
                hasScaledPointer(event)
                                && (action == MotionEvent.ACTION_MOVE
                                        || action == MotionEvent.ACTION_POINTER_DOWN
                                        || action == MotionEvent.ACTION_POINTER_UP
                                        || action == MotionEvent.ACTION_UP
                                        || action == MotionEvent.ACTION_CANCEL)
                        || scalesChanged;
        return transform ? transformPointers(event) : null;
    }

    /** After {@code event} was dispatched: a finger that lifted leaves the gesture. */
    public void done(MotionEvent event, int width) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_POINTER_UP) {
            pointers.remove(event.getPointerId(event.getActionIndex()));
            updatePointerScales(event, width);
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            pointers.clear();
        }
    }

    public float gestureScale() {
        return gestureScale;
    }

    /** The right half's swipe multiplier for {@code adjustment} and a further {@code speed}. */
    public static float gestureScale(int adjustment, float speed) {
        return (1f + adjustment / 10f) * (speed > 0f ? speed : 1f);
    }

    private void addPointer(MotionEvent event, int index) {
        pointers.put(
                event.getPointerId(index),
                new PointerState(event.getX(index), event.getY(index), 1f));
    }

    /**
     * Keeps the left half neutral for movement controls. If two or more fingers are on the right
     * half, treat them as a pinch and leave the complete gesture unchanged. Re-anchoring at the
     * current transformed position makes mode changes continuous.
     */
    private boolean updatePointerScales(MotionEvent event, int width) {
        float midpoint = width * .5f;
        int rightSidePointers = 0;
        for (PointerState pointer : pointers.values()) {
            if (pointer.anchorX >= midpoint) rightSidePointers++;
        }
        boolean pinch = rightSidePointers > 1;
        boolean changed = false;
        for (int index = 0; index < event.getPointerCount(); index++) {
            PointerState pointer = pointers.get(event.getPointerId(index));
            if (pointer == null) continue;
            float sensitivity = !pinch && pointer.anchorX >= midpoint ? gestureScale : 1f;
            changed |= pointer.sensitivity != sensitivity;
            pointer.reanchor(event.getX(index), event.getY(index), sensitivity);
        }
        return changed;
    }

    private boolean hasScaledPointer(MotionEvent event) {
        for (int index = 0; index < event.getPointerCount(); index++) {
            PointerState pointer = pointers.get(event.getPointerId(index));
            if (pointer != null && pointer.sensitivity != 1f) return true;
        }
        return false;
    }

    private MotionEvent transformPointers(MotionEvent event) {
        int count = event.getPointerCount();
        MotionEvent.PointerProperties[] properties = new MotionEvent.PointerProperties[count];
        for (int index = 0; index < count; index++) {
            properties[index] = new MotionEvent.PointerProperties();
            event.getPointerProperties(index, properties[index]);
        }
        int historySize = event.getHistorySize();
        long firstEventTime =
                historySize == 0 ? event.getEventTime() : event.getHistoricalEventTime(0);
        MotionEvent adjusted =
                MotionEvent.obtain(
                        event.getDownTime(),
                        firstEventTime,
                        event.getAction(),
                        count,
                        properties,
                        pointerCoords(event, properties, historySize == 0 ? -1 : 0),
                        event.getMetaState(),
                        event.getButtonState(),
                        event.getXPrecision(),
                        event.getYPrecision(),
                        event.getDeviceId(),
                        event.getEdgeFlags(),
                        event.getSource(),
                        event.getFlags());
        for (int history = 1; history < historySize; history++) {
            adjusted.addBatch(
                    event.getHistoricalEventTime(history),
                    pointerCoords(event, properties, history),
                    event.getMetaState());
        }
        if (historySize > 0) {
            adjusted.addBatch(
                    event.getEventTime(),
                    pointerCoords(event, properties, -1),
                    event.getMetaState());
        }
        return adjusted;
    }

    private MotionEvent.PointerCoords[] pointerCoords(
            MotionEvent event, MotionEvent.PointerProperties[] properties, int history) {
        MotionEvent.PointerCoords[] coordinates = new MotionEvent.PointerCoords[properties.length];
        for (int index = 0; index < properties.length; index++) {
            MotionEvent.PointerCoords coords = new MotionEvent.PointerCoords();
            if (history < 0) event.getPointerCoords(index, coords);
            else event.getHistoricalPointerCoords(index, history, coords);
            PointerState pointer = pointers.get(properties[index].id);
            if (pointer != null && pointer.sensitivity != 1f) {
                coords.x = pointer.transformedX(coords.x);
                coords.y = pointer.transformedY(coords.y);
            }
            coordinates[index] = coords;
        }
        return coordinates;
    }

    private static final class PointerState {
        float anchorX, anchorY, outputAnchorX, outputAnchorY, sensitivity;

        PointerState(float x, float y, float sensitivity) {
            anchorX = outputAnchorX = x;
            anchorY = outputAnchorY = y;
            this.sensitivity = sensitivity;
        }

        void reanchor(float x, float y, float newSensitivity) {
            outputAnchorX = transformedX(x);
            outputAnchorY = transformedY(y);
            anchorX = x;
            anchorY = y;
            sensitivity = newSensitivity;
        }

        float transformedX(float x) {
            return outputAnchorX + (x - anchorX) * sensitivity;
        }

        float transformedY(float y) {
            return outputAnchorY + (y - anchorY) * sensitivity;
        }
    }
}
