package town.aly.kirakira

import android.graphics.Rect
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.*
import android.view.accessibility.AccessibilityEvent.*
import android.view.accessibility.AccessibilityNodeInfo.*
import android.widget.Button
import android.widget.RadioButton
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import java.util.*

/**
 * Virtual controls for a canvas. Build only the current page, and only on accessibility queries.
 */
class CanvasAccess(
    private val host: View,
    private var width: Float,
    private var height: Float,
    private val populate: (CanvasAccess) -> Unit,
    private var inset: Float = 0f,
) : AccessibilityNodeProvider() {
    private val manager = host.context.getSystemService(AccessibilityManager::class.java)
    private val controls = linkedMapOf<Int, Control>()
    private val ids = hashMapOf<String, Int>()
    private var nextId = 0
    private var focused: Int = HOST_VIEW_ID
    private var hovered: Int = HOST_VIEW_ID
    private var dirty = true
    private var measuredWidth = 0
    private var measuredHeight = 0
    private var scroll: ((Int) -> Boolean)? = null
    private var canScrollForward = true
    private var canScrollBackward = true
    private var collectionRows = 0
    private var collectionCols = 0
    private val selectionGate = SelectionGate()

    enum class Role {
        AUTO,
        BUTTON,
        SWITCH,
        RADIO,
        TEXT,
        SEEKBAR,
    }

    internal class SelectionGate {
        private var lastId = HOST_VIEW_ID
        private var lastText: String? = null

        fun shouldAnnounce(id: Int, text: String): Boolean {
            if (id == lastId && text == lastText) return false
            lastId = id
            lastText = text
            return true
        }

        fun clear() {
            lastId = HOST_VIEW_ID
            lastText = null
        }
    }

    init {
        host.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES)
    }

    class Control(private val label: String, val bounds: Rect, val click: (() -> Unit)?) {
        private var liveLabel: (() -> String)? = null
        var selected = false
        lateinit var holdLabel: String
        var hold: (() -> Unit)? = null
        var preview: (() -> Unit)? = null
        lateinit var extraLabel: String
        var extra: (() -> Unit)? = null
        var adjust: ((Int) -> Unit)? = null
        var minimum = 0
        var progress = 0
        var heading = false
        var checkable = false
        var checked = false
        var role: Role = Role.AUTO
        var row = -1
        var col = -1

        fun liveLabel(text: () -> String) {
            liveLabel = text
        }

        fun label(): String = liveLabel?.invoke() ?: label

        fun selected(value: Boolean): Control {
            selected = value
            return this
        }

        fun heading(value: Boolean = true): Control {
            heading = value
            return this
        }

        fun checkable(checked: Boolean, role: Role = this.role): Control {
            this.checkable = true
            this.checked = checked
            this.role = role
            return this
        }

        fun role(value: Role): Control {
            role = value
            return this
        }

        fun cell(row: Int, col: Int): Control {
            this.row = row
            this.col = col
            return this
        }

        fun hold(label: String, action: () -> Unit): Control {
            holdLabel = label
            hold = action
            return this
        }

        fun preview(action: () -> Unit): Control {
            preview = action
            return this
        }

        fun extra(label: String, action: () -> Unit): Control {
            extraLabel = label
            extra = action
            return this
        }

        fun slider(minimum: Int, percent: Int, action: (Int) -> Unit) {
            val clamped = percent.coerceIn(0, 100)
            this.minimum = minOf(minimum.coerceIn(0, 100), clamped)
            progress = clamped
            adjust = action
        }

        fun role(): String = classNameForRole(role, adjust != null, click != null)
    }

    fun add(
        key: String,
        label: String,
        l: Float,
        t: Float,
        r: Float,
        b: Float,
        click: (() -> Unit)?,
        heading: Boolean = false,
        checkable: Boolean = false,
        checked: Boolean = false,
        role: Role = Role.AUTO,
        row: Int = -1,
        col: Int = -1,
    ): Control {
        val sx = host.width / width
        val sy = host.height / height
        val bounds =
            Rect(
                Math.round((l + inset) * sx),
                Math.round(t * sy),
                Math.round((r + inset) * sx),
                Math.round(b * sy),
            )
        val child =
            Control(label, bounds, click).apply {
                this.heading = heading
                this.checkable = checkable
                this.checked = checked
                this.role = role
                this.row = row
                this.col = col
            }
        if (!bounds.isEmpty && bounds.intersect(0, 0, host.width, host.height)) {
            val id = ids.computeIfAbsent(key, { ignored -> ++nextId })
            controls.put(id, child)
        }
        return child
    }

    fun collection(rows: Int, cols: Int) {
        collectionRows = rows
        collectionCols = cols
    }

    fun pages(changePage: (Int) -> Unit) {
        pages(canBackward = true, canForward = true) { step ->
            changePage(step)
            true
        }
    }

    fun pages(canBackward: Boolean, canForward: Boolean, changePage: (Int) -> Boolean) {
        canScrollBackward = canBackward
        canScrollForward = canForward
        scroll = changePage
    }

    fun resize(width: Float, height: Float, inset: Float = 0f) {
        if (this.width == width && this.height == height && this.inset == inset) return
        this.width = width
        this.height = height
        this.inset = inset
        changed()
    }

    fun changed() {
        dirty = true
        if (host.isAttachedToWindow() && manager.isEnabled()) {
            if (focused != HOST_VIEW_ID || hovered != HOST_VIEW_ID) {
                update()
            }
            event(HOST_VIEW_ID, TYPE_WINDOW_CONTENT_CHANGED)
        }
    }

    fun announceSelection() {
        if (!manager.isEnabled() || !host.isShown()) return
        update()
        for (row in controls.entries) {
            if (row.value.selected) {
                if (selectionGate.shouldAnnounce(row.key, row.value.label())) {
                    event(row.key, TYPE_VIEW_SELECTED)
                }
                return
            }
        }
        selectionGate.clear()
    }

    fun exploring(): Boolean = manager.isTouchExplorationEnabled()

    private fun update() {
        if (host.width <= 0 || host.height <= 0) return
        if (!dirty && measuredWidth == host.width && measuredHeight == host.height) return
        dirty = false
        measuredWidth = host.width
        measuredHeight = host.height
        val previousFocus = controls[focused]
        val previousHover = controls[hovered]
        controls.clear()
        scroll = null
        canScrollForward = true
        canScrollBackward = true
        collectionRows = 0
        collectionCols = 0
        populate(this)
        // IDs survive a reorder but are never reused for a different game under a stale action.
        ids.values.retainAll(controls.keys)
        if (focused != HOST_VIEW_ID && !controls.containsKey(focused)) {
            val id = focused
            focused = HOST_VIEW_ID
            event(id, TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED, previousFocus)
        }
        if (hovered != HOST_VIEW_ID && !controls.containsKey(hovered)) {
            val id = hovered
            hovered = HOST_VIEW_ID
            event(id, TYPE_VIEW_HOVER_EXIT, previousHover)
        }
    }

    override @Suppress("DEPRECATION") fun createAccessibilityNodeInfo(
        id: Int
    ): AccessibilityNodeInfo? {
        if (!host.isShown() || host.width <= 0 || host.height <= 0) return null
        update()
        if (id == HOST_VIEW_ID) {
            val root = AccessibilityNodeInfo(host)
            host.onInitializeAccessibilityNodeInfo(root)
            for (child in controls.keys) {
                root.addChild(host, child)
            }
            if (collectionRows > 0 && collectionCols > 0) {
                root.setCollectionInfo(CollectionInfo(collectionRows, collectionCols, false))
            }
            if (scroll != null && (canScrollForward || canScrollBackward)) {
                root.setScrollable(true)
                if (canScrollForward) {
                    root.addAction(AccessibilityAction.ACTION_SCROLL_FORWARD)
                }
                if (canScrollBackward) {
                    root.addAction(AccessibilityAction.ACTION_SCROLL_BACKWARD)
                }
            }
            return root
        }
        val c = controls[id]
        if (c == null) return null
        val info = AccessibilityNodeInfo(host, id)
        info.setParent(host)
        info.setPackageName(host.context.packageName)
        info.setClassName(c.role())
        info.contentDescription = c.label()
        info.setEnabled(true)
        info.setImportantForAccessibility(true)
        info.setScreenReaderFocusable(true)
        info.setHeading(c.heading)
        info.setCheckable(c.checkable)
        info.setChecked(c.checked)
        info.setSelected(c.selected)
        if (c.row >= 0 && c.col >= 0) {
            info.setCollectionItemInfo(CollectionItemInfo(c.row, 1, c.col, 1, c.heading, c.selected))
        }
        info.setVisibleToUser(true)
        info.setAccessibilityFocused(id == focused)
        info.addAction(
            if (id == focused) AccessibilityAction.ACTION_CLEAR_ACCESSIBILITY_FOCUS
            else AccessibilityAction.ACTION_ACCESSIBILITY_FOCUS
        )
        val origin: IntArray = IntArray(2)
        host.getLocationOnScreen(origin)
        val screen = Rect(c.bounds)
        screen.offset(origin[0], origin[1])
        info.setBoundsInParent(c.bounds)
        info.setBoundsInScreen(screen)
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            host.getLocationInWindow(origin)
            screen.set(c.bounds)
            screen.offset(origin[0], origin[1])
            info.setBoundsInWindow(screen)
        }
        if (c.click != null) {
            info.setClickable(true)
            info.addAction(AccessibilityAction.ACTION_CLICK)
        }
        if (c.hold != null) {
            info.setLongClickable(true)
            info.addAction(AccessibilityAction(ACTION_LONG_CLICK, c.holdLabel))
        }
        if (c.preview != null) {
            info.addAction(AccessibilityAction.ACTION_SELECT)
            info.addAction(AccessibilityAction(PREVIEW, "Preview"))
        }
        if (c.extra != null) {
            info.addAction(AccessibilityAction(EXTRA, c.extraLabel))
        }
        if (c.adjust != null) {
            info.setRangeInfo(
                RangeInfo(RangeInfo.RANGE_TYPE_INT, c.minimum.toFloat(), 100f, c.progress.toFloat())
            )
            info.setScrollable(true)
            info.addAction(AccessibilityAction.ACTION_SET_PROGRESS)
            if (c.progress < 100) {
                info.addAction(AccessibilityAction.ACTION_SCROLL_FORWARD)
            }
            if (c.progress > c.minimum) {
                info.addAction(AccessibilityAction.ACTION_SCROLL_BACKWARD)
            }
        }
        return info
    }

    override fun findFocus(type: Int): AccessibilityNodeInfo? {
        update()
        val id =
            when (type) {
                FOCUS_ACCESSIBILITY -> focused.takeIf { it != HOST_VIEW_ID }
                FOCUS_INPUT ->
                    controls.entries.firstOrNull { it.value.selected }?.key
                        ?: focused.takeIf { it != HOST_VIEW_ID }
                else -> null
            }
        return if (id != null) createAccessibilityNodeInfo(id) else null
    }

    override fun findAccessibilityNodeInfosByText(
        text: String,
        id: Int,
    ): MutableList<AccessibilityNodeInfo> {
        update()
        val found = mutableListOf<AccessibilityNodeInfo>()
        for (row in controls.entries) {
            if (id != HOST_VIEW_ID && id != row.key) continue
            if (row.value.label().lowercase(Locale.ROOT).contains(text.lowercase(Locale.ROOT))) {
                val info = createAccessibilityNodeInfo(row.key)
                if (info != null) {
                    found.add(info)
                }
            }
        }
        return found
    }

    override fun performAction(id: Int, action: Int, args: Bundle?): Boolean {
        if (!host.isShown() || host.width <= 0 || host.height <= 0) return false
        update()
        val direction =
            if (action == ACTION_SCROLL_FORWARD) 1
            else if (action == ACTION_SCROLL_BACKWARD) -1 else 0
        if (id == HOST_VIEW_ID) {
            if (direction == 0 || scroll == null) return false
            if ((direction > 0 && !canScrollForward) || (direction < 0 && !canScrollBackward)) {
                return false
            }
            if (scroll?.invoke(direction) != true) return false
            event(HOST_VIEW_ID, TYPE_VIEW_SCROLLED)
            return true
        }
        val c = controls[id]
        if (c == null) return false
        if (action == ACTION_ACCESSIBILITY_FOCUS && id != focused) {
            if (focused != HOST_VIEW_ID) {
                event(focused, TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
            }
            focused = id
            event(id, TYPE_VIEW_ACCESSIBILITY_FOCUSED)
            host.invalidate()
        } else if (action == ACTION_CLEAR_ACCESSIBILITY_FOCUS && id == focused) {
            focused = HOST_VIEW_ID
            event(id, TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
            host.invalidate()
        } else if (action == ACTION_CLICK && c.click != null) {
            event(id, TYPE_VIEW_CLICKED)
            c.click()
        } else if (action == ACTION_LONG_CLICK && c.hold != null) {
            event(id, TYPE_VIEW_LONG_CLICKED)
            c.hold?.invoke()
        } else if ((action == ACTION_SELECT || action == PREVIEW) && c.preview != null) {
            c.preview?.invoke()
        } else if (action == EXTRA && c.extra != null) {
            c.extra?.invoke()
        } else if (c.adjust != null) {
            var value: Float
            if (direction != 0) {
                value = (c.progress + 5 * direction).toFloat()
            } else if (action == AccessibilityAction.ACTION_SET_PROGRESS.getId() && args != null) {
                value = args.getFloat(ACTION_ARGUMENT_PROGRESS_VALUE, Float.NaN)
            } else {
                return false
            }
            if (!value.isFinite()) return false
            val percent = minOf(100, maxOf(c.minimum, Math.round(value)))
            if (percent == c.progress) return direction == 0
            c.adjust?.invoke(percent)
            update()
            if (controls.containsKey(id)) {
                event(id, TYPE_VIEW_SELECTED)
            }
        } else {
            return false
        }
        return true
    }

    fun hover(motion: MotionEvent): Boolean {
        if (!exploring()) return false
        update()
        var next = HOST_VIEW_ID
        if (motion.actionMasked != MotionEvent.ACTION_HOVER_EXIT) {
            val x = Math.floor(motion.x.toDouble()).toInt()
            val y = Math.floor(motion.y.toDouble()).toInt()
            for (row in controls.entries) {
                if (row.value.bounds.contains(x, y)) {
                    next = row.key
                    break
                }
            }
        }
        if (next != hovered) {
            val previous = hovered
            hovered = next
            if (next != HOST_VIEW_ID) {
                event(next, TYPE_VIEW_HOVER_ENTER)
            }
            if (previous != HOST_VIEW_ID) {
                event(previous, TYPE_VIEW_HOVER_EXIT)
            }
        }
        return true
    }

    private fun event(id: Int, type: Int) {
        event(id, type, controls[id])
    }

    private fun event(id: Int, type: Int, c: Control?) {
        if (host.parent == null || !manager.isEnabled()) return
        val event = AccessibilityEvent(type)
        event.setSource(host, id)
        event.setPackageName(host.context.packageName)
        event.setClassName(if (c == null) host.getAccessibilityClassName() else c.role())
        event.setEnabled(true)
        if (c != null) {
            event.contentDescription = c.label()
        }
        if (type == TYPE_WINDOW_CONTENT_CHANGED) {
            event.setContentChangeTypes(CONTENT_CHANGE_TYPE_SUBTREE)
        }
        host.parent.requestSendAccessibilityEvent(host, event)
    }

    companion object {
        internal fun classNameForRole(role: Role, hasAdjust: Boolean, hasClick: Boolean): String =
            when (role) {
                Role.BUTTON -> Button::class.java.name
                Role.SWITCH -> Switch::class.java.name
                Role.RADIO -> RadioButton::class.java.name
                Role.TEXT -> TextView::class.java.name
                Role.SEEKBAR -> SeekBar::class.java.name
                Role.AUTO ->
                    when {
                        hasAdjust -> SeekBar::class.java.name
                        hasClick -> Button::class.java.name
                        else -> TextView::class.java.name
                    }
            }

        fun label(item: Entry): String {
            val kind =
                if (item.folder())
                    "folder, " + item.count + (if (item.count == 1) " title" else " titles")
                else if (item.rom == null) "app" else requireNotNull(item.system).title
            return item.title + ", " + kind + if (item.favorite) ", favorite" else ""
        }

        // Custom actions use non-framework IDs so services can include them by name in Actions.
        private const val EXTRA = 0x7f010001
        private const val PREVIEW = 0x7f010002
    }
}
