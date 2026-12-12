package town.aly.luma;

import android.content.*;
import android.net.Uri;
import android.util.Log;

import org.json.*;

import java.io.*;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

import javax.net.ssl.HttpsURLConnection;

final class Achievements {
    private static final long WEEK = 7L * 86400000;
    private final Home home;
    final Account account;
    private final SharedPreferences ids, hashes, earned;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private volatile int generation;
    private boolean busy;
    private long nextRequest;
    String status = "Connect RetroAchievements";

    Achievements(Home home) {
        this.home = home;
        account = new Account(home);
        ids = home.getSharedPreferences("sets", Context.MODE_PRIVATE);
        hashes = home.getSharedPreferences("hashes", Context.MODE_PRIVATE);
        earned = home.getSharedPreferences("earned", Context.MODE_PRIVATE);
        if (!account.username().isEmpty()) status = "RetroAchievements  ·  " + account.username();
    }

    int total() {
        return account.username().isEmpty() ? 0 : earned.getInt("total", 0);
    }

    record Score(int earned, int total) {}

    Score score(Entry e) {
        if (e == null || e.rom == null || account.username().isEmpty()) return null;
        int id = ids.getInt(e.key, 0);
        if (id == 0) return null;
        return new Score(earned.getInt("game/" + id, 0), ids.getInt("total/" + id, 0));
    }

    String progress(Entry e) {
        Score score = score(e);
        return score == null ? "" : score.earned + " / " + score.total + " earned";
    }

    void connect(String user, String key) {
        int ticket = ++generation;
        busy = false;
        worker.execute(
                () -> {
                    try {
                        account.save(user, key);
                        home.main.post(
                                () -> {
                                    if (ticket != generation) return;
                                    earned.edit().clear().apply();
                                    refresh(true);
                                });
                    } catch (Exception ignored) {
                        home.main.post(
                                () -> home.message("Could not save account. Check both fields."));
                    }
                });
    }

    void disconnect() {
        generation++;
        busy = false;
        account.clear();
        earned.edit().clear().apply();
        status = "Connect RetroAchievements";
        home.updateProgress();
    }

    void refresh(boolean manual) {
        Library library = home.browser.library;
        if (account.username().isEmpty() || library == null || busy) return;
        if (!manual
                && System.currentTimeMillis() - earned.getLong("time", 0) < 300000
                && ids.getInt("count", -1) == library.games.size()) return;
        busy = true;
        int ticket = generation;
        status = "Syncing RetroAchievements…";
        worker.execute(
                () -> {
                    android.os.Process.setThreadPriority(
                            android.os.Process.THREAD_PRIORITY_BACKGROUND);
                    String message;
                    try {
                        int total = syncProgress(ticket);
                        int matched = 0;
                        for (Entry system : library.systems) {
                            if (ticket != generation) return;
                            if (system.system.consoleId == 0) continue;
                            matched += match(system.system, library.games);
                            home.main.post(home::updateProgress);
                        }
                        ids.edit().putInt("count", library.games.size()).apply();
                        message =
                                "RetroAchievements  ·  "
                                        + matched
                                        + " matched  ·  "
                                        + total
                                        + " played";
                    } catch (Exception failure) {
                        message = error(failure);
                    }
                    String result = message;
                    home.main.post(
                            () -> {
                                if (ticket != generation) return;
                                busy = false;
                                status = result;
                                Log.i("Luma", result);
                                home.updateProgress();
                                if (manual) home.message(result);
                            });
                });
    }

    private static String error(Exception failure) {
        if (failure instanceof Denied)
            return "RetroAchievements declined the request. Check the username and Web API key.";
        if (failure instanceof Limited) return "RetroAchievements is busy. Try syncing later.";
        return "RetroAchievements unavailable. Showing cached progress.";
    }

    private int syncProgress(int ticket) throws Exception {
        SharedPreferences.Editor updates = earned.edit().clear();
        int offset = 0, count = 0;
        while (ticket == generation) {
            JSONObject response =
                    new JSONObject(request("GetUserCompletionProgress", "c=500&o=" + offset));
            JSONArray games = response.getJSONArray("Results");
            for (int i = 0; i < games.length(); i++) {
                JSONObject row = games.getJSONObject(i);
                updates.putInt("game/" + row.getInt("GameID"), row.getInt("NumAwarded"));
                count += row.getInt("NumAwarded");
            }
            offset += games.length();
            if (games.length() == 0 || offset >= response.getInt("Total")) break;
        }
        if (ticket == generation)
            updates.putInt("total", count).putLong("time", System.currentTimeMillis()).apply();
        return offset;
    }

