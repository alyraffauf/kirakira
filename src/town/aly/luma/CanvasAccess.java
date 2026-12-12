package town.aly.luma;

import static android.view.accessibility.AccessibilityEvent.*;
import static android.view.accessibility.AccessibilityNodeInfo.*;

import android.graphics.Rect;
import android.os.Bundle;
import android.view.MotionEvent;
import android.view.View;
import android.view.accessibility.*;
import android.widget.Button;
import android.widget.SeekBar;
import android.widget.TextView;

import java.util.*;
import java.util.function.*;

/**
 * Virtual controls for a canvas. Build only the current page, and only on accessibility queries.
 */
final class CanvasAccess extends AccessibilityNodeProvider {
    private final View host;
    private final float width, height;
    private final AccessibilityManager manager;
    private final Consumer<CanvasAccess> populate;
    private final Map<Integer, Control> controls = new LinkedHashMap<>();
    private final Map<String, Integer> ids = new HashMap<>();
    private int nextId, focused = HOST_VIEW_ID, hovered = HOST_VIEW_ID;
    private boolean dirty = true;
    private int measuredWidth, measuredHeight;
    private IntConsumer scroll;

    CanvasAccess(View host, float width, float height, Consumer<CanvasAccess> populate) {
        this.host = host;
        this.width = width;
        this.height = height;
        this.populate = populate;
        manager = host.getContext().getSystemService(AccessibilityManager.class);
        host.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
    }

    static String label(Entry item) {
        String kind =
                item.folder()
                        ? "folder, " + item.count + (item.count == 1 ? " title" : " titles")
                        : item.rom == null ? "app" : item.system.title;
        return item.title + ", " + kind + (item.favorite ? ", favorite" : "");
    }

    static final class Control {
        private final String label;
        private Supplier<String> liveLabel;
        final Rect bounds;
        final Runnable click;
        boolean selected;
        String holdLabel;
        Runnable hold, preview;
        String extraLabel;
        Runnable extra;
        IntConsumer adjust;
        int minimum, progress;

        Control(String label, Rect bounds, Runnable click) {
            this.label = label;
            this.bounds = bounds;
            this.click = click;
        }

        void liveLabel(Supplier<String> text) {
            liveLabel = text;
        }

        String label() {
            return liveLabel == null ? label : liveLabel.get();
        }

        Control selected(boolean value) {
            selected = value;
            return this;
        }

        Control hold(String label, Runnable action) {
            holdLabel = label;
            hold = action;
            return this;
        }

        Control preview(Runnable action) {
            preview = action;
            return this;
        }

        Control extra(String label, Runnable action) {
            extraLabel = label;
            extra = action;
            return this;
        }

        void slider(int minimum, int percent, IntConsumer action) {
            this.minimum = Math.min(minimum, percent);
            progress = percent;
            adjust = action;
        }

        String role() {
            if (adjust != null) return SeekBar.class.getName();
            return click == null ? TextView.class.getName() : Button.class.getName();
        }
    }

    Control add(String key, String label, float l, float t, float r, float b, Runnable click) {
        float sx = host.getWidth() / width, sy = host.getHeight() / height;
        Rect bounds =
                new Rect(
                        Math.round(l * sx),
                        Math.round(t * sy),
                        Math.round(r * sx),
                        Math.round(b * sy));
        Control child = new Control(label, bounds, click);
        if (bounds.intersect(0, 0, host.getWidth(), host.getHeight())) {
            int id = ids.computeIfAbsent(key, ignored -> ++nextId);
            controls.put(id, child);
        }
        return child;
    }

    void pages(IntConsumer changePage) {
        scroll = changePage;
    }

    void changed() {
        dirty = true;
        if (host.isAttachedToWindow() && manager.isEnabled()) {
            if (focused != HOST_VIEW_ID || hovered != HOST_VIEW_ID) update();
            event(HOST_VIEW_ID, TYPE_WINDOW_CONTENT_CHANGED);
        }
    }

    void announceSelection() {
        if (!exploring() || !host.isShown()) return;
        update();
        for (var row : controls.entrySet())
            if (row.getValue().selected) {
                event(row.getKey(), TYPE_VIEW_SELECTED);
                break;
            }
    }

    boolean exploring() {
        return manager.isTouchExplorationEnabled();
    }

