package town.aly.luma;

import android.content.ComponentName;

import java.io.File;
import java.util.*;

final class Entry {
    final String key, title;
    final Platform system;
    final File rom;
    final ComponentName app;
    final Map<String, String> metadata;
    File cover, hero, logo;
    final List<File> previews = new ArrayList<>(4);

    boolean favorite, hideLogo;
    int count;

    boolean folder() {
        return app == null && rom == null;
    }

    long lastPlayed;

    Entry(Platform system, File rom, Map<String, String> metadata) {
        this.rom = rom;
        this.system = system;
        this.metadata = metadata;
        key = system.folder + "/" + rom.getName();
        title = metadata.getOrDefault("name", stem(rom)).replace(" :", ":").trim();
        app = null;
    }

    Entry(String key, String title, Platform system, ComponentName app) {
        this.key = key;
        this.title = title;
        this.system = system;
        this.app = app;
        metadata = Collections.emptyMap();
        rom = null;
    }

    static String stem(File file) {
        String name = file.getName();
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    String field(String name) {
        return metadata.getOrDefault(name, "");
    }

    String year() {
        String date = field("releasedate");
        return date.length() >= 4 && !date.startsWith("0000") ? date.substring(0, 4) : "";
    }
}