    private int match(Platform system, List<Entry> games) throws Exception {
        Map<String, List<Entry>> local = new HashMap<>();
        for (Entry item : games) {
            if (item.system != system) continue;
            if (Thread.interrupted()) throw new InterruptedException();
            String stamp = item.key + "/" + item.rom.length() + "/" + item.rom.lastModified();
            String hash = hashes.getString(stamp, null);
            if (hash == null) {
                try {
                    hash = RomHash.compute(system, item.rom);
                } catch (IOException ignored) {
                    continue;
                }
                hashes.edit().putString(stamp, hash).apply();
            }
            local.computeIfAbsent(hash, k -> new ArrayList<>()).add(item);
        }
        JSONArray catalog = catalog(system.consoleId);
        int matched = 0;
        SharedPreferences.Editor save = ids.edit();
        for (Entry e : games) if (e.system == system) save.remove(e.key);
        for (int i = 0; i < catalog.length(); i++) {
            JSONObject game = catalog.getJSONObject(i);
            JSONArray list = game.optJSONArray("Hashes");
            if (list == null) continue;
            for (int j = 0; j < list.length(); j++) {
                List<Entry> items = local.remove(list.getString(j).toLowerCase(Locale.ROOT));
                if (items == null) continue;
                int id = game.getInt("ID");
                for (Entry item : items) save.putInt(item.key, id);
                save.putInt("total/" + id, game.getInt("NumAchievements"));
                matched += items.size();
            }
        }
        save.apply();
        Log.i("Luma", system.label + " matched " + matched + " sets");
        return matched;
    }

    private JSONArray catalog(int console) throws Exception {
        File cache = new File(home.getFilesDir(), "catalog-" + console + ".json");
        if (cache.isFile() && System.currentTimeMillis() - cache.lastModified() < WEEK) {
            try {
                return new JSONArray(
                        new String(Files.readAllBytes(cache.toPath()), StandardCharsets.UTF_8));
            } catch (JSONException invalid) {
                /* Replace interrupted writes. */
            }
        }
        String response = request("GetGameList", "i=" + console + "&f=1&h=1");
        JSONArray catalog = new JSONArray(response);
        if (catalog.length() == 0) throw new IOException("Empty catalog");
        Files.write(cache.toPath(), response.getBytes(StandardCharsets.UTF_8));
        return catalog;
    }

    void list(Entry game, Consumer<String> callback) {
        int id = ids.getInt(game.key, 0);
        if (id == 0) {
            callback.accept("No matched set for this ROM.");
            return;
        }
        int ticket = generation;
        worker.execute(
                () -> {
                    String text;
                    try {
                        JSONObject response =
                                new JSONObject(request("GetGameInfoAndUserProgress", "g=" + id));
                        JSONObject badges = response.getJSONObject("Achievements");
                        List<String> rows = new ArrayList<>();
                        for (Iterator<String> keys = badges.keys(); keys.hasNext(); ) {
                            JSONObject badge = badges.getJSONObject(keys.next());
                            boolean unlocked =
                                    !badge.isNull("DateEarned")
                                            || !badge.isNull("DateEarnedHardcore");
                            int points = badge.getInt("Points");
                            rows.add(
                                    (unlocked ? "✓  " : "○  ")
                                            + badge.getString("Title")
                                            + "   ·   "
                                            + points
                                            + (points == 1 ? " pt\n" : " pts\n")
                                            + badge.getString("Description"));
                        }
                        rows.sort(
                                Comparator.comparing((String row) -> !row.startsWith("✓"))
                                        .thenComparing(Comparator.naturalOrder()));
                        text = String.join("\n\n", rows);
                        if (ticket == generation) {
                            int awarded = response.getInt("NumAwardedToUser");
                            int before = earned.getInt("game/" + id, 0);
                            earned.edit()
                                    .putInt("game/" + id, awarded)
                                    .putInt(
                                            "total",
                                            Math.max(
                                                    0,
                                                    earned.getInt("total", 0) + awarded - before))
                                    .apply();
                            ids.edit()
                                    .putInt(
                                            "total/" + id,
                                            response.optInt("NumAchievements", badges.length()))
                                    .apply();
                        }
                    } catch (Exception failure) {
                        text = error(failure);
                    }
                    String result = text;
                    home.main.post(
                            () -> {
                                if (ticket == generation) {
                                    callback.accept(result);
                                    home.updateProgress();
                                }
                            });
                });
    }

    private static class Denied extends IOException {}

    private static class Limited extends IOException {}

    private String request(String api, String args) throws Exception {
        long delay = nextRequest - android.os.SystemClock.elapsedRealtime();
        if (delay > 0) Thread.sleep(delay);
        nextRequest = android.os.SystemClock.elapsedRealtime() + 1250;
        String query = args + "&y=" + Uri.encode(account.apiKey());
        if (!api.equals("GetGameList")) query += "&u=" + Uri.encode(account.username());
        URL url =
                java.net
                        .URI
                        .create("https://retroachievements.org/API/API_" + api + ".php?" + query)
                        .toURL();
        HttpsURLConnection connection = (HttpsURLConnection) url.openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(10000);
        connection.setReadTimeout(20000);
        connection.setRequestProperty("User-Agent", "Luma/0.5 (Android handheld frontend)");
        try {
            int code = connection.getResponseCode();
            if (code == 401 || code == 403 || code == 400 || code == 404) throw new Denied();
            if (code == 429) throw new Limited();
            if (code != 200) throw new IOException();
            try (InputStream input = connection.getInputStream();
                    ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[16384];
                for (int n; (n = input.read(buffer)) != -1; ) {
                    if (out.size() + n > 32 * 1024 * 1024) throw new IOException();
                    out.write(buffer, 0, n);
                }
                return out.toString("UTF-8");
            }
        } finally {
            connection.disconnect();
        }
    }

    void close() {
        generation++;
        worker.shutdownNow();
    }
}