    private void update() {
        if (!dirty && measuredWidth == host.getWidth() && measuredHeight == host.getHeight())
            return;
        dirty = false;
        measuredWidth = host.getWidth();
        measuredHeight = host.getHeight();
        Control previousFocus = controls.get(focused);
        Control previousHover = controls.get(hovered);
        controls.clear();
        scroll = null;
        populate.accept(this);
        // IDs survive a reorder but are never reused for a different game under a stale action.
        ids.values().retainAll(controls.keySet());
        if (focused != HOST_VIEW_ID && !controls.containsKey(focused)) {
            int id = focused;
            focused = HOST_VIEW_ID;
            event(id, TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED, previousFocus);
        }
        if (hovered != HOST_VIEW_ID && !controls.containsKey(hovered)) {
            event(hovered, TYPE_VIEW_HOVER_EXIT, previousHover);
            hovered = HOST_VIEW_ID;
        }
    }

    // Custom actions use non-framework IDs so services can include them by name in Actions.
    private static final int EXTRA = 0x7f010001, PREVIEW = 0x7f010002;

    @Override
    @SuppressWarnings("deprecation") // Parent-relative bounds for older clients.
    public AccessibilityNodeInfo createAccessibilityNodeInfo(int id) {
        if (!host.isShown() || host.getWidth() <= 0 || host.getHeight() <= 0) return null;
        update();
        if (id == HOST_VIEW_ID) {
            AccessibilityNodeInfo root = new AccessibilityNodeInfo(host);
            host.onInitializeAccessibilityNodeInfo(root);
            for (int child : controls.keySet()) root.addChild(host, child);
            if (scroll != null) {
                root.setScrollable(true);
                root.addAction(AccessibilityAction.ACTION_SCROLL_FORWARD);
                root.addAction(AccessibilityAction.ACTION_SCROLL_BACKWARD);
            }
            return root;
        }
        Control c = controls.get(id);
        if (c == null) return null;
        AccessibilityNodeInfo info = new AccessibilityNodeInfo(host, id);
        info.setParent(host);
        info.setPackageName(host.getContext().getPackageName());
        info.setClassName(c.role());
        info.setContentDescription(c.label());
        info.setEnabled(true);
        info.setImportantForAccessibility(true);
        info.setScreenReaderFocusable(true);
        info.setSelected(c.selected);
        info.setVisibleToUser(true);
        info.setAccessibilityFocused(id == focused);
        info.addAction(
                id == focused
                        ? AccessibilityAction.ACTION_CLEAR_ACCESSIBILITY_FOCUS
                        : AccessibilityAction.ACTION_ACCESSIBILITY_FOCUS);
        int[] origin = new int[2];
        host.getLocationOnScreen(origin);
        Rect screen = new Rect(c.bounds);
        screen.offset(origin[0], origin[1]);
        info.setBoundsInParent(c.bounds);
        info.setBoundsInScreen(screen);
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            host.getLocationInWindow(origin);
            screen.set(c.bounds);
            screen.offset(origin[0], origin[1]);
            info.setBoundsInWindow(screen);
        }
        if (c.click != null) {
            info.setClickable(true);
            info.addAction(AccessibilityAction.ACTION_CLICK);
        }
        if (c.hold != null) {
            info.setLongClickable(true);
            info.addAction(new AccessibilityAction(ACTION_LONG_CLICK, c.holdLabel));
        }
        if (c.preview != null) {
            info.addAction(AccessibilityAction.ACTION_SELECT);
            info.addAction(new AccessibilityAction(PREVIEW, "Preview"));
        }
        if (c.extra != null) info.addAction(new AccessibilityAction(EXTRA, c.extraLabel));
        if (c.adjust != null) {
            info.setRangeInfo(new RangeInfo(RangeInfo.RANGE_TYPE_INT, c.minimum, 100, c.progress));
            info.setScrollable(true);
            info.addAction(AccessibilityAction.ACTION_SET_PROGRESS);
            if (c.progress < 100) info.addAction(AccessibilityAction.ACTION_SCROLL_FORWARD);
            if (c.progress > c.minimum) info.addAction(AccessibilityAction.ACTION_SCROLL_BACKWARD);
        }
        return info;
    }

    @Override
    public AccessibilityNodeInfo findFocus(int type) {
        update();
        return type == FOCUS_ACCESSIBILITY && focused != HOST_VIEW_ID
                ? createAccessibilityNodeInfo(focused)
                : null;
    }

    @Override
    public List<AccessibilityNodeInfo> findAccessibilityNodeInfosByText(String text, int id) {
        update();
        List<AccessibilityNodeInfo> found = new ArrayList<>();
        for (var row : controls.entrySet()) {
            if (id != HOST_VIEW_ID && id != row.getKey()) continue;
            if (row.getValue()
                    .label()
                    .toLowerCase(Locale.ROOT)
                    .contains(text.toLowerCase(Locale.ROOT))) {
                AccessibilityNodeInfo info = createAccessibilityNodeInfo(row.getKey());
                if (info != null) found.add(info);
            }
        }
        return found;
    }

    @Override
    public boolean performAction(int id, int action, Bundle args) {
        if (!host.isShown()) return false;
        update();
        int direction =
                action == ACTION_SCROLL_FORWARD ? 1 : action == ACTION_SCROLL_BACKWARD ? -1 : 0;
        if (id == HOST_VIEW_ID) {
            if (direction == 0 || scroll == null) return false;
            scroll.accept(direction);
            event(HOST_VIEW_ID, TYPE_VIEW_SCROLLED);
            return true;
        }
        Control c = controls.get(id);
        if (c == null) return false;
        if (action == ACTION_ACCESSIBILITY_FOCUS && id != focused) {
            if (focused != HOST_VIEW_ID) event(focused, TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED);
            focused = id;
            event(id, TYPE_VIEW_ACCESSIBILITY_FOCUSED);
            host.invalidate();
        } else if (action == ACTION_CLEAR_ACCESSIBILITY_FOCUS && id == focused) {
            focused = HOST_VIEW_ID;
            event(id, TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED);
            host.invalidate();
        } else if (action == ACTION_CLICK && c.click != null) {
            event(id, TYPE_VIEW_CLICKED);
            c.click.run();
        } else if (action == ACTION_LONG_CLICK && c.hold != null) {
            event(id, TYPE_VIEW_LONG_CLICKED);
            c.hold.run();
        } else if ((action == ACTION_SELECT || action == PREVIEW) && c.preview != null) {
            c.preview.run();
        } else if (action == EXTRA && c.extra != null) {
            c.extra.run();
        } else if (c.adjust != null) {
            float value;
            if (direction != 0) value = c.progress + 5 * direction;
            else if (action == AccessibilityAction.ACTION_SET_PROGRESS.getId() && args != null)
                value = args.getFloat(ACTION_ARGUMENT_PROGRESS_VALUE, Float.NaN);
            else return false;
            if (!Float.isFinite(value)) return false;
            int percent = Math.min(100, Math.max(c.minimum, Math.round(value)));
            if (percent == c.progress) return direction == 0;
            c.adjust.accept(percent);
            event(id, TYPE_VIEW_SELECTED);
        } else return false;
        return true;
    }

    boolean hover(MotionEvent motion) {
        if (!exploring()) return false;
        update();
        int next = HOST_VIEW_ID;
        if (motion.getActionMasked() != MotionEvent.ACTION_HOVER_EXIT) {
            for (var row : controls.entrySet()) {
                if (row.getValue().bounds.contains((int) motion.getX(), (int) motion.getY())) {
                    next = row.getKey();
                    break;
                }
            }
        }
        if (next != hovered) {
            if (next != HOST_VIEW_ID) event(next, TYPE_VIEW_HOVER_ENTER);
            if (hovered != HOST_VIEW_ID) event(hovered, TYPE_VIEW_HOVER_EXIT);
            hovered = next;
        }
        return true;
    }

    private void event(int id, int type) {
        event(id, type, controls.get(id));
    }

    private void event(int id, int type, Control c) {
        if (host.getParent() == null || !manager.isEnabled()) return;
        AccessibilityEvent event = new AccessibilityEvent(type);
        event.setSource(host, id);
        event.setPackageName(host.getContext().getPackageName());
        event.setClassName(c == null ? host.getAccessibilityClassName() : c.role());
        event.setEnabled(true);
        if (c != null) event.setContentDescription(c.label());
        if (type == TYPE_WINDOW_CONTENT_CHANGED)
            event.setContentChangeTypes(CONTENT_CHANGE_TYPE_SUBTREE);
        host.getParent().requestSendAccessibilityEvent(host, event);
    }
}
