package com.atakmap.android.mapdepot;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;

/**
 * What the depot publishes, as the plugin sees it.
 *
 * Two documents: a catalog listing regions, and a manifest per region listing the
 * cells that region needs. Cells are stored once and named by their own geography,
 * so a cell on a state line is one object referenced by two manifests rather than
 * two copies.
 */
public final class Depot {

    private Depot() {
    }

    /**
     * A cell key becomes a filesystem path and a URL, and it arrives from the
     * network, so it is matched against the closed form it is drawn from before it
     * is allowed to be either. The SHA-256 alongside it is no defence here, because
     * it comes from the same document.
     */
    private static final Pattern CELL_KEY =
            Pattern.compile("[we]\\d{3}/[ns]\\d{2}\\.dt2");

    /** Same reasoning for a base map id, which becomes a filename on the device. */
    /**
     * A map id becomes a query parameter on data.fs.usda.gov. Letters, digits,
     * spaces, periods and hyphens are everything the Forest Service uses; an
     * ampersand or equals here would append a parameter of someone else's
     * choosing.
     */
    // Commas are in here because forests have them: "Grand Mesa, Uncompahgre and
    // Gunnison National Forests" was rejected on every catalog load and was
    // therefore invisible and undownloadable, while the Forest Service serves it
    // perfectly well. The value is URL-encoded before it reaches a query string,
    // so a comma cannot separate a parameter; the pattern is defence in depth,
    // not the escaping.
    // The underscore is for the 100K series, whose gateway names are
    // "<cell>_<state>"; still nothing that can end a query value or start
    // another one.
    private static final Pattern MAP_ID = Pattern.compile("[A-Za-z0-9 .,'_-]{1,120}");

    /**
     * A region id becomes part of a filename in the cache directory, so it is
     * held to the same closed alphabet as every other id here. Uppercase is
     * allowed because these are postal codes: US-CA, CA-AB.
     */
    private static final Pattern REGION_ID =
            Pattern.compile("[A-Za-z0-9][A-Za-z0-9-]{0,63}");

    /**
     * A manifest path is appended to the depot URL. It cannot reach another host
     * -- it is always appended after a slash, so the authority has already been
     * parsed -- but it has no business containing a traversal either.
     */
    private static final Pattern MANIFEST_PATH =
            Pattern.compile("[A-Za-z0-9][A-Za-z0-9._/-]{0,191}");

    /** ArcGIS Online issues 32 hex characters and nothing else. */
    private static final Pattern AGOL_ID = Pattern.compile("[0-9a-f]{32}");

    // 128, not 64. The limit exists to bound something that becomes a filename
    // and a URL path segment, not to be tight for its own sake -- and at 64 it
    // silently dropped seventeen ranger district maps whose names are genuinely
    // long ("Samuel R. McKelvie National Forest and Nebraska National Forest -
    // East"). A rejected id is a map the operator cannot download.
    private static final Pattern SOURCE_ID =
            Pattern.compile("[a-z0-9][a-z0-9-]{0,127}");

    /** True when {@code s} could be a region id. For {@link Provision}. */
    static boolean validRegionId(String s) {
        return s != null && REGION_ID.matcher(s).matches();
    }

    /** True when {@code s} could be a base map id. For {@link Provision}. */
    static boolean validSourceId(String s) {
        return s != null && SOURCE_ID.matcher(s).matches();
    }

    /** A downloadable region — a US state or a Canadian province. */
    public static final class Region {
        public final String id;
        public final String name;
        public final String country;
        public final String manifestPath;
        public final int cellCount;
        public final int needCount;
        /** True when the depot holds every cell this region needs. */
        public final boolean complete;
        public final long downloadBytes;

        /** Size once fully installed. Not what this device holds -- see {@link #held}. */
        public final long fullBytes;

        /** Cell keys ("w116/n33.dt2"), so the device can be asked what it has. */
        public final List<String> cells = new ArrayList<>();

        /** Bytes of this region actually present on the device. */
        private long heldBytes;

        /** Cells of this region actually present on the device. */
        private int heldCells;

        Region(JSONObject o) {
            id = o.optString("id");
            name = o.optString("name", id);
            country = o.optString("country", "");
            manifestPath = o.optString("manifest");
            cellCount = o.optInt("cellCount");
            needCount = o.optInt("needCount", o.optInt("cellCount"));
            complete = o.optBoolean("complete", false);
            downloadBytes = o.optLong("downloadBytes");
            fullBytes = o.optLong("bytes");

            final JSONArray keys = o.optJSONArray("cells");
            if (keys != null)
                for (int i = 0; i < keys.length(); i++) {
                    final String k = keys.optString(i);
                    if (CELL_KEY.matcher(k).matches())
                        cells.add(k);
                }

            // Checked as strictly as every other id in this file. This one was
            // written first and was long the exception: only tested for
            // emptiness, while becoming a filename in ATAK's cache directory.
            if (!REGION_ID.matcher(id).matches())
                throw new IllegalArgumentException("invalid region id: " + id);
            if (!MANIFEST_PATH.matcher(manifestPath).matches()
                    || manifestPath.contains(".."))
                throw new IllegalArgumentException(
                        "region " + id + " has an unusable manifest path");
        }

        /**
         * Works out what this device holds, from one scan of the DTED tree.
         *
         * A cell counts as held only at its full length: a truncated .dt2 reads
         * as valid to ATAK and quietly poisons line of sight, so a short file is
         * treated as absent and will be fetched again.
         */
        public void measureAgainst(java.util.Map<String, Long> onDevice) {
            heldBytes = 0;
            heldCells = 0;
            for (String key : cells) {
                final Long len = onDevice.get(key);
                if (len != null && len > 0) {
                    heldBytes += len;
                    heldCells++;
                }
            }
        }

        public long held() {
            return heldBytes;
        }

        public boolean fullyHeld() {
            return !cells.isEmpty() && heldCells == cells.size();
        }

        /**
         * What the operator is deciding is whether to spend the download, so the
         * row leads with what they already hold. Cell counts and compressed
         * transfer sizes are engineering detail.
         *
         * "Partial" here means the depot itself does not have the whole region --
         * Alaska above 60 degrees, most of Canada. That is a different statement
         * from "you have some of it", and conflating the two is what made every
         * row claim an install that had never happened.
         */
        public String describe() {
            final String whole = Depot.bytes(fullBytes);
            final String suffix = complete ? "" : " · Partial";

            if (cells.isEmpty())
                return whole + suffix;
            if (heldCells == 0)
                return whole + " to download" + suffix;
            if (fullyHeld())
                return "Installed · " + Depot.bytes(heldBytes) + suffix;

            // "1.7 GB of 1.8 GB" is what this used to say, and for a state
            // missing two cells out of sixty-eight the two numbers round to
            // look identical. What the operator can act on is the shortfall.
            return Depot.bytes(heldBytes) + " installed · "
                    + Depot.bytes(Math.max(0L, fullBytes - heldBytes))
                    + " missing" + suffix;
        }

