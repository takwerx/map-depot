package com.atakmap.android.mapdepot;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The content list an MDM pushes (ops #2527): what it reads as, and what is
 * left to fetch once it is matched to the catalog and to what the phone holds.
 */
public class ProvisionTest {

    private static final String SHA = new String(new char[64]).replace('\0', 'a');

    private static Depot.Region region(String id, String... cells)
            throws Exception {
        final StringBuilder c = new StringBuilder();
        for (String k : cells)
            c.append(c.length() == 0 ? "" : ",").append('"').append(k).append('"');
        final String json = "{\"schema\":1,\"elevation\":{\"regions\":[{\"id\":\""
                + id + "\",\"name\":\"" + id + "\",\"country\":\"US\","
                + "\"manifest\":\"v1/" + id + ".json\",\"cellCount\":"
                + cells.length + ",\"complete\":true,\"bytes\":100,"
                + "\"downloadBytes\":50,\"cells\":[" + c + "]}]}}";
        return Depot.parseCatalog(json).get(0);
    }

    private static Depot.BaseMap map(String id) throws Exception {
        final String json = "{\"basemaps\":{\"sources\":[{\"id\":\"" + id
                + "\",\"name\":\"" + id + "\",\"category\":\"Street\","
                + "\"file\":\"basemaps/v1/" + id + ".xml\",\"bytes\":10,"
                + "\"sha256\":\"" + SHA + "\"}]}}";
        return Depot.parseBaseMaps(json).get(0);
    }

    private static final Provision.Held NOTHING_HELD = new Provision.Held() {
        @Override
        public boolean basemap(Depot.BaseMap m) {
            return false;
        }
    };

    // ---------------------------------------------------------------- parsing

    @Test
    public void emptyAndMissingMeanOff() {
        assertTrue(Provision.parse(null).isEmpty());
        assertTrue(Provision.parse("").isEmpty());
        assertTrue(Provision.parse("  ,; \n ").isEmpty());
    }

    @Test
    public void commasSemicolonsAndSpacesAllSeparate() {
        final Provision.Wanted w = Provision.parse(
                "terrain:US-CA, terrain:US-NV;basemap:usgs-topo\nterrain:CA-AB");
        assertEquals(Arrays.asList("US-CA", "US-NV", "CA-AB"), w.terrain);
        assertEquals(Arrays.asList("usgs-topo"), w.basemaps);
        assertTrue(w.rejected.isEmpty());
    }

    @Test
    public void theKindIsNotCaseSensitive() {
        assertEquals(Arrays.asList("US-CA"),
                Provision.parse("Terrain:US-CA").terrain);
    }

    @Test
    public void unreadableItemsAreRejectedNotGuessed() {
        final Provision.Wanted w = Provision.parse(
                "US-CA terrain: terrain:../x basemap:UPPER terrain:a/b dted:US-CA");
        assertTrue(w.isEmpty());
        assertEquals(6, w.rejected.size());
    }

    @Test
    public void oneBadItemDoesNotLoseTheGoodOnes() {
        final Provision.Wanted w = Provision.parse("nonsense,terrain:US-CA");
        assertEquals(Arrays.asList("US-CA"), w.terrain);
        assertEquals(Arrays.asList("nonsense"), w.rejected);
    }

    @Test
    public void duplicatesCollapse() {
        final Provision.Wanted w = Provision.parse(
                "terrain:US-CA terrain:us-ca terrain:US-CA");
        assertEquals(1, w.terrain.size());
    }

    @Test
    public void aListPastTheLimitIsCut() {
        final StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Provision.MAX_ITEMS + 5; i++)
            sb.append("terrain:R").append(i).append(' ');
        final Provision.Wanted w = Provision.parse(sb.toString());
        assertEquals(Provision.MAX_ITEMS, w.terrain.size());
        assertEquals(5, w.rejected.size());
    }

    // ------------------------------------------------------------- resolving

    @Test
    public void aRegionTheDepotDoesNotHoldIsReportedUnknown() throws Exception {
        final Provision.Plan p = Provision.resolve(
                Provision.parse("terrain:US-ZZ basemap:nope"),
                Arrays.asList(region("US-CA", "w117/n33.dt2")),
                new ArrayList<Depot.BaseMap>(),
                new HashMap<String, Long>(), NOTHING_HELD);
        assertTrue(p.isEmpty());
        assertEquals(Arrays.asList("terrain:US-ZZ", "basemap:nope"), p.unknown);
    }

    @Test
    public void aRegionIsMatchedWithoutRegardToCase() throws Exception {
        final Provision.Plan p = Provision.resolve(
                Provision.parse("terrain:us-ca"),
                Arrays.asList(region("US-CA", "w117/n33.dt2")),
                new ArrayList<Depot.BaseMap>(),
                new HashMap<String, Long>(), NOTHING_HELD);
        assertEquals(1, p.regions.size());
        assertTrue(p.unknown.isEmpty());
    }

    @Test
    public void aRegionThePhoneHoldsInFullIsNotFetchedAgain() throws Exception {
        final Map<String, Long> onDevice = new HashMap<>();
        onDevice.put("w117/n33.dt2", 100L);
        onDevice.put("w117/n34.dt2", 100L);
        final Provision.Plan p = Provision.resolve(
                Provision.parse("terrain:US-CA"),
                Arrays.asList(region("US-CA", "w117/n33.dt2", "w117/n34.dt2")),
                new ArrayList<Depot.BaseMap>(), onDevice, NOTHING_HELD);
        assertTrue(p.isEmpty());
    }

    @Test
    public void aRegionWithOneCellMissingIsFetched() throws Exception {
        final Map<String, Long> onDevice = new HashMap<>();
        onDevice.put("w117/n33.dt2", 100L);
        final Provision.Plan p = Provision.resolve(
                Provision.parse("terrain:US-CA"),
                Arrays.asList(region("US-CA", "w117/n33.dt2", "w117/n34.dt2")),
                new ArrayList<Depot.BaseMap>(), onDevice, NOTHING_HELD);
        assertEquals(1, p.regions.size());
    }

    @Test
    public void aBaseMapIsFetchedOnlyWhenMissing() throws Exception {
        final List<Depot.BaseMap> maps = Arrays.asList(map("usgs-topo"));
        final Provision.Plan missing = Provision.resolve(
                Provision.parse("basemap:usgs-topo"),
                new ArrayList<Depot.Region>(), maps,
                new HashMap<String, Long>(), NOTHING_HELD);
        assertEquals(1, missing.maps.size());

        final Provision.Plan held = Provision.resolve(
                Provision.parse("basemap:usgs-topo"),
                new ArrayList<Depot.Region>(), maps,
                new HashMap<String, Long>(), new Provision.Held() {
                    @Override
                    public boolean basemap(Depot.BaseMap m) {
                        return true;
                    }
                });
        assertFalse(held.maps.size() > 0);
    }

    // ---------------------------------------------------------- id stability

    /**
     * The ids an MDM list names must keep working: the regional and base map
     * id shapes that the parser accepts are the contract (docs/MANAGED_CONFIG.md,
     * and docs/stable-ids.txt checked against the live catalog by
     * tools/check_ids.py). Changing either pattern would orphan every list in
     * the field.
     */
    @Test
    public void everyIdInTheSnapshotStillParses() throws Exception {
        final java.io.File f = new java.io.File("../docs/stable-ids.txt");
        final List<String> lines = java.nio.file.Files.readAllLines(f.toPath(),
                java.nio.charset.StandardCharsets.UTF_8);
        int n = 0;
        for (String line : lines) {
            final String t = line.trim();
            if (t.isEmpty() || t.startsWith("#"))
                continue;
            final Provision.Wanted w = Provision.parse(t);
            assertTrue(t + " no longer parses", w.rejected.isEmpty());
            assertEquals(t, 1, w.terrain.size() + w.basemaps.size());
            n++;
        }
        assertTrue("the snapshot is empty", n > 50);
    }
}
