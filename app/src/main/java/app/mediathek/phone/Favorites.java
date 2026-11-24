package app.mediathek.phone;

import org.json.JSONArray;
import org.json.JSONObject;

/** Favorites list as the page stores it: a JSON array of items, newest first. */
final class Favorites {
    private Favorites() {}

    /**
     * Returns the new list JSON with the item added in front, or null if the item
     * (same id) is already in it or has no id.
     */
    static String add(String favsJson, String itemJson) throws Exception {
        JSONObject item = new JSONObject(itemJson);
        String id = item.optString("id");
        if (id.isEmpty()) return null;
        JSONArray old = (favsJson == null || favsJson.isEmpty()) ? new JSONArray() : new JSONArray(favsJson);
        for (int i = 0; i < old.length(); i++) {
            if (id.equals(old.getJSONObject(i).optString("id"))) return null;
        }
        JSONArray out = new JSONArray();
        out.put(item);
        for (int i = 0; i < old.length(); i++) out.put(old.get(i));
        return out.toString();
    }
}
