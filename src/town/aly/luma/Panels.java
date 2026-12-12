package town.aly.luma;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Environment;
import android.provider.Settings;
import android.text.InputType;
import android.text.SpannableString;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.util.TypedValue;
import android.view.*;
import android.widget.*;

import java.util.*;

final class Panels {
    private final Palette colors;
    private final Home home;
    private final Studio type;
    private AlertDialog current;

    boolean open() {
        return current != null && current.isShowing();
    }

    boolean forward(KeyEvent event) {
        return current.dispatchKeyEvent(event);
    }

    Panels(Home home) {
        this.home = home;
        colors = home.palette;
        type = new Studio(home);
    }

    private AlertDialog.Builder builder() {
        return new AlertDialog.Builder(
                home,
                colors.dark
                        ? android.R.style.Theme_Material_Dialog_Alert
                        : android.R.style.Theme_Material_Light_Dialog_Alert);
    }

    private static GradientDrawable surface(int tint, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(tint);
        shape.setCornerRadius(radius);
        return shape;
    }

    private static void style(Button button, int tint, Palette colors, Studio type) {
        if (button == null) return;
        button.setTypeface(type.bold);
        button.setTextColor(colors.ink);
        button.setAllCaps(false);
        button.setTextSize(TypedValue.COMPLEX_UNIT_PX, 33);
        StateListDrawable states = new StateListDrawable();
        states.addState(
                new int[] {android.R.attr.state_pressed},
                surface(colors.color(0xff9ce9d8, 0xff165c55), 18));
        states.addState(
                new int[] {android.R.attr.state_focused},
                surface(colors.color(0xff8bead4, 0xff197365), 18));
        states.addState(new int[] {}, surface(tint, 18));
        button.setBackground(states);
        button.setPadding(40, 16, 40, 16);
        button.setMinimumWidth(172);
        if (button.getLayoutParams() instanceof ViewGroup.MarginLayoutParams margins)
            margins.setMargins(9, 3, 9, 3);
        if (button.getParent() instanceof View group) group.setDefaultFocusHighlightEnabled(false);
        button.setDefaultFocusHighlightEnabled(false);
    }

    private AlertDialog show(AlertDialog.Builder builder) {
        home.pad.stop();
        if (home.tool >= 0) home.toolbar(-1);
        AlertDialog dialog = builder.create();
        dialog.getWindow()
                .getDecorView()
                .setOnGenericMotionListener(
                        (v, e) -> {
                            if (!e.isFromSource(InputDevice.SOURCE_JOYSTICK)) return false;
                            home.pad.motion(e);
                            return true;
                        });
        current = dialog;
        dialog.setOnDismissListener(
                d -> {
                    if (current == dialog) {
                        home.pad.stop();
                        current = null;
                        home.controlsChanged();
                        home.main.post(home::refreshAppearance);
                    }
                });
        dialog.show();
        home.controlsChanged();
        decorate(dialog, colors, type);
        dialog.setOnKeyListener((d, code, event) -> handle(dialog, code, event));
        return dialog;
    }

    static void decorate(AlertDialog dialog, Palette colors, Studio type) {
        Window window = dialog.getWindow();
        GradientDrawable panel = surface(colors.panel, 45);
        panel.setStroke(3, colors.color(Color.WHITE, 0x33d3ddf8));
        panel.setPadding(25, 18, 25, 21);
        window.setBackgroundDrawable(panel);
        window.setDimAmount(.31f);
        style(dialog.getButton(-1), colors.color(0xffd8e7f8, 0xff37485f), colors, type);
        style(dialog.getButton(-2), colors.color(0xffe7ecf3, 0xff313949), colors, type);
        style(dialog.getButton(-3), colors.color(0xffe7ecf3, 0xff313949), colors, type);
        TextView description = dialog.findViewById(android.R.id.message);
        if (description != null) {
            description.setTextColor(colors.ink);
            description.setLineSpacing(3, 1.07f);
            description.setTypeface(type.regular);
            description.setTextSize(TypedValue.COMPLEX_UNIT_PX, 33);
        }
    }