        /** "US" / "CA" rendered for a person. */
        public String countryName() {
            if ("US".equals(country))
                return "United States";
            if ("CA".equals(country))
                return "Canada";
            return country;
        }
    }

    /**
     * A base map: one MOBAC map source XML, a few hundred bytes, that ATAK reads
     * to draw live imagery and to cache areas for offline use.
     */
    public static final class BaseMap {
        public final String id;
        public final String name;
        public final String category;
        /** For overlays: the heading it is listed under, "Roads, streets and POI" first. */
        public final String group;
        /** A heading row in the list, not a map: name only, no buttons. */
        public final boolean header;
        public final String description;
        public final String provider;
        public final String host;
        public final String rights;
        public final String maxZoom;
        public final String file;
        public final long bytes;
        public final String sha256;
        /**
         * Set when the tile server wants the operator's own API key (CARTO).
         * The depot's XML carries a {@code {$key}} slot and the installer fills it from the key stored under this
         * provider id, so the catalog never holds anyone's key.
         */
        public final String keyProvider;
        /** Where to get a key, or empty. Only https survives parsing. */
        public final String keyUrl;

        BaseMap(JSONObject o) {
            id = o.optString("id");
            if (!SOURCE_ID.matcher(id).matches())
                throw new IllegalArgumentException("invalid base map id: " + id);

            name = o.optString("name", id);
            category = o.optString("category", "Other");
            group = o.optString("group", "");
            header = false;
            description = o.optString("description", "");
            provider = o.optString("provider", "");
            host = o.optString("host", "");
            rights = o.optString("rights", "unverified");
            maxZoom = o.optString("maxZoom", "");
            file = o.optString("file");
            bytes = o.optLong("bytes");
            sha256 = o.optString("sha256");

            if (file.isEmpty() || sha256.length() != 64)
                throw new IllegalArgumentException(
                        "base map " + id + " has no file or digest");

            final String kp = o.optString("keyProvider", "");
            // Becomes a preference name, so it is held to the same closed
            // pattern as an id rather than trusted.
            if (!kp.isEmpty() && !SOURCE_ID.matcher(kp).matches())
                throw new IllegalArgumentException(
                        "base map " + id + " has an invalid key provider");
            keyProvider = kp;
            final String ku = o.optString("keyUrl", "");
            keyUrl = ku.startsWith("https://") ? ku : "";
        }

        private BaseMap(String heading) {
            id = "header:" + heading;
            name = heading;
            category = "";
            group = heading;
            header = true;
            description = "";
            provider = "";
            host = "";
            rights = "";
            maxZoom = "";
            file = "";
            bytes = 0L;
            sha256 = "";
            keyProvider = "";
            keyUrl = "";
        }

        /** Whether installing needs an API key from the operator. */
        public boolean needsKey() {
            return !keyProvider.isEmpty();
        }

        /** A heading row for the sectioned overlay list. */
        public static BaseMap heading(String title) {
            return new BaseMap(title);
        }

        /** What the row says under the name: where the tiles come from. */
        public String describe() {
            final StringBuilder sb = new StringBuilder();
            if (!description.isEmpty())
                sb.append(description);
            else if (!host.isEmpty())
                sb.append(host);
            if (!maxZoom.isEmpty())
                sb.append(sb.length() > 0 ? " · " : "").append("zoom ")
                        .append(maxZoom);
            return sb.toString();
        }

        /**
         * The filename ATAK stores it under, and with it which reader picks the
         * source up: {@code .xml} is a MOBAC source, {@code .json} a streaming
         * config for the provider behind ATAK's own "TAK Maps".
         */
        public String fileName() {
            return id + (file.endsWith(".json") ? ".json" : ".xml");
        }

        /**
         * Whether this draws on top of the map rather than being the map,
         * which decides the folder it is installed to. ATAK treats a map
         * source XML in {@code imagery/mobile/mapsources} as a base map,
         * something you switch to, and the same file in {@code grg/} as an
         * image overlay, something you switch on over whatever is selected.
         * Measured on 5.8: the roads overlay picked from the base map list
         * replaced the satellite imagery; moved to {@code grg/} it drew on top.
         *
         * The category is the catalog's word that the tiles are transparent
         * (the ingest fetches one and measures its alpha). A streaming config
         * carries its own overlay flag and stays where ATAK's provider reads it.
         */
        public boolean overlay() {
            return "Overlay".equalsIgnoreCase(category) && !file.endsWith(".json");
        }
    }

    /** One elevation cell: a one-degree square, gzipped on the wire. */
    public static final class Cell {
        public final String key;
        public final long bytes;
        public final long gzBytes;
        public final String sha256;

        Cell(JSONObject o) {
            key = o.optString("key");
            if (!CELL_KEY.matcher(key).matches())
                throw new IllegalArgumentException("invalid cell key: " + key);

            bytes = o.optLong("bytes");
            gzBytes = o.optLong("gzBytes");
            sha256 = o.optString("sha256");

            if (sha256.length() != 64)
                throw new IllegalArgumentException(
                        "cell " + key + " has no usable digest");
        }

        /** "w116/n33.dt2" -> "n33.dt2", the name ATAK stores it under. */
        public String fileName() {
            return key.substring(key.indexOf('/') + 1);
        }

        /** "w116/n33.dt2" -> "w116", the longitude directory. */
        public String dirName() {
            return key.substring(0, key.indexOf('/'));
        }
    }

    /** A region's full cell list. */
    public static final class Manifest {
        public final String id;
        public final String name;
        public final List<Cell> cells;
        public final long downloadBytes;
        public final long installedBytes;

