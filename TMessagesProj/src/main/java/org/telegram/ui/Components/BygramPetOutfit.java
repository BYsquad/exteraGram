package org.telegram.ui.Components;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.R;
import org.telegram.messenger.LocaleController;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

final class BygramPetOutfit {
    private static final String ROOT = "bygram_flame/outfit/";
    static final int HUMANOID_FORM = 119;

    enum Category {
        HEADWEAR("headwear", R.string.BygramPetHat),
        HANDHELD("handheld", R.string.BygramPetHandheld),
        FACEWEAR("facewear", R.string.BygramPetFacewear),
        BUCKETS("buckets", R.string.BygramPetBuckets),
        TOPS("tops", R.string.BygramPetTops),
        BOTTOMS("bottoms", R.string.BygramPetBottoms),
        FORM("form", R.string.BygramPetForm);

        final String key;
        final int label;

        Category(String key, int label) {
            this.key = key;
            this.label = label;
        }

        boolean isClothing() {
            return this == TOPS || this == BOTTOMS;
        }
    }

    static String classicPortraitPath(boolean group, int level, boolean active) {
        return "bygram_flame/pet/" + (group ? "group" : "private") + "/level-" + level
                + "/placeholder/panel/" + (group ? "v1" : "v4") + "/" + (active ? "normal" : "frozen") + ".png";
    }

    static Bitmap loadForm(Context context, boolean group, int level, boolean humanoid, int sampleSize) {
        String path = humanoid ? ROOT + "form/" + (group ? "group" : "private") + "/level-" + level + ".png"
                : classicPortraitPath(group, level, true);
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = sampleSize;
        try (InputStream stream = context.getAssets().open(path)) {
            return BitmapFactory.decodeStream(stream, null, options);
        } catch (IOException error) {
            FileLog.e(error);
            return null;
        }
    }

    record Item(int id, String name, String russianName, Category category, float x, float y, float scale, int slot) {
        private static final int BUCKET_WITH_FINAL_ART = 7;

        boolean christmas() {
            return category == Category.BUCKETS && slot == 8;
        }

        boolean roundClothing() {
            return category.isClothing() && slot == 1;
        }

        String label() {
            if (LocaleController.getInstance().getCurrentLocale().getLanguage().equals("ru")) {
                return russianName;
            }
            String text = name.replace('_', ' ');
            return text.substring(0, 1).toUpperCase(Locale.ROOT) + text.substring(1);
        }

        Bitmap load(Context context, String variant, boolean finalBucket) {
            boolean useFinalArt = finalBucket && category == Category.BUCKETS
                    && (id >= 107 && id <= 109 || slot == BUCKET_WITH_FINAL_ART && !"thumbnails".equals(variant));
            if (christmas() && "widget".equals(variant)) variant = "panel";
            String folder = category.key + (useFinalArt ? "/appearance_5" : "");
            try (InputStream stream = context.getAssets().open(ROOT + folder + "/" + variant + "/" + name + ".png")) {
                return BitmapFactory.decodeStream(stream);
            } catch (IOException error) {
                FileLog.e(error);
                return null;
            }
        }
    }

    static final int MAX_OFFSET = 100;
    static final int MIN_SCALE = 50;
    static final int MAX_SCALE = 150;
    static final Placement DEFAULT_PLACEMENT = new Placement(0, 0, 100);

    record Placement(int x, int y, int scale) {}

    static Placement[] placements(JSONObject outfit) {
        Placement[] result = new Placement[Category.values().length];
        JSONObject placements = outfit == null ? null : outfit.optJSONObject("placements");
        for (Category category : Category.values()) {
            JSONArray value = placements == null ? null : placements.optJSONArray(category.key);
            result[category.ordinal()] = value == null || category == Category.FORM ? DEFAULT_PLACEMENT : new Placement(
                    Math.max(-MAX_OFFSET, Math.min(MAX_OFFSET, value.optInt(0))),
                    Math.max(-MAX_OFFSET, Math.min(MAX_OFFSET, value.optInt(1))),
                    Math.max(MIN_SCALE, Math.min(MAX_SCALE, value.optInt(2, 100))));
        }
        return result;
    }

    static final List<Item> ITEMS = loadCatalog();

    private static List<Item> loadCatalog() {
        List<Item> items = new ArrayList<>();
        try (InputStream stream = ApplicationLoader.applicationContext.getAssets().open(ROOT + "catalog.tsv");
             BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String[] fields = line.split("\t");
                items.add(new Item(Integer.parseInt(fields[0]), fields[2], fields[3],
                        Category.valueOf(fields[1].toUpperCase(Locale.ROOT)), Float.parseFloat(fields[4]),
                        Float.parseFloat(fields[5]), Float.parseFloat(fields[6]), Integer.parseInt(fields[7])));
            }
        } catch (IOException | RuntimeException error) {
            FileLog.e(error);
        }
        return items;
    }

    static Item find(Category category, int id) {
        if (id == 0) return null;
        for (Item item : ITEMS) {
            if (item.category() == category && item.id() == id) return item;
        }
        return null;
    }

    static int[] selections(JSONObject outfit) {
        int[] selected = new int[Category.values().length];
        if (outfit != null) {
            for (Category category : Category.values()) {
                selected[category.ordinal()] = outfit.optInt(category.key);
            }
        }
        return selected;
    }
}