    private boolean handle(AlertDialog dialog, int code, KeyEvent event) {
        if (code == KeyEvent.KEYCODE_BUTTON_A) {
            return dialog.dispatchKeyEvent(
                    new KeyEvent(event.getAction(), KeyEvent.KEYCODE_DPAD_CENTER));
        }
        if (code != KeyEvent.KEYCODE_BUTTON_B) return false;
        if (event.getAction() == KeyEvent.ACTION_UP) dialog.dismiss();
        return true;
    }

    void permission() {
        show(
                builder()
                        .setTitle("Open your library")
                        .setMessage(
                                "Allow file access to read your games and ES-DE artwork. Luma"
                                        + " keeps your favorites and play history separately.")
                        .setPositiveButton(
                                "File access",
                                (d, button) ->
                                        home.startActivity(
                                                new Intent(
                                                        Settings
                                                                .ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                                        Uri.parse(
                                                                "package:"
                                                                        + home.getPackageName()))))
                        .setNegativeButton("Later", null));
    }

    private record Choice(String icon, String name, Runnable run, boolean checked) {
        Choice(String icon, String name, Runnable run) {
            this(icon, name, run, false);
        }
    }

    private void choices(String title, List<Choice> options) {
        ArrayAdapter<Choice> adapter =
                new ArrayAdapter<>(
                        builder().getContext(), android.R.layout.simple_list_item_1, options) {
                    @Override
                    public View getView(int i, View view, ViewGroup parent) {
                        TextView row = (TextView) super.getView(i, view, parent);
                        Choice option = options.get(i);
                        row.setText(option.name);
                        row.setContentDescription(
                                option.checked ? option.name + ", selected" : option.name);
                        row.setTypeface(type.bold);
                        row.setTextSize(TypedValue.COMPLEX_UNIT_PX, 34);
                        row.setSingleLine(true);
                        row.setEllipsize(android.text.TextUtils.TruncateAt.END);
                        row.setTextColor(colors.ink);
                        row.setHeight(98);
                        row.setPadding(36, 0, 33, 0);
                        android.graphics.drawable.Drawable icon =
                                type.glyphs.drawable(home, option.icon, iconColor(option.icon), 51);
                        row.setCompoundDrawables(
                                icon,
                                null,
                                option.checked
                                        ? type.glyphs.drawable(
                                                home,
                                                "check-fat-duotone",
                                                colors.color(0xff0c8071, 0xff74e9d8),
                                                40)
                                        : null,
                                null);
                        row.setCompoundDrawablePadding(27);
                        return row;
                    }
                };
        TextView name = text(title, 43, colors.ink, type.heavy);
        name.setMaxLines(2);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        name.setPadding(36, 22, 30, 23);
        AlertDialog dialog =
                show(
                        builder()
                                .setCustomTitle(name)
                                .setAdapter(adapter, (d, i) -> options.get(i).run.run()));
        dialog.getWindow().setLayout(1020, -2);
        ListView list = dialog.getListView();
        list.setSelector(surface(colors.selection, 22));
        list.setDivider(null);
        list.setScrollBarFadeDuration(350);
    }

    private int iconColor(String name) {
        return switch (name) {
            case "heart", "heart-fill", "trash" -> colors.color(0xffe23557, 0xffff7694);
            case "trophy", "clock-counter-clockwise" -> colors.color(0xffc6730b, 0xffffbe58);
            case "folder-open", "folder-simple-plus", "push-pin", "magnifying-glass" ->
                    colors.color(0xff147fda, 0xff7ac1ff);
            case "squares-four", "swap" -> colors.color(0xff8053db, 0xffbc9df9);
            case "game-controller", "arrows-out-cardinal" -> colors.color(0xff009878, 0xff57ebbc);
            default -> colors.muted;
        };
    }

