package town.aly.luma.check;

import static android.view.accessibility.AccessibilityNodeInfo.*;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.*;
import android.graphics.Rect;
import android.os.*;
import android.view.accessibility.*;

import java.util.*;
import java.util.function.Predicate;

/** A separate client of the installed launcher. No debug hooks or coordinates. */
public final class Reader extends Instrumentation {
    private UiAutomation ui;
    private boolean companion;
    private final List<AccessibilityNodeInfo> nodes = new ArrayList<>();

    @Override
    public void onCreate(Bundle args) {
        companion = "companion".equals(args.getString("screen"));
        start();
    }

    @Override
    public void onStart() {
        Bundle result = new Bundle();
        try {
            ui = getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
            AccessibilityServiceInfo service = ui.getServiceInfo();
            service.flags |= AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
            service.flags &= ~AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS;
            ui.setServiceInfo(service);
            if (companion) checkCompanion();
            else checkHome();
            result.putString("stream", "\nLuma accessibility passed\n");
            finish(Activity.RESULT_OK, result);
        } catch (Throwable error) {
            result.putString("stream", "\n" + android.util.Log.getStackTraceString(error));
            finish(Activity.RESULT_CANCELED, result);
        }
    }

    private void collect(AccessibilityNodeInfo node, Rect window) {
        if (node == null || !"town.aly.luma".contentEquals(String.valueOf(node.getPackageName())))
            return;
        if (node.isVisibleToUser() && node.isScreenReaderFocusable()) {
            Rect bounds = new Rect();
            node.getBoundsInScreen(bounds);
            require(!bounds.isEmpty() && window.contains(bounds), "Invalid control bounds");
            require(!label(node).isBlank(), "Missing control label");
        }
        if (node.isVisibleToUser()) nodes.add(node);
        for (int i = 0; i < node.getChildCount(); i++) collect(node.getChild(i), window);
    }

    private AccessibilityNodeInfo await(String name, Predicate<AccessibilityNodeInfo> condition) {
        long deadline = SystemClock.uptimeMillis() + 4000;
        do {
            nodes.clear();
            var displays = ui.getWindowsOnAllDisplays();
            for (int i = 0; i < displays.size(); i++) {
                // The second panel is a Presentation, not an application window.
                for (var window : displays.valueAt(i)) {
                    Rect bounds = new Rect();
                    window.getBoundsInScreen(bounds);
                    collect(window.getRoot(), bounds);
                }
            }
            for (var node : nodes) if (condition.test(node)) return node;
            SystemClock.sleep(75);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new AssertionError("Missing " + name);
    }

    private static String label(AccessibilityNodeInfo node) {
        CharSequence value = node.getContentDescription();
        return Objects.toString(value == null ? node.getText() : value, "");
    }

    private AccessibilityNodeInfo find(String name) {
        return await(name, n -> label(n).equals(name));
    }

    private static void require(boolean passes, String message) {
        if (!passes) throw new AssertionError(message);
    }

    private static void act(AccessibilityNodeInfo node, int action) {
        require(node.performAction(action), "Rejected action " + action);
    }

    private void checkHome() {
        int grid = find("Menu").getWindow().getDisplayId();
        int art = find("Home").getWindow().getDisplayId();
        require(grid != art, "Expected separate grid and artwork displays");
        act(find("Apps"), ACTION_CLICK);
        find("Library");
        var app =
                await(
                        "app tile",
                        n ->
                                n.isLongClickable()
                                        && !n.isSelected()
                                        && label(n).contains(", app")
                                        && !label(n).startsWith("Tray, "));
        Rect tile = new Rect();
        app.getBoundsInScreen(tile);
        require(tile.width() > 0 && Math.abs(tile.width() - tile.height()) <= 1,
                "Distorted app tile on display " + grid + " " + tile);
        act(app, ACTION_ACCESSIBILITY_FOCUS);
        await("accessibility focus", n -> n.equals(app) && n.isAccessibilityFocused());
        var preview =
                app.getActionList().stream()
                        .filter(a -> "Preview".equals(a.getLabel()))
                        .findFirst()
                        .orElseThrow();
        act(app, preview.getId());
        await("selected tile", n -> n.equals(app) && n.isSelected());
        await(
                "matching artwork",
                n ->
                        n.getWindow().getDisplayId() == art
                                && label(n).equals("App info for " + label(app)));
        checkPaging(app);
        act(find("Library"), ACTION_CLICK);
        find("Menu");
    }

    private void checkPaging(AccessibilityNodeInfo old) {
        var next = await("multiple pages of apps", n -> label(n).startsWith("Next page,"));
        String previous = label(next);
        act(next, ACTION_CLICK);
        var turned =
                await(
                        "new page",
                        n -> label(n).startsWith("Next page,") && !previous.equals(label(n)));
        if (old != null)
            require(!old.performAction(ACTION_SELECT), "Stale app survived a page turn");
        var pager = turned.getParent();
        require(pager.isScrollable(), "Missing app page scroll action");
        act(pager, ACTION_SCROLL_BACKWARD);
        find(previous);
    }

    private void checkCompanion() {
        find("Blank lower screen");
        act(find("Apps"), ACTION_CLICK);
        find("Close apps");
        checkPaging(null);
        var app = await("drawer app", n -> n.isLongClickable() && !label(n).startsWith("Tray, "));
        act(app, ACTION_LONG_CLICK);
        var cancel = find("Cancel");
        require(
                nodes.stream().noneMatch(n -> label(n).equals("Close apps")),
                "Drawer behind dialog");
        act(cancel, ACTION_CLICK);
        act(find("Close apps"), ACTION_CLICK);
        act(find("Brightness"), ACTION_CLICK);
        var level = await("brightness range", n -> n.getRangeInfo() != null);
        require(
                level.getActionList().contains(AccessibilityAction.ACTION_SET_PROGRESS),
                "Missing slider action");
        act(find("Blank lower screen"), ACTION_CLICK);
        var wake = find("Wake lower screen");
        require(
                nodes.stream().filter(AccessibilityNodeInfo::isClickable).count() == 1,
                "Controls behind blank screen");
        act(wake, ACTION_CLICK);
        find("Apps");
    }
}