        Manifest(JSONObject o) {
            id = o.optString("id");
            name = o.optString("name", id);
            downloadBytes = o.optLong("downloadBytes");
            installedBytes = o.optLong("bytes");

            final List<Cell> list = new ArrayList<>();
            final JSONArray arr = o.optJSONArray("cells");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    final JSONObject c = arr.optJSONObject(i);
                    if (c == null)
                        continue;
                    // One malformed entry loses one cell, not the whole region.
                    try {
                        list.add(new Cell(c));
                    } catch (IllegalArgumentException bad) {
                        com.atakmap.coremap.log.Log.w("MapDepot",
                                "rejected cell in " + id + ": " + bad.getMessage());
                    }
                }
            }
            cells = Collections.unmodifiableList(list);
        }
    }

    /** Every region the depot offers, ordered for a human reading a list. */
    public static List<Region> parseCatalog(String json) throws Exception {
        final JSONObject root = new JSONObject(json);
        final JSONObject elevation = root.optJSONObject("elevation");
        if (elevation == null)
            throw new IllegalStateException("catalog has no elevation section");

        final JSONArray arr = elevation.optJSONArray("regions");
        if (arr == null)
            throw new IllegalStateException("catalog lists no regions");

        final List<Region> regions = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            final JSONObject o = arr.optJSONObject(i);
            if (o == null)
                continue;
            try {
                regions.add(new Region(o));
            } catch (IllegalArgumentException bad) {
                com.atakmap.coremap.log.Log.w("MapDepot",
                        "rejected catalog entry: " + bad.getMessage());
            }
        }

        // The operator is looking for a place name, so sort by country then name
        // rather than by whatever order the generator emitted.
        Collections.sort(regions, new Comparator<Region>() {
            @Override
            public int compare(Region a, Region b) {
                final int c = a.country.compareTo(b.country);
                return c != 0 ? c : a.name.compareToIgnoreCase(b.name);
            }
        });
        return regions;
    }

    /**
     * The base maps on offer, grouped the way the catalog groups them. Ordered by
     * category then name so the list reads like a menu rather than a directory.
     */
    /**
     * A Forest Service basemap package -- one administrative unit's worth of the
     * vector basemap that replaced the retired raster FSTopo service.
     *
     * The package itself is not on our depot. These are 55 MB to 1.4 GB each,
     * 35.5 GB for the set, and the Forest Service reissues them; mirroring would
     * cost storage to hand out a staler copy than the operator can get direct.
     * So the catalog carries the ArcGIS Online item id and nothing else.
     */
    public static final class Forest implements Package, Located {
        public final String id;
        public final String name;
        public final String kind;
        public final long bytes;
        public final String agolId;
        private final double lat, lon;

        Forest(JSONObject o) {
            id = o.optString("id");
            if (!SOURCE_ID.matcher(id).matches())
                throw new IllegalArgumentException("invalid forest id: " + id);

            // This becomes a URL path segment on a host we do not control, so it
            // is checked against the exact shape ArcGIS Online issues rather than
            // trusted because it arrived over https.
            agolId = o.optString("agolId");
            if (!AGOL_ID.matcher(agolId).matches())
                throw new IllegalArgumentException(
                        "forest " + id + " has no usable item id");

            name = o.optString("name", id);
            kind = o.optString("kind", "forest");
            bytes = o.optLong("bytes");
            final double[] ll = latLon(o);
            lat = ll[0];
            lon = ll[1];
        }

        @Override
        public boolean located() {
            return !Double.isNaN(lat);
        }

        @Override
        public double lat() {
            return lat;
        }

        @Override
        public double lon() {
            return lon;
        }

        /** Where the package comes from. Built here so no caller can shape it. */
        @Override
        public String url() {
            return "https://www.arcgis.com/sharing/rest/content/items/"
                    + agolId + "/data";
        }

        @Override
        public String fileName() {
            return safeFileName(name, id, ".vtpk");
        }

        @Override
        public String legacyFileName() {
            return id + ".vtpk";
        }

        @Override
        public String destination() {
            return "imagery";
        }

        @Override
        public String describe() {
            return bytes > 0 ? Depot.bytes(bytes) : "size unknown";
        }

        @Override
        public String id() {
            return id;
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        public long bytes() {
            return bytes;
        }
    }

    /**
     * Something the depot names but does not host: a large file fetched from the
     * agency that publishes it, dropped into ATAK's imagery folder.
     *
     * Forest basemaps and ranger district maps differ in almost nothing the
     * installer cares about, so they share one, and the download machinery is
     * written once.
     */
    /**
     * A package that knows where it is, so a list can be sorted by distance
     * from the map. NaN means the catalog did not say, and such a row sorts
     * last rather than being dropped.
     */
    /**
     * A package that knows its own footprint. ATAK's tile sources do not: a
     * MOBAC XYZ dataset is registered with the full extent of its projection
     * ({@code MobacMapSourceLayerInfoSpi}), so asking the layer where a
     * flight is answers "the world". The catalog knows, from NOAA's TileJSON.
     */
    public interface Bounded {
        /** south, west, north, east in degrees; null when unknown. */
        double[] bounds();
    }

    /**
     * A package whose catalog entry names its digest. The package installer
     * checks only the byte count, which is all the Forest Service gateway
     * offers; a file the depot itself serves can do better, and a map source
     * XML tells ATAK where to fetch tiles from, so it should.
     */
    public interface Digested {
        /** Lowercase hex SHA-256, or empty when the catalog has none. */
        String sha256();
    }

    public interface Located {
        boolean located();

        double lat();

        double lon();
    }

    /** lat/lon out of a catalog entry, or NaN for absent or out of range. */
    static double[] latLon(JSONObject o) {
        final double la = o.optDouble("lat", Double.NaN);
        final double lo = o.optDouble("lon", Double.NaN);
        final boolean placed = la >= -90 && la <= 90 && lo >= -180 && lo <= 180;
        return new double[] { placed ? la : Double.NaN, placed ? lo : Double.NaN };
    }

    public interface Package {
        String id();

        String name();

        /** Where the file comes from. Built by the implementation so no caller shapes it. */
        String url();

        /**
         * The filename ATAK stores it under.
         *
         * This is not housekeeping: ATAK names a package layer after its file and
         * nothing else -- {@code CompactCacheDatasetDescriptorSpi} passes
         * {@code file.getName()} straight through as the layer name -- so the
         * filename is what the operator reads in the layer list. The extension is
         * also what the imagery scanner matches on, so it has to stay.
         */
        String fileName();

        /**
         * What earlier builds called the file, so an install made before the
         * names were readable is still recognised instead of downloaded again
         * under a new one.
         */
        String legacyFileName();

        /**
         * The directory under ATAK's root this belongs in, which decides what
         * kind of thing ATAK thinks it is.
         *
         * Not arbitrary: {@code ImageryFileTypeBase} assigns every format a path,
         * and that path is the classification. A {@code .pdf} is
         * {@code setPath("grg")} -- an image overlay that composites over
         * whatever base map the operator is already using. A {@code .vtpk} is
         * {@code setPath("native")} and belongs with the imagery, because it is a
         * base map in its own right. Putting a district map in the imagery folder
         * makes it something you switch to instead of something you switch on.
         */
        String destination();

        /** Size the server will send, or 0 when unknown. */
        long bytes();

        /** The line under the name in a row. */
        String describe();
    }

    /**
     * A Forest Service ranger district map -- the GeoPDF visitor map handed out
     * one at a time by the Forest Service Digital Maps site.
     *
     * ATAK registers PDF as an imagery type and bundles the GDAL PDF driver, and
     * these carry real OGC geospatial PDF structure, so one lands in the imagery
     * folder and scans in georeferenced with no conversion.
     */
    public static final class RecMap implements Package, Located {
        public final String id;
        public final String name;
        public final String unit;
        public final String state;
        public final long bytes;
        /** Which series this sheet belongs to, for the chooser: district, forest, regional, 100k, fstopo. */
        public final String kind;
        public final String scale;
        /**
         * Where the sheet is, for series too large to browse by name -- the
         * 100K and FSTopo sheets carry their centroid so the list can be
         * sorted by distance from the map. NaN when the catalog has none.
         */
        public final double lat, lon;
        private final String mapId;

        RecMap(JSONObject o, String series) {
            id = o.optString("id");
            if (!SOURCE_ID.matcher(id).matches())
                throw new IllegalArgumentException("invalid rec map id: " + id);

            // mapId goes into a query string on a host we do not control, so it
            // is held to printable ASCII without separators that could smuggle
            // another parameter in.
            mapId = o.optString("mapId");
            if (mapId.isEmpty() || !MAP_ID.matcher(mapId).matches())
                throw new IllegalArgumentException(
                        "rec map " + id + " has no usable map id");

            name = o.optString("name", id);
            unit = o.optString("unit", "");
            state = o.optString("state", "");
            bytes = o.optLong("bytes");
            kind = o.optString("kind", "");
            scale = o.optString("scale", "");
            final double[] ll = latLon(o);
            lat = ll[0];
            lon = ll[1];

            // Held to the same shape as mapId, and for the same reason: it is
            // now per-map catalog data going into a query string on a host we
            // do not control. URLEncoder alone would stop a smuggled
            // parameter, but the pattern is what the rest of this file relies
            // on and an unvalidated field here would be the odd one out.
            if (series == null || !MAP_ID.matcher(series).matches())
                throw new IllegalArgumentException(
                        "rec map " + id + " has no usable series: " + series);
            this.series = series;
        }

        private final String series;

        /** True when the catalog says where this sheet is. */
        @Override
        public boolean located() {
            return !Double.isNaN(lat);
        }

        @Override
        public double lat() {
            return lat;
        }

        @Override
        public double lon() {
            return lon;
        }

        @Override
        public String id() {
            return id;
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        public String url() {
            return "https://data.fs.usda.gov/geodata/rastergateway/downloadMap.php"
                    + "?mapID=" + enc(mapId)
                    + "&mapType=pdf&seriesType=" + enc(series);
        }

        @Override
        public String fileName() {
            return safeFileName(name, id, ".pdf");
        }

        @Override
        public String legacyFileName() {
            return id + ".pdf";
        }

        @Override
        public String destination() {
            return "grg";
        }

        @Override
        public long bytes() {
            return bytes;
        }

        @Override
        public String describe() {
            final StringBuilder sb = new StringBuilder();
            if (!unit.isEmpty())
                sb.append(spaceCommas(unit));
            if (!state.isEmpty())
                sb.append(sb.length() > 0 ? " · " : "").append(state);
            sb.append(sb.length() > 0 ? " · " : "")
                    .append(bytes > 0 ? Depot.bytes(bytes) : "size unknown");
            return sb.toString();
        }

        /**
         * A district can span several forests, and the catalog lists them with
         * bare commas -- "Chattahoochee National Forest,Nantahala National
         * Forest". Everything else on the row is separated with a space, so the
         * run-together names are the one thing that looks like a mistake.
         *
         * Fixed here rather than in the catalog: the data is what the Forest
         * Service publishes, and a display problem belongs in the display.
         */
        private static String spaceCommas(String s) {
            return s.replaceAll(",\\s*", ", ");
        }
    }

    /**
     * A display name reduced to something safe to write to disk, keeping the
     * spaces and periods that make it readable ("Mt. Hood National Forest").
     * Anything outside the allowed set is dropped rather than substituted, so two
     * different names cannot collapse onto the same file.
     */
    private static String safeFileName(String display, String id, String ext) {
        final StringBuilder sb = new StringBuilder(display.length());
        for (int i = 0; i < display.length(); i++) {
            final char c = display.charAt(i);
            final boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == ' ' || c == '.'
                    || c == '-' || c == '(' || c == ')';
            if (ok)
                sb.append(c);
        }
        final String cleaned = sb.toString().trim();
        return (cleaned.isEmpty() ? id : cleaned) + ext;
    }

    private static String enc(String s) {
        try {
            return java.net.URLEncoder.encode(s, "UTF-8");
        } catch (java.io.UnsupportedEncodingException never) {
            throw new IllegalStateException(never);
        }
    }

    /**
     * The Forest Service series that arrived after the district maps:
     * Regional and 100K inline, and FSTopo as a count and a pointer, because
     * eighteen thousand quads are bigger than the rest of the catalog put
     * together and are fetched only when someone asks for them.
     *
     * Separate keys from {@code recmaps} on purpose: 1.4 and 1.5 in the
     * field read that section and would list every sheet with no chooser.
     */
    public static final class Sheets {
        public final List<RecMap> regional;
        public final List<RecMap> k100;
        public final int fstopoCount;
        public final long fstopoBytes;

        Sheets(List<RecMap> regional, List<RecMap> k100, int fstopoCount,
                long fstopoBytes) {
            this.regional = regional;
            this.k100 = k100;
            this.fstopoCount = fstopoCount;
            this.fstopoBytes = fstopoBytes;
        }

        public static final Sheets NONE = new Sheets(
                Collections.<RecMap>emptyList(), Collections.<RecMap>emptyList(), 0, 0L);
    }

    public static Sheets parseSheets(String json) throws Exception {
        final JSONObject root = new JSONObject(json);
        final JSONObject section = root.optJSONObject("sheets");
        if (section == null)
            return Sheets.NONE;
        final JSONObject fstopo = section.optJSONObject("fstopo");
        return new Sheets(
                sheetList(section.optJSONObject("regional")),
                sheetList(section.optJSONObject("100k")),
                fstopo == null ? 0 : Math.max(0, fstopo.optInt("count")),
                fstopo == null ? 0L : Math.max(0L, fstopo.optLong("bytes")));
    }

    /** The FSTopo file: {@code {"schema": 1, "maps": [...]}}, one entry per quad. */
    public static List<RecMap> parseSheetFile(String json) throws Exception {
        return sheetList(new JSONObject(json));
    }

    /**
     * Every sheet names its own series; there is no section default here,
     * because the district section's default is what sent 173 forest maps
     * to the wrong series once. An entry without one is rejected.
     */
    private static List<RecMap> sheetList(JSONObject section) {
        final JSONArray arr = section == null ? null : section.optJSONArray("maps");
        if (arr == null)
            return Collections.emptyList();
        final List<RecMap> out = new ArrayList<>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            final JSONObject o = arr.optJSONObject(i);
            if (o == null)
                continue;
            try {
                out.add(new RecMap(o, o.optString("series", null)));
            } catch (IllegalArgumentException bad) {
                com.atakmap.coremap.log.Log.w("MapDepot",
                        "rejected sheet: " + bad.getMessage());
            }
        }
        return out;
    }

    public static List<RecMap> parseRecMaps(String json) throws Exception {
        final JSONObject root = new JSONObject(json);
        final JSONObject section = root.optJSONObject("recmaps");
        if (section == null)
            return Collections.emptyList();

        // Section-level default, kept for a catalog that names the series once
        // for the whole list. Each map may override it, and most do: a
        // whole-forest sheet is series "Forest", a district sheet is series
        // "Ranger District", and the Forest Service gateway answers 204 No
        // Content for the wrong pairing rather than an error anyone could read.
        // Applying the section default to every map sent all 173 whole-forest
        // maps to the district series, so not one of them could ever download.
        final String fallbackSeries = section.optString("series", "Ranger District");
        final JSONArray arr = section.optJSONArray("maps");
        if (arr == null)
            return Collections.emptyList();

        final List<RecMap> out = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            final JSONObject o = arr.optJSONObject(i);
            if (o == null)
                continue;
            try {
                out.add(new RecMap(o, o.optString("series", fallbackSeries)));
            } catch (IllegalArgumentException bad) {
                com.atakmap.coremap.log.Log.w("MapDepot",
                        "rejected rec map: " + bad.getMessage());
            }
        }
        Collections.sort(out, new Comparator<RecMap>() {
            @Override
            public int compare(RecMap a, RecMap b) {
                return a.name.compareToIgnoreCase(b.name);
            }
        });
        return out;
    }

    public static List<Forest> parseForests(String json) throws Exception {
        final JSONObject root = new JSONObject(json);
        final JSONObject section = root.optJSONObject("forests");
        if (section == null)
            return Collections.emptyList();

        final JSONArray arr = section.optJSONArray("forests");
        if (arr == null)
            return Collections.emptyList();

        final List<Forest> out = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            final JSONObject o = arr.optJSONObject(i);
            if (o == null)
                continue;
            try {
                out.add(new Forest(o));
            } catch (IllegalArgumentException bad) {
                com.atakmap.coremap.log.Log.w("MapDepot",
                        "rejected forest: " + bad.getMessage());
            }
        }

        Collections.sort(out, new Comparator<Forest>() {
            @Override
            public int compare(Forest a, Forest b) {
                return a.name.compareToIgnoreCase(b.name);
            }
        });
        return out;
    }

    // ------------------------------------------------------------ storms

    /**
     * An event slug on storms.ngs.noaa.gov, or one the Maxar and CAP ingests
     * make, which becomes a depot path. 64, not 40: 1.13 refused
     * {@code maxar_spokane_washington_wildfire_aug_2026} (42) and fourteen
     * CAP and Maxar offline copies whose pack path ran past 40, so phones
     * never saw them (measured on dev 5.8, 2026-10-23).
     */
    private static final Pattern EVENT_ID = Pattern.compile("[a-z0-9_]{1,64}");

    /**
     * NOAA's tile set name, {@code 20250823b-rgb}; a CAP job, {@code cap-katy-tx-1};
     * a Maxar event half, {@code maxar-<event>-post}. Lowercase, digits, dashes.
     */
    private static final Pattern FLIGHT_ID =
            Pattern.compile("[a-z0-9][a-z0-9-]{0,63}");

    /** The depot path of a generated XML, and nothing else. */
    private static final Pattern STORM_FILE =
            Pattern.compile("storms/v1/[a-z0-9_]{1,64}/[a-z0-9-]{1,72}\\.(xml|mbtiles)");

    private static final Pattern ISO_DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");

    /**
     * One NOAA post-disaster imagery event: a hurricane, a flood, a fire, or a
     * year's worth of smaller ones. Its flights are the packages; the first
     * is the whole event as one multi-layer source.
     */
    public static final class Storm {
        public final String id;
        public final String name;
        public final int year;
        public final String kind;
        /** For a yearly set, the events it holds: "Texas Flooding, Maui Fire". */
        public final String detail;
        public final String first, last;
        /** Who flew it: "NOAA", "Civil Air Patrol", "Maxar". */
        public final String agency;
        /** south, west, north, east over every flight; null when the catalog has none. */
        public final double[] bounds;
        /** Each flight by date. A flight's offline copy is {@link Flight#pack}. */
        public final List<Package> flights = new ArrayList<>();

        Storm(JSONObject o) {
            id = o.optString("id");
            if (!EVENT_ID.matcher(id).matches())
                throw new IllegalArgumentException("invalid storm id: " + id);
            name = o.optString("name", id);
            year = o.optInt("year");
            kind = o.optString("kind", "other");
            detail = o.optString("detail", "");
            first = o.optString("first", "");
            last = o.optString("last", "");
            agency = o.optString("agency", "NOAA");
            bounds = box(o.optJSONArray("bounds"));

            final JSONArray arr = o.optJSONArray("flights");
            final List<Flight> each = new ArrayList<>();
            if (arr != null)
                for (int i = 0; i < arr.length(); i++) {
                    final JSONObject f = arr.optJSONObject(i);
                    if (f == null)
                        continue;
                    try {
                        each.add(new Flight(f, this, false));
                    } catch (IllegalArgumentException bad) {
                        com.atakmap.coremap.log.Log.w("MapDepot",
                                "rejected flight: " + bad.getMessage());
                    }
                }
            if (each.isEmpty())
                throw new IllegalArgumentException("storm " + id + " has no flights");

            // No "All flights" row: the operator found it confusing beside the
            // flights it duplicates (2026-10-11). The catalog may still carry
            // an "all" entry for older plugins; it is ignored here.
            flights.addAll(each);
        }

        /** The offline copies the depot has built for this event's flights. */
        public List<Pack> packs() {
            final List<Pack> out = new ArrayList<>();
            for (Package p : flights)
                if (p instanceof Flight && ((Flight) p).pack != null)
                    out.add(((Flight) p).pack);
            return out;
        }

        /** How many actual flights, not counting the all-in-one row. */
        public int flightCount() {
            int n = 0;
            for (Package p : flights)
                if (p instanceof Flight && !((Flight) p).all)
                    n++;
            return n;
        }

        /** "Aug 22 – 23, 2025", or one date when there is one flight. */
        public String span() {
            if (!ISO_DATE.matcher(first).matches())
                return "";
            if (first.equals(last) || !ISO_DATE.matcher(last).matches())
                return prettyDate(first);
            if (first.substring(0, 7).equals(last.substring(0, 7)))
                return monthDay(first) + " – " + last.substring(8).replaceFirst("^0", "")
                        + ", " + first.substring(0, 4);
            if (first.substring(0, 4).equals(last.substring(0, 4)))
                return monthDay(first) + " – " + monthDay(last) + ", " + first.substring(0, 4);
            return prettyDate(first) + " – " + prettyDate(last);
        }
    }

    /**
     * One flight's tile set as an ATAK map source, or every flight of an
     * event as one multi-layer source. Always an overlay: a flight covers a
     * damaged area, not a state, and lands on top of whatever map the crew
     * already has.
     */
    /** TileJSON order (west, south, east, north) to south, west, north, east. */
    static double[] box(JSONArray b) {
        if (b == null || b.length() != 4)
            return null;
        final double w = b.optDouble(0), s = b.optDouble(1);
        final double e = b.optDouble(2), n = b.optDouble(3);
        if (Double.isNaN(w) || Double.isNaN(s) || Double.isNaN(e) || Double.isNaN(n)
                || s >= n || w >= e || s < -90 || n > 90 || w < -180 || e > 180)
            return null;
        return new double[] { s, w, n, e };
    }

    public static final class Flight implements Package, Located, Bounded, Digested {
        public final String id;
        public final String name;
        public final String date, letter, source;
        public final boolean all;
        public final String file;
        public final long bytes;
        public final String sha256;
        public final double lat, lon;
        public final Storm storm;
        private final double[] box;
        /** The offline copy of this flight, when the depot has built one. */
        public final Pack pack;
        /**
         * True when ATAK draws a real outline for the streamed source itself
         * (a WMS source carries its box; an XYZ source is the whole world),
         * so the plugin does not draw a second one.
         */
        public final boolean boxed;
        /** Cloud cover of the best pass, percent, or -1 when the source does not say. */
        public final int clouds;

        Flight(JSONObject o, Storm storm, boolean all) {
            this.storm = storm;
            this.all = all;
            id = all ? storm.id + "-all" : o.optString("id");
            if (!FLIGHT_ID.matcher(id).matches())
                throw new IllegalArgumentException("invalid flight id: " + id);
            name = o.optString("name", id);
            file = o.optString("file");
            if (!STORM_FILE.matcher(file).matches())
                throw new IllegalArgumentException("flight " + id + " has no usable file");
            bytes = o.optLong("bytes");
            sha256 = o.optString("sha256");
            date = o.optString("date", "");
            if (!all && !ISO_DATE.matcher(date).matches())
                throw new IllegalArgumentException("flight " + id + " has no date");
            letter = o.optString("letter", "");
            source = o.optString("source", "");
            boxed = o.optBoolean("boxed", false);
            clouds = o.has("clouds") && !o.isNull("clouds") ? o.optInt("clouds", -1) : -1;

            box = all ? storm.bounds : box(o.optJSONArray("bounds"));
            lat = box == null ? Double.NaN : (box[0] + box[2]) / 2.0;
            lon = box == null ? Double.NaN : (box[1] + box[3]) / 2.0;

            Pack p = null;
            final JSONObject pk = all ? null : o.optJSONObject("pack");
            if (pk != null) {
                try {
                    p = new Pack(pk, this);
                } catch (IllegalArgumentException bad) {
                    com.atakmap.coremap.log.Log.w("MapDepot",
                            "rejected pack for " + id + ": " + bad.getMessage());
                }
            }
            pack = p;
        }

        @Override
        public double[] bounds() {
            return box;
        }

        @Override
        public String sha256() {
            return sha256;
        }

        @Override
        public boolean located() {
            return !Double.isNaN(lat) && !Double.isNaN(lon);
        }

        @Override
        public double lat() {
            return lat;
        }

        @Override
        public double lon() {
            return lon;
        }

        @Override
        public String id() {
            return id;
        }

        @Override
        public String name() {
            return all ? "All flights" : name;
        }

        @Override
        public String url() {
            return DepotClient.baseUrl() + "/" + file;
        }

        /**
         * The XML's own {@code <name>} is the display name, and the file is
         * named the same, because ATAK lists an image overlay by the name
         * inside the XML and the go-to looks it up by the file.
         */
        @Override
        public String fileName() {
            return safeFileName(name, id, ".xml");
        }

        @Override
        public String legacyFileName() {
            return id + ".xml";
        }

        @Override
        public String destination() {
            return "grg";
        }

        @Override
        public long bytes() {
            return bytes;
        }

        @Override
        public String describe() {
            if (all)
                return storm.flightCount() + " flights · " + storm.span()
                        + " · streams as you pan";
            final StringBuilder sb = new StringBuilder(prettyDate(date));
            if (!letter.isEmpty())
                sb.append(" · flight ").append(letter);
            if (!source.isEmpty() && !"RGB".equalsIgnoreCase(source))
                sb.append(" · ").append(sourceName(source));
            if (clouds >= 0)
                sb.append(" · ").append(clouds).append("% cloud");
            if (pack != null)
                sb.append(" · offline copy ").append(Depot.bytes(pack.bytes));
            return sb.toString();
        }

        private static String sourceName(String s) {
            if ("CAP".equalsIgnoreCase(s))
                return "Civil Air Patrol";
            if ("MAXAR".equalsIgnoreCase(s))
                return "Maxar satellite";
            if ("USGS".equalsIgnoreCase(s))
                return "USGS";
            return s;
        }
    }

    /** Where the Sentinel-2 scene list and layer files come from; see tools/sattiles. */
    public static final String SAT_BASE = "https://cams.takwerx.org/sat";

    private static final Pattern SCENE_ID =
            Pattern.compile("^S2[ABC]_\\d{2}[A-Z]{3}_\\d{8}_\\d_L2A$");

    /** The two ways a Sentinel-2 scene is drawn, as the server names them. */
    public static final String STYLE_VISUAL = "visual";
    public static final String STYLE_SWIR = "swir";

    /**
     * One Sentinel-2 pass over the area, as one layer. The server holds the
     * layer file (a map source pointing at its own tile service), so this
     * installs like any other file: the plugin downloads a few hundred bytes
     * into {@code grg/} and ATAK streams the tiles as the map pans.
     */
    public static final class Scene implements Package, Located, Bounded {
        public final String scene;
        public final String style;
        public final String date;
        /** Cloud cover of the whole scene, percent, or -1 when the server does not say. */
        public final int clouds;
        /** The biggest town the scene covers, "Fresno, California", or empty. */
        public final String place;
        private final double[] box;
        private final String display;

        Scene(JSONObject o, String style) {
            scene = o.optString("id");
            if (!SCENE_ID.matcher(scene).matches())
                throw new IllegalArgumentException("invalid scene id: " + scene);
            if (!STYLE_VISUAL.equals(style) && !STYLE_SWIR.equals(style))
                throw new IllegalArgumentException("invalid scene style: " + style);
            this.style = style;
            final String dt = o.optString("datetime", "");
            date = dt.length() >= 10 ? dt.substring(0, 10) : "";
            if (!ISO_DATE.matcher(date).matches())
                throw new IllegalArgumentException("scene " + scene + " has no date");
            final double c = o.optDouble("cloud", -1);
            clouds = c < 0 ? -1 : (int) Math.round(c);
            // Shown as text only, so held to printable characters and a length.
            final String pl = o.optString("place", "").trim();
            place = pl.length() <= 80 && pl.matches("[\\p{L}\\p{N} .,'()-]*") ? pl : "";
            final JSONArray b = o.optJSONArray("bounds");
            box = b == null || b.length() != 4 ? null
                    : new double[] { b.optDouble(1), b.optDouble(0),
                            b.optDouble(3), b.optDouble(2) };
            // The server writes this same name into the layer file: ATAK lists an
            // image overlay by the name inside the XML, and finds it by the file.
            display = "Sentinel2 " + monthDay(date) + " " + viewLabel(style)
                    + " " + scene.substring(4, 9);
        }

        /** What ATAK's layer list and the file name call a view. */
        public static String viewLabel(String style) {
            return STYLE_SWIR.equals(style) ? "SWIR Fire View" : "True Color";
        }

        private Scene(Scene from, String style) {
            scene = from.scene;
            this.style = style;
            date = from.date;
            clouds = from.clouds;
            place = from.place;
            box = from.box;
            display = "Sentinel2 " + monthDay(date) + " " + viewLabel(style)
                    + " " + scene.substring(4, 9);
        }

        /** The same pass in the other view, so both can be held and switched. */
        public Scene otherView() {
            return new Scene(this, STYLE_SWIR.equals(style) ? STYLE_VISUAL : STYLE_SWIR);
        }

        @Override
        public String id() {
            return "s2-" + style + "-" + scene;
        }

        @Override
        public String name() {
            return display;
        }

        @Override
        public String url() {
            return SAT_BASE + "/layer/" + style + "/" + scene + ".xml";
        }

        @Override
        public String fileName() {
            return safeFileName(display, id(), ".xml");
        }

        @Override
        public String legacyFileName() {
            return fileName();
        }

        @Override
        public String destination() {
            return "grg";
        }

        @Override
        public long bytes() {
            return 0;
        }

        @Override
        public String describe() {
            final StringBuilder sb = new StringBuilder();
            if (!place.isEmpty())
                sb.append(place).append(" area · ");
            sb.append(prettyDate(date));
            final long days = daysAgo(date);
            if (days == 0)
                sb.append(" · today");
            else if (days == 1)
                sb.append(" · yesterday");
            else if (days > 1)
                sb.append(" · ").append(days).append(" days ago");
            if (clouds >= 0)
                sb.append(" · ").append(clouds).append("% cloud");
            return sb.toString();
        }

        @Override
        public double[] bounds() {
            return box;
        }

        @Override
        public boolean located() {
            return box != null;
        }

        @Override
        public double lat() {
            return box == null ? Double.NaN : (box[0] + box[2]) / 2.0;
        }

        @Override
        public double lon() {
            return box == null ? Double.NaN : (box[1] + box[3]) / 2.0;
        }

        private static long daysAgo(String iso) {
            try {
                final java.text.SimpleDateFormat f =
                        new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US);
                f.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
                final long then = f.parse(iso).getTime();
                return Math.max(0L, (System.currentTimeMillis() - then) / 86400000L);
            } catch (java.text.ParseException bad) {
                return -1;
            }
        }
    }

    /** The server's scene list, newest first; one malformed entry is dropped, not fatal. */
    public static List<Scene> parseScenes(String json, String style) throws JSONException {
        final JSONArray a = new JSONArray(json);
        final List<Scene> out = new ArrayList<>();
        for (int i = 0; i < a.length(); i++) {
            try {
                out.add(new Scene(a.getJSONObject(i), style));
            } catch (IllegalArgumentException | JSONException bad) {
                com.atakmap.coremap.log.Log.w("MapDepot", "rejected scene: " + bad.getMessage());
            }
        }
        return out;
    }

    /**
     * A flight's tiles, harvested into one MBTiles file so the flight draws
     * with no signal. Lands in {@code grg/} beside the streamed flight, in
     * the stack the roads overlay draws over.
     */
    public static final class Pack implements Package, Located, Bounded, Digested {
        public final Flight flight;
        public final String file;
        public final long bytes;
        public final String sha256;
        public final int maxZoom;
        public final int tiles;

        Pack(JSONObject o, Flight flight) {
            this.flight = flight;
            file = o.optString("file");
            if (!STORM_FILE.matcher(file).matches() || !file.endsWith(".mbtiles"))
                throw new IllegalArgumentException("no usable pack file");
            bytes = o.optLong("bytes");
            sha256 = o.optString("sha256");
            maxZoom = o.optInt("maxZoom");
            tiles = o.optInt("tiles");
            if (bytes <= 0 || sha256.length() != 64)
                throw new IllegalArgumentException("pack has no size or digest");
        }

        @Override
        public boolean located() {
            return flight.located();
        }

        @Override
        public double lat() {
            return flight.lat;
        }

        @Override
        public double lon() {
            return flight.lon;
        }

        @Override
        public double[] bounds() {
            return flight.bounds();
        }

        @Override
        public String sha256() {
            return sha256;
        }

        @Override
        public String id() {
            return flight.id + "-pack";
        }

        /** Indented under its flight; the em space survives the TextView. */
        @Override
        public String name() {
            return "\u2003Offline copy";
        }

        @Override
        public String url() {
            return DepotClient.baseUrl() + "/" + file;
        }

        /** Stem equals the MBTiles metadata name, which is what ATAK lists. */
        @Override
        public String fileName() {
            return safeFileName(flight.name + " offline", id(), ".mbtiles");
        }

        @Override
        public String legacyFileName() {
            return id() + ".mbtiles";
        }

        /**
         * grg, like the streamed flight: ATAK draws the Imagery tab's local
         * rasters above the GRG stack, so an offline copy filed as imagery
         * buried the roads overlay (2026-10-11, Port St. Joe). In the GRG
         * stack the roads GRG draws over it, which is the whole point of a
         * roads overlay on fresh imagery, and what Joe Elfelt's setup does.
         */
        @Override
        public String destination() {
            return "grg";
        }

        @Override
        public long bytes() {
            return bytes;
        }

        @Override
        public String describe() {
            return Depot.bytes(bytes) + " · " + detail(maxZoom) + " · works with no signal";
        }

        /** What a pixel covers at the pack's deepest zoom, in words a crew reads. */
        private static String detail(int z) {
            switch (z) {
                case 20: return "15 cm detail";
                case 19: return "30 cm detail";
                case 18: return "60 cm detail";
                case 17: return "1.2 m detail";
                case 16: return "2.4 m detail";
                case 15: return "4 m detail, context only";
                case 14: return "8 m detail, context only";
                default: return "zoom " + z;
            }
        }
    }

    private static final String[] MONTHS = { "Jan", "Feb", "Mar", "Apr", "May",
            "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec" };

    /** "2025-08-23" to "Aug 23, 2025"; anything else comes back as it was. */
    public static String prettyDate(String iso) {
        if (iso == null || !ISO_DATE.matcher(iso).matches())
            return iso == null ? "" : iso;
        return monthDay(iso) + ", " + iso.substring(0, 4);
    }

    private static String monthDay(String iso) {
        final int m = Integer.parseInt(iso.substring(5, 7));
        final String d = iso.substring(8).replaceFirst("^0", "");
        return (m >= 1 && m <= 12 ? MONTHS[m - 1] : iso.substring(5, 7)) + " " + d;
    }

    /** The storms section: when it was built, and the events newest first. */
    public static final class Storms {
        public final String builtAt;
        public final List<Storm> events;

        Storms(String builtAt, List<Storm> events) {
            this.builtAt = builtAt;
            this.events = events;
        }

        public static final Storms NONE = new Storms("", Collections.<Storm>emptyList());
    }

    public static Storms parseStorms(String json) throws Exception {
        final JSONObject root = new JSONObject(json);
        final JSONObject section = root.optJSONObject("storms");
        if (section == null)
            return Storms.NONE;
        final JSONArray arr = section.optJSONArray("events");
        final List<Storm> out = new ArrayList<>();
        if (arr != null)
            for (int i = 0; i < arr.length(); i++) {
                final JSONObject o = arr.optJSONObject(i);
                if (o == null)
                    continue;
                try {
                    out.add(new Storm(o));
                } catch (IllegalArgumentException bad) {
                    com.atakmap.coremap.log.Log.w("MapDepot",
                            "rejected storm: " + bad.getMessage());
                }
            }
        // Newest first, which is the catalog's order too; sorted here so a
        // hand-edited catalog cannot put a 2018 storm at the top.
        Collections.sort(out, new Comparator<Storm>() {
            @Override
            public int compare(Storm a, Storm b) {
                return b.last.compareTo(a.last);
            }
        });
        return new Storms(section.optString("builtAt", ""), out);
    }

    /**
     * The catalog section that holds the base maps needing the operator's own
     * key (CARTO). It is a sibling of {@code basemaps}, not part of it, on
     * purpose: Map Depot 1.16 and older read {@code basemaps.sources} only, and
     * ignore every other key. A keyed row in {@code basemaps.sources} would be
     * listed by those phones, and Add would install the template with a literal
     * {@code {$key}} in the tile address, which CARTO answers with its
     * watermarked tile. Here only 1.17 and newer ever see the rows.
     */
    static final String KEYED_SECTION = "basemapsKeyed";

    public static List<BaseMap> parseBaseMaps(String json) throws Exception {
        final JSONObject root = new JSONObject(json);
        final List<BaseMap> maps = new ArrayList<>();
        final java.util.Set<String> seen = new java.util.HashSet<>();
        addBaseMaps(root.optJSONObject("basemaps"), maps, seen);
        addBaseMaps(root.optJSONObject(KEYED_SECTION), maps, seen);

        Collections.sort(maps, new Comparator<BaseMap>() {
            @Override
            public int compare(BaseMap a, BaseMap b) {
                final int c = a.category.compareToIgnoreCase(b.category);
                return c != 0 ? c : a.name.compareToIgnoreCase(b.name);
            }
        });
        return maps;
    }

    /**
     * One section's {@code sources} array into the list. A row that fails its
     * checks is skipped and logged, as before; an id already listed is skipped,
     * so a row in both sections shows once.
     */
    private static void addBaseMaps(JSONObject section, List<BaseMap> out,
            java.util.Set<String> seen) {
        if (section == null)
            return;
        final JSONArray arr = section.optJSONArray("sources");
        if (arr == null)
            return;
        for (int i = 0; i < arr.length(); i++) {
            final JSONObject o = arr.optJSONObject(i);
            if (o == null)
                continue;
            try {
                final BaseMap map = new BaseMap(o);
                if (seen.add(map.id))
                    out.add(map);
            } catch (IllegalArgumentException bad) {
                com.atakmap.coremap.log.Log.w("MapDepot",
                        "rejected base map: " + bad.getMessage());
            }
        }
    }

    public static Manifest parseManifest(String json) throws Exception {
        return new Manifest(new JSONObject(json));
    }

    /** Sizes an operator can act on: "679 MB", "1.7 GB". */
    public static String bytes(long n) {
        if (n >= 1024L * 1024L * 1024L)
            return String.format("%.1f GB", n / (1024.0 * 1024.0 * 1024.0));
        if (n >= 1024L * 1024L)
            return String.format("%.0f MB", n / (1024.0 * 1024.0));
        if (n >= 1024L)
            return String.format("%.0f KB", n / 1024.0);
        return n + " B";
    }
}