    void menu() {
        if (home.browser.moving()) return;
        choices(
                "Menu",
                List.of(
                        new Choice("game-controller", "All games", () -> home.tab("all")),
                        new Choice("heart", "Favorites", () -> home.tab("favorite")),
                        new Choice(
                                "clock-counter-clockwise",
                                "Recently played",
                                () -> home.tab("recent")),
                        new Choice("magnifying-glass", "Search games", this::search),
                        new Choice("squares-four", "Apps", () -> home.tab("apps")),
                        new Choice(
                                "folder-simple-plus", "New folder", () -> nameFolder(null, null)),
                        new Choice("gear-six", "Settings", this::settings)));
    }

    void settings() {
        choices(
                "Settings",
                List.of(
                        new Choice("circle-half-duotone", "Appearance", this::appearance),
                        new Choice("swap", "Swap screens", home::swap),
                        new Choice("monitor-play-duotone", "Companion", this::companion),
                        new Choice("trophy", "RetroAchievements", this::retro),
                        new Choice(
                                "arrows-clockwise",
                                "Rescan library",
                                () -> {
                                    if (Environment.isExternalStorageManager()) home.scan();
                                    else permission();
                                }),
                        new Choice(
                                "sliders-horizontal",
                                "Android settings",
                                () -> home.startActivity(new Intent(Settings.ACTION_SETTINGS))),
                        new Choice(
                                "house-simple",
                                "Choose Home app",
                                () ->
                                        home.startActivity(
                                                new Intent(Settings.ACTION_HOME_SETTINGS))),
                        new Choice("question", "Controls", this::controls)));
    }

    private void companion() {
        boolean enabled = home.prefs.getBoolean("companion", true);
        boolean dim = home.prefs.getBoolean(CompanionLight.DIM, true);
        choices(
                "Companion",
                List.of(
                        new Choice(
                                "monitor-play-duotone",
                                "Show for single-screen games and apps",
                                () -> home.prefs.edit().putBoolean("companion", true).apply(),
                                enabled),
                        new Choice(
                                "minus-circle",
                                "Off",
                                () -> home.prefs.edit().putBoolean("companion", false).apply(),
                                !enabled),
                        new Choice(
                                "moon-stars-duotone",
                                "Dim when idle",
                                () ->
                                        home.prefs
                                                .edit()
                                                .putBoolean(CompanionLight.DIM, !dim)
                                                .apply(),
                                dim),
                        new Choice(
                                "link-bold",
                                "Link screen brightness",
                                () -> CompanionLight.toggle(home),
                                CompanionLight.linked(home))));
    }

    private void appearance() {
        choices(
                "Appearance",
                List.of(
                        appearanceChoice("circle-half-duotone", "System", Palette.Mode.SYSTEM),
                        appearanceChoice("sun-duotone", "Light", Palette.Mode.LIGHT),
                        appearanceChoice("moon-stars-duotone", "Dark", Palette.Mode.DARK),
                        new Choice(
                                "sparkle-duotone",
                                "Glow focus",
                                () -> home.focusStyle(true),
                                home.glow),
                        new Choice(
                                "corners-out-duotone",
                                "Corner focus",
                                () -> home.focusStyle(false),
                                !home.glow)));
    }

    private Choice appearanceChoice(String icon, String label, Palette.Mode mode) {
        return new Choice(icon, label, () -> home.appearance(mode), home.appearance == mode);
    }

    void controls() {
        show(
                builder()
                        .setTitle("Controls")
                        .setMessage(
                                "A    Open a folder, play or place a tile\n"
                                    + "B    Back to Home or cancel a move\n"
                                    + "X    Game details or Android app info\n"
                                    + "Y    Favorites, pins, folders and moves\n"
                                    + "L / R    Turn a page\n"
                                    + "L3    Apps           R3    Search\n"
                                    + "Select    Swap screens\n"
                                    + "Start    Menu\n\n"
                                    + "Up for tools, Down for the tray. Tap a tile to select it,"
                                    + " then tap again to open. Tray shortcuts open with one tap."
                                    + " Hold a game or app for Favorites. Drag to move tiles on"
                                    + " Home or in personal folders.")
                        .setPositiveButton("Done", null));
    }

