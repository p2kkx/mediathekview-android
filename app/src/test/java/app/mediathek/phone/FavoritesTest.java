package app.mediathek.phone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.json.JSONArray;
import org.junit.Test;

public class FavoritesTest {
    @Test
    public void addsToEmptyList() throws Exception {
        JSONArray r = new JSONArray(Favorites.add("", "{\"id\":\"a\",\"title\":\"A\"}"));
        assertEquals(1, r.length());
        assertEquals("A", r.getJSONObject(0).getString("title"));
    }

    @Test
    public void newestComesFirst() throws Exception {
        String one = Favorites.add("[]", "{\"id\":\"a\"}");
        JSONArray two = new JSONArray(Favorites.add(one, "{\"id\":\"b\"}"));
        assertEquals("b", two.getJSONObject(0).getString("id"));
        assertEquals("a", two.getJSONObject(1).getString("id"));
    }

    @Test
    public void alreadyFavoriteGivesNull() throws Exception {
        assertNull(Favorites.add("[{\"id\":\"a\"}]", "{\"id\":\"a\",\"title\":\"again\"}"));
    }

    @Test
    public void itemWithoutIdIsRejected() throws Exception {
        assertNull(Favorites.add("[]", "{\"title\":\"no id\"}"));
    }

    @Test
    public void keepsAllFieldsOfTheItem() throws Exception {
        JSONArray r = new JSONArray(Favorites.add("[]", "{\"id\":\"a\",\"url_video\":\"u\",\"duration\":60}"));
        assertEquals("u", r.getJSONObject(0).getString("url_video"));
        assertEquals(60, r.getJSONObject(0).getInt("duration"));
    }
}