    // A rescan can replace the selection, close a system folder or clear tray focus.
    private void shelfChoices(String title, List<Choice> options) {
        Library opened = home.browser.library;
        List<Choice> guarded = new ArrayList<>();
        for (Choice option : options)
            guarded.add(
                    new Choice(
                            option.icon,
                            option.name,
                            () -> {
                                if (home.browser.library == opened) option.run.run();
                                else home.message("Library refreshed. Choose the item again.");
                            },
                            option.checked));
        choices(title, guarded);
    }

    private Choice trayChoice(Entry item) {
        List<String> order = home.browser.shelf.order(Shelf.TRAY);
        boolean pinned = order.contains(item.key);
        return new Choice(
                pinned ? "push-pin-slash" : "push-pin",
                pinned ? "Unpin from tray" : "Pin to tray",
                () -> {
                    if (pinned) order.remove(item.key);
                    else if (!home.browser.shelf.add(Shelf.TRAY, item.key)) {
                        List<Choice> slots = new ArrayList<>();
                        for (String key : order) {
                            Entry shortcut = home.browser.index.get(key);
                            slots.add(
                                    new Choice(
                                            "swap",
                                            shortcut == null
                                                    ? "Unavailable shortcut"
                                                    : shortcut.title,
                                            () -> {
                                                order.set(order.indexOf(key), item.key);
                                                home.saveTray();
                                            }));
                        }
                        shelfChoices("Replace a tray shortcut", slots);
                        return;
                    }
                    home.saveTray();
                });
    }

    void organize() {
        Browser b = home.browser;
        if (b.moving() || home.tool >= 0) return;
        Entry item = b.highlighted();
        if (item == null) {
            menu();
            return;
        }
        Shelf shelf = b.shelf;
        List<Choice> actions = new ArrayList<>();
        if (!item.folder())
            actions.add(
                    new Choice(
                            item.favorite ? "heart-fill" : "heart",
                            item.favorite ? "Remove from favorites" : "Add to favorites",
                            () -> home.star(item)));
        if (b.inTray()) {
            actions.add(trayChoice(item));
            if (b.tray.size() > 1) {
                actions.add(new Choice("arrow-left-bold", "Move left", () -> home.shiftTray(-1)));
                actions.add(new Choice("arrow-right-bold", "Move right", () -> home.shiftTray(1)));
            }
            shelfChoices(item.title, actions);
            return;
        }
        if (b.sortable() && b.items.size() > 1)
            actions.add(new Choice("arrows-out-cardinal", "Move", home::arrange));
        if (item.folder()) {
            actions.add(trayChoice(item));
            actions.add(new Choice("pencil-simple", "Rename folder", () -> nameFolder(item, null)));
            actions.add(
                    new Choice("folder-simple-plus", "New folder", () -> nameFolder(null, null)));
            if (shelf.custom(item.key))
                actions.add(new Choice("trash", "Delete folder", () -> confirmDelete(item)));
        } else {
            boolean pinned = shelf.order(Shelf.HOME).contains(item.key);
            actions.add(
                    new Choice(
                            pinned ? "push-pin-slash" : "push-pin",
                            pinned ? "Unpin from Home" : "Pin to Home",
                            () -> {
                                if (pinned) shelf.order(Shelf.HOME).remove(item.key);
                                else shelf.add(Shelf.HOME, item.key);
                                home.updateShelf(b.tab, item.key);
                                home.message(pinned ? "Unpinned" : "Pinned to Home");
                            }));
            actions.add(trayChoice(item));
            if (b.isFolder() && shelf.order(b.tab).contains(item.key)) {
                actions.add(
                        new Choice(
                                "minus-circle",
                                "Remove from this folder",
                                () -> {
                                    shelf.order(b.tab).remove(item.key);
                                    home.updateShelf(b.tab, "");
                                }));
            }
            actions.add(new Choice("folder-open", "Add to folder", () -> chooseFolder(item)));
            if (item.app != null && PlaySession.supported(null, item.app.getPackageName())) {
                String key = "dual/" + item.key;
                boolean dual = home.prefs.getBoolean(key, false);
                actions.add(
                        new Choice(
                                "monitor-play-duotone",
                                dual
                                        ? "Show companion for this app"
                                        : "Let this app use both screens",
                                () -> home.prefs.edit().putBoolean(key, !dual).apply()));
            }
            if (item.rom != null && b.isFolder() && (item.hero != null || item.cover != null)) {
                actions.add(new Choice("squares-four", "Folder artwork", () -> artwork(item)));
            }
        }
        shelfChoices(item.title, actions);
    }

    private void artwork(Entry game) {
        Browser b = home.browser;
        shelfChoices(
                "Folder artwork",
                List.of(
                        new Choice(
                                "squares-four",
                                "Use as folder tile",
                                () -> {
                                    b.shelf.covers.put(b.tab, game.key);
                                    home.updateShelf(b.tab, game.key);
                                    home.back();
                                }),
                        new Choice(
                                "game-controller",
                                "Use as folder banner",
                                () -> {
                                    b.shelf.banners.put(b.tab, game.key);
                                    home.updateShelf(b.tab, game.key);
                                    home.back();
                                }),
                        new Choice(
                                "arrows-clockwise",
                                "Restore original artwork",
                                () -> {
                                    b.shelf.covers.remove(b.tab);
                                    b.shelf.banners.remove(b.tab);
                                    home.updateShelf(b.tab, game.key);
                                    home.back();
                                })));
    }

    private void chooseFolder(Entry item) {
        Browser b = home.browser;
        List<Choice> options = new ArrayList<>();
        options.add(new Choice("folder-simple-plus", "New folder", () -> nameFolder(null, item)));
        for (Entry f : b.folders()) {
            if ((item.rom != null && item.system == f.system)
                    || b.shelf.order(f.key).contains(item.key)) continue;
            options.add(
                    new Choice(
                            "folder-open",
                            f.title,
                            () -> {
                                b.shelf.add(f.key, item.key);
                                home.updateShelf(b.tab, item.key);
                                home.message("Added to " + f.title);
                            }));
        }
        shelfChoices("Add to folder", options);
    }

    void nameFolder(Entry folder, Entry first) {
        if (home.browser.moving()) return;
        EditText field = input("Folder name");
        field.setFilters(
                new android.text.InputFilter[] {new android.text.InputFilter.LengthFilter(30)});
        if (folder != null) field.setText(folder.title);
        field.selectAll();
        AlertDialog dialog =
                show(
                        builder()
                                .setTitle(folder == null ? "New folder" : "Rename folder")
                                .setView(field)
                                .setNegativeButton("Cancel", null)
                                .setPositiveButton(folder == null ? "Create" : "Save", null));
        Button ok = dialog.getButton(-1);
        ok.setOnClickListener(
                v -> {
                    String value = field.getText().toString().trim();
                    if (!dialog.isShowing()) return;
                    if (value.isEmpty()) {
                        field.setError("Enter a name");
                        return;
                    }
                    dialog.dismiss();
                    Shelf shelf = home.browser.shelf;
                    String id = folder == null ? shelf.create(value) : folder.key;
                    shelf.names.put(id, value);
                    if (first != null) shelf.add(id, first.key);
                    home.updateShelf(Shelf.HOME, id);
                });
        field.setOnEditorActionListener(
                (v, a, e) -> {
                    ok.performClick();
                    return true;
                });
        field.requestFocus();
        dialog.getWindow()
                .setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
    }

    private void confirmDelete(Entry folder) {
        AlertDialog dialog =
                show(
                        builder()
                                .setTitle("Delete " + folder.title + "?")
                                .setMessage(
                                        "Only the folder and its shortcuts will be removed. Games,"
                                                + " apps and saves stay where they are.")
                                .setNegativeButton("Cancel", null)
                                .setPositiveButton(
                                        "Delete folder",
                                        (d, b) -> {
                                            home.browser.shelf.delete(folder.key);
                                            home.updateShelf(Shelf.HOME, "");
                                        }));
        dialog.getButton(-2).requestFocus();
    }

    private EditText input(String hint) {
        EditText field = new EditText(builder().getContext());
        field.setHint(hint);
        field.setHintTextColor(colors.muted);
        field.setSingleLine();
        field.setPadding(54, 26, 54, 26);
        field.setTextColor(colors.ink);
        field.setTypeface(type.bold);
        return field;
    }

    void search() {
        EditText query = input("Game title");
        query.setText(home.browser.query);
        query.selectAll();
        AlertDialog dialog =
                show(
                        builder()
                                .setTitle("Search all systems")
                                .setView(query)
                                .setPositiveButton(
                                        "Search",
                                        (d, b) -> {
                                            home.browser.search(query.getText().toString());
                                            home.changed();
                                        })
                                .setNegativeButton("Cancel", null));
        query.setOnEditorActionListener(
                (v, a, e) -> {
                    dialog.getButton(-1).performClick();
                    return true;
                });
        query.requestFocus();
        dialog.getWindow()
                .setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
    }

    private TextView text(String value, int size, int color, Typeface face) {
        TextView line = new TextView(home);
        line.setTypeface(face);
        line.setTextColor(color);
        line.setTextSize(TypedValue.COMPLEX_UNIT_PX, size);
        line.setText(value);
        line.setLineSpacing(3, 1.09f);
        return line;
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(home);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    void details(Entry item) {
        String progress = home.achievements.progress(item);
        LinearLayout card = new LinearLayout(home);
        card.setPadding(34, 37, 38, 17);
        LinearLayout left = column();
        ImageView image = new ImageView(home);
        image.setAdjustViewBounds(true);
        image.setMaxHeight(510);
        image.setBackground(surface(colors.tile, 24));
        image.setClipToOutline(true);
        image.setImageBitmap(home.art.tile(item));
        left.addView(image, 398, -2);
        home.loader.execute(
                () -> {
                    Bitmap cover = Artwork.decode(item.cover, 640);
                    if (cover != null)
                        home.main.post(
                                () -> {
                                    if (image.isAttachedToWindow()) image.setImageBitmap(cover);
                                });
                });
        TextView console = text(item.system.title, 32, colors.muted, type.bold);
        console.setGravity(Gravity.CENTER);
        console.setPadding(0, 21, 0, 1);
        left.addView(console);
        TextView emulator = text(item.system.playerName(), 27, colors.muted, type.regular);
        emulator.setGravity(Gravity.CENTER);
        left.addView(emulator);
        card.addView(left, 398, -2);

        LinearLayout copy = column();
        copy.setPadding(48, 0, 15, 0);
        copy.addView(text(item.title, 51, colors.ink, type.heavy));
        StringJoiner data = new StringJoiner("    ");
        if (!item.year().isEmpty()) data.add(item.year());
        if (!item.field("genre").isEmpty()) data.add(item.field("genre"));
        if (!item.field("players").isEmpty()) {
            String players = item.field("players");
            data.add(players + (players.equals("1") ? " player" : " players"));
        }
        try {
            float rating = Float.parseFloat(item.field("rating"));
            if (rating > 0 && rating <= 1) data.add("★ " + Math.round(rating * 100) + "%");
        } catch (NumberFormatException ignored) {
        }
        if (data.length() > 0) copy.addView(text(data.toString(), 30, colors.muted, type.bold));
        if (!item.field("desc").isEmpty()) {
            TextView body = text(item.field("desc"), 32, colors.ink, type.regular);
            body.setPadding(0, 24, 0, 24);
            copy.addView(body);
        }
        String developer = item.field("developer"), publisher = item.field("publisher");
        if (!developer.isEmpty())
            copy.addView(text("Developed by " + developer, 29, colors.muted, type.bold));
        if (!publisher.isEmpty() && !publisher.equals(developer))
            copy.addView(text("Published by " + publisher, 29, colors.muted, type.bold));
        ScrollView scroll = new ScrollView(builder().getContext());
        scroll.addView(copy);
        scroll.setDefaultFocusHighlightEnabled(false);
        scroll.setFocusable(false);
        scroll.setVerticalScrollBarEnabled(true);
        card.addView(scroll, new LinearLayout.LayoutParams(0, -2, 1));

        AlertDialog.Builder panel =
                builder()
                        .setView(card)
                        .setNegativeButton("Back", null)
                        .setPositiveButton(
                                "Play",
                                (d, b) -> {
                                    if (item == home.browser.highlighted()) home.launch();
                                    else home.message("Library refreshed. Choose the game again.");
                                });
        if (!progress.isEmpty())
            panel.setNeutralButton("Achievements    " + progress, (d, b) -> badges(item, progress));
        AlertDialog dialog = show(panel);
        dialog.getWindow().setLayout(1570, -2);
        Button first = dialog.getButton(progress.isEmpty() ? -2 : -3);
        first.post(first::requestFocus);
        dialog.setOnKeyListener(
                (d, code, event) -> {
                    if (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN) {
                        if (event.getAction() == KeyEvent.ACTION_DOWN)
                            scroll.smoothScrollBy(0, code == KeyEvent.KEYCODE_DPAD_UP ? -180 : 180);
                        return true;
                    }
                    return handle(dialog, code, event);
                });
    }

    private void badges(Entry game, String progress) {
        AlertDialog list =
                show(
                        builder()
                                .setTitle(game.title + "    " + progress)
                                .setMessage("Getting achievements…")
                                .setPositiveButton("Done", null));
        list.getWindow().setLayout(1440, 932);
        home.achievements.list(
                game,
                rows -> {
                    if (!list.isShowing()) return;
                    list.setMessage(badgeLabels(rows, colors));
                });
    }

    static SpannableString badgeLabels(String rows, Palette colors) {
        SpannableString labels = new SpannableString(rows);
        for (int start = 0; start < rows.length(); ) {
            int end = rows.indexOf('\n', start);
            if (end < 0) break;
            int ink = rows.charAt(start) == '✓' ? colors.color(0xff00775d, 0xff73f7c7) : colors.ink;
            labels.setSpan(new ForegroundColorSpan(ink), start, end, 0);
            labels.setSpan(new StyleSpan(Typeface.BOLD), start, end, 0);
            int next = rows.indexOf("\n\n", end);
            if (next < 0) break;
            start = next + 2;
        }
        return labels;
    }

    private void retro() {
        Achievements ra = home.achievements;
        if (ra.account.username().isEmpty()) {
            signin();
            return;
        }
        show(
                builder()
                        .setTitle("RetroAchievements")
                        .setMessage(
                                ra.account.username()
                                        + "\n"
                                        + ra.status
                                        + "\n\n"
                                        + "Open game details with X to view a matched achievement"
                                        + " set.")
                        .setPositiveButton("Sync", (d, i) -> ra.refresh(true))
                        .setNegativeButton("Disconnect", (d, i) -> ra.disconnect())
                        .setNeutralButton("Change account", (d, i) -> signin()));
    }

    private void signin() {
        LinearLayout fields = new LinearLayout(home);
        fields.setOrientation(LinearLayout.VERTICAL);
        EditText user = input("Username"), key = input("Web API key");
        key.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        user.setText(home.achievements.account.username());
        fields.addView(user);
        fields.addView(key);
        AlertDialog dialog =
                show(
                        builder()
                                .setTitle("RetroAchievements")
                                .setView(fields)
                                .setPositiveButton(
                                        "Connect",
                                        (d, i) ->
                                                home.achievements.connect(
                                                        user.getText().toString().trim(),
                                                        key.getText().toString().trim()))
                                .setNegativeButton("Cancel", null));
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    }
}
