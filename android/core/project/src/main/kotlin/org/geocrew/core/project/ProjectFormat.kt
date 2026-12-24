package org.geocrew.core.project

/**
 * How a project is laid out (ADR 0004): a folder `工程/<name>/` under the GeoCrew
 * folder, holding `<name>.gpkg` and `附件/`. The GeoPackage keeps GeoCrew's own
 * tables next to the layers: the format version and the project's id, the
 * layers' ids and templates, and a stable id for every field, so renaming a
 * field does not upset merging (ADR 0008).
 */
object ProjectFormat {
    /** The format this app writes. It opens this one and older ones, never newer. */
    const val VERSION = 1

    const val PROJECTS = "工程"
    const val ATTACHMENTS = "附件"

    /** The folder in a project's folder where its daily snapshots go (ADR 0004), named by their dates. */
    const val SNAPSHOTS = "快照"

    const val PROJECT_TABLE = "geocrew_project"

    /** The key in it that says rasters and basemaps have places among the layers (ADR 0017): their sort in the display table is one numbering with the layers'. */
    const val TREE_KEY = "tree"
    const val LAYERS_TABLE = "geocrew_layers"
    const val FIELDS_TABLE = "geocrew_fields"

    /**
     * How each layer shows on the map: its place in the layer list (the first
     * drawn on top) among the nodes beside it, whether it shows and how opaque
     * it is, and the group it is in ([parent], group:<id>; none at the top).
     * Basemaps and groups have rows too, as basemap:<id> and group:<id>. Made
     * when first needed, so older projects open without being written to; the
     * parent column is added when a layer first goes into a group.
     */
    const val DISPLAY_TABLE = "geocrew_layer_display"
    const val DISPLAY_SCHEMA = "CREATE TABLE IF NOT EXISTS $DISPLAY_TABLE " +
        "(layer_id TEXT PRIMARY KEY NOT NULL, sort INTEGER, visible INTEGER NOT NULL DEFAULT 1, opacity REAL NOT NULL DEFAULT 1, parent TEXT)"
    const val DISPLAY_PARENT = "ALTER TABLE $DISPLAY_TABLE ADD COLUMN parent TEXT"

    /**
     * Groups in the layer list (ADR 0017), like the display kept on this phone
     * and not synced: a stable id, a name, and whether the group is a vector
     * layer, whose points, lines and areas are tables of their own. Made when
     * the first group is made.
     */
    const val GROUPS_TABLE = "geocrew_layer_groups"
    const val GROUPS_SCHEMA = "CREATE TABLE IF NOT EXISTS $GROUPS_TABLE (id TEXT PRIMARY KEY NOT NULL, name TEXT NOT NULL, vector INTEGER NOT NULL DEFAULT 0)"

    /**
     * How each layer is drawn (ADR 0006), as JSON; made when a style is first
     * set, a layer without one drawn in a colour by when it was made. v1 has
     * one symbol per layer: {"kind": "single", "color": "#rrggbb" (or "#rrggbbaa" with its opacity), "size": a
     * point's radius in dp, "width": a line's width in dp, "fill": an area's
     * fill opacity from 0 to 1}. A categorized style is {"kind":
     * "categorized", the same keys, "field": a field of the layer, "classes":
     * [{"value", "color"}]}: features whose field has one of the values take
     * its colour, the rest the style's colour. A graduated style is {"kind":
     * "graduated", the same keys, "field": a number field, "ranges": [{"from",
     * "to", "color"}]}: a value from "from" up to "to" (the last range takes
     * "to" too) takes the range's colour. Any style may have "label": the
     * field whose values label the features, empty for none (without it, the
     * name field). A style by rules is {"kind": "rules", the same keys, "rules":
     * [{"where", "color", "scale", "name"}]}: a feature takes the colour (and the
     * size, "scale" times the layer's) of the first rule whose "where", an
     * SQLite expression as a filter is (ADR 0007), it meets, the rest the
     * style's colour; "name" is what the legend calls the rule.
     */
    const val STYLE_TABLE = "geocrew_layer_style"
    const val STYLE_SCHEMA = "CREATE TABLE IF NOT EXISTS $STYLE_TABLE (layer_id TEXT PRIMARY KEY NOT NULL, style TEXT NOT NULL)"

    /** What each layer's form fills in and asks for (ADR 0004), as JSON ([LayerForm]). Made with the first one set. */
    const val FORMS_TABLE = "geocrew_forms"
    const val FORMS_SCHEMA = "CREATE TABLE IF NOT EXISTS $FORMS_TABLE (layer_id TEXT PRIMARY KEY NOT NULL, form TEXT NOT NULL)"

    /**
     * Each layer's filter (ADR 0007): one SQLite expression on its table,
     * true for the features shown. Like the display, kept on this phone and
     * not synced; made when the first filter is set.
     */
    const val FILTER_TABLE = "geocrew_layer_filter"
    const val FILTER_SCHEMA = "CREATE TABLE IF NOT EXISTS $FILTER_TABLE (layer_id TEXT PRIMARY KEY NOT NULL, expression TEXT NOT NULL)"

    /**
     * How each layer's attribute table is laid out ([TableLook]), as JSON:
     * columns pinned, hidden and made wider, sums, groups and what it is sorted
     * by. Like the display, kept on this phone and not synced; made when a
     * table is first changed.
     */
    const val TABLES_TABLE = "geocrew_layer_table"
    const val TABLES_SCHEMA = "CREATE TABLE IF NOT EXISTS $TABLES_TABLE (layer_id TEXT PRIMARY KEY NOT NULL, look TEXT NOT NULL)"

    /**
     * The layers that are of a file of the user's, which is changed with them
     * (ADR 0005): the file, its layer, what each field is called there, what
     * the file was when it was last read or written, the copy kept of it, and
     * what a write in the middle is to end with ([ORIGINALS_TABLE]); each
     * feature's number there ([ORIGINAL_ROWS_TABLE]); and what was changed
     * since ([ORIGINAL_EDITS_TABLE]). On this phone alone, in no export.
     */
    const val ORIGINALS_TABLE = "geocrew_originals"
    const val ORIGINAL_ROWS_TABLE = "geocrew_original_rows"
    const val ORIGINAL_EDITS_TABLE = "geocrew_original_edits"
    val ORIGINALS_SCHEMA = listOf(
        "CREATE TABLE IF NOT EXISTS $ORIGINALS_TABLE (layer_id TEXT PRIMARY KEY NOT NULL, path TEXT NOT NULL, source TEXT NOT NULL, fields TEXT NOT NULL, stamps TEXT NOT NULL, kept TEXT, next TEXT)",
        "CREATE TABLE IF NOT EXISTS $ORIGINAL_ROWS_TABLE (layer_id TEXT NOT NULL, fid INTEGER NOT NULL, source_fid INTEGER NOT NULL, PRIMARY KEY (layer_id, fid))",
        "CREATE TABLE IF NOT EXISTS $ORIGINAL_EDITS_TABLE (seq INTEGER PRIMARY KEY AUTOINCREMENT, layer_id TEXT NOT NULL, fid INTEGER NOT NULL, fields TEXT NOT NULL, geometry INTEGER NOT NULL, gone INTEGER NOT NULL)",
    )

    /**
     * Rasters shown under the layers (GeoTIFF and the like), kept where they
     * are, as QGIS keeps them, and not synced with the team: each with a
     * stable id, a name in the project, its path (from the project's folder
     * when inside it), when it was added, and what the probe made of it (ADR
     * 0003) as JSON. Whether one shows and how opaque it is go in the display
     * table, by id. Made when the first raster is added.
     */
    const val RASTERS_TABLE = "geocrew_rasters"
    const val RASTERS_SCHEMA = "CREATE TABLE IF NOT EXISTS $RASTERS_TABLE " +
        "(id TEXT PRIMARY KEY NOT NULL, name TEXT NOT NULL UNIQUE, path TEXT NOT NULL, added TEXT NOT NULL, info TEXT NOT NULL)"

    /**
     * The maps shown under the layers (ADR 0015, 0017): which each is (a
     * source, as Basemaps in storage has it: never an address or a key) and
     * its name. Their places and display are in the display table, as
     * basemap:<id>. Like the display kept on this phone and not synced; made
     * when they are first changed.
     */
    const val BASEMAPS_TABLE = "geocrew_basemaps"
    const val BASEMAPS_SCHEMA = "CREATE TABLE IF NOT EXISTS $BASEMAPS_TABLE (id TEXT PRIMARY KEY NOT NULL, source TEXT NOT NULL, name TEXT NOT NULL)"

    /**
     * Saved map views, by name: where the map looked (WGS84 / CGCS2000), how far
     * in and how turned. Made when the first one is saved.
     */
    const val BOOKMARKS_TABLE = "geocrew_bookmarks"
    const val BOOKMARKS_SCHEMA = "CREATE TABLE IF NOT EXISTS $BOOKMARKS_TABLE " +
        "(id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, longitude REAL NOT NULL, latitude REAL NOT NULL, " +
        "zoom REAL NOT NULL, bearing REAL NOT NULL DEFAULT 0, created TEXT NOT NULL)"

    /**
     * A linked project's rows (protocol v1 6.1, ADR 0008): each feature's row id
     * (a UUID) and the server sequence number it was last seen at, 0 until the
     * server has it. Made by the first save of a linked project.
     */
    const val ROWS_TABLE = "geocrew_rows"
    const val ROWS_SCHEMA = "CREATE TABLE IF NOT EXISTS $ROWS_TABLE " +
        "(layer_id TEXT NOT NULL, fid INTEGER NOT NULL, uuid TEXT NOT NULL UNIQUE, seq INTEGER NOT NULL DEFAULT 0, editor TEXT, owner TEXT, PRIMARY KEY (layer_id, fid))"

    /**
     * What a linked project has to send its workspace (protocol v1 8.4): each
     * field edited since it was last sent, by row and field id ("geom" the
     * geometry, "deleted" a deletion), with its value as JSON and when it was
     * edited (UTC, the phone's clock); the last edit of a field kept.
     */
    const val OUTBOX_TABLE = "geocrew_outbox"
    const val OUTBOX_SCHEMA = "CREATE TABLE IF NOT EXISTS $OUTBOX_TABLE " +
        "(row TEXT NOT NULL, layer_id TEXT NOT NULL, field TEXT NOT NULL, value TEXT NOT NULL, edited_at TEXT NOT NULL, PRIMARY KEY (row, field))"

    /**
     * Changes on their way to a linked project's workspace (protocol v1 8.1,
     * 8.4): the edits of a row taken from [OUTBOX_TABLE] under one change id,
     * which a retry sends again as they are, the row's base seq, the change as
     * JSON ({set, delete}) and, once the server refused it, why. An edit made
     * while its change is on its way goes to the outbox again.
     */
    const val SENDING_TABLE = "geocrew_sending"
    const val SENDING_SCHEMA = "CREATE TABLE IF NOT EXISTS $SENDING_TABLE " +
        "(change TEXT PRIMARY KEY NOT NULL, row TEXT NOT NULL, layer_id TEXT NOT NULL, base_seq INTEGER NOT NULL, body TEXT NOT NULL, rejected TEXT)"

    /**
     * A linked project's conflict records (protocol v1 6.5, 8.2), as pulls
     * bring them: the row and field, what kind, the value kept and the one
     * lost (JSON, with who set it, when and at which seq), and whether someone
     * resolved it. The page that lists them reads this table.
     */
    const val CONFLICTS_TABLE = "geocrew_conflicts"
    const val CONFLICTS_SCHEMA = "CREATE TABLE IF NOT EXISTS $CONFLICTS_TABLE " +
        "(id TEXT PRIMARY KEY NOT NULL, layer_id TEXT NOT NULL, row TEXT NOT NULL, field TEXT, kind TEXT NOT NULL, kept TEXT, lost TEXT, " +
        "resolved INTEGER NOT NULL DEFAULT 0)"

    /**
     * A linked project's rows of the system tables: attachments (protocol v1
     * 9.1) and layers, whose merged properties (7.1) change as a row does. Each
     * the workspace has or is to have, by its UUID, and the seq a pull last saw
     * it at (0 until one does): its next change's base seq, as [ROWS_TABLE]
     * keeps a feature's.
     */
    const val SYSTEM_ROWS_TABLE = "geocrew_system_rows"
    const val SYSTEM_ROWS_SCHEMA = "CREATE TABLE IF NOT EXISTS $SYSTEM_ROWS_TABLE (uuid TEXT PRIMARY KEY NOT NULL, seq INTEGER NOT NULL DEFAULT 0)"

    /**
     * A linked project's shared layers the team deleted (protocol v1 5.6):
     * kept in the file with their features, left out of the project's layers,
     * and back when the team restores them.
     */
    const val HIDDEN_LAYERS_TABLE = "geocrew_hidden_layers"
    const val HIDDEN_LAYERS_SCHEMA = "CREATE TABLE IF NOT EXISTS $HIDDEN_LAYERS_TABLE (layer_id TEXT PRIMARY KEY NOT NULL)"

    /**
     * Each shared layer's structure as the workspace has it (protocol v1 7.2,
     * 7.3): its schema version and its fields ([{id, name, type}], JSON), from
     * the last time the server said. A field here but no more there was deleted
     * by the team; one here on the phone but not there is this phone's own, yet
     * to be sent, and its values wait with it.
     */
    const val LAYER_SCHEMA_TABLE = "geocrew_layer_schema"
    const val LAYER_SCHEMA_SCHEMA = "CREATE TABLE IF NOT EXISTS $LAYER_SCHEMA_TABLE (layer_id TEXT PRIMARY KEY NOT NULL, version INTEGER NOT NULL, fields TEXT NOT NULL)"

    /**
     * Attachment files a linked project has yet to upload (protocol v1 9.2,
     * 9.3), by hash, with their type: thumbnails (thumb 1) go up before the
     * rows that name them, originals (thumb 0) after, a while each sync.
     */
    const val UPLOADS_TABLE = "geocrew_uploads"
    const val UPLOADS_SCHEMA = "CREATE TABLE IF NOT EXISTS $UPLOADS_TABLE (sha TEXT PRIMARY KEY NOT NULL, type TEXT NOT NULL, thumb INTEGER NOT NULL)"

    /**
     * Attachment rows a pull brought for features the project has not got yet
     * (protocol v1 9.1): a feature changed after its photo comes later in a
     * pull. And those of the shared features deleted, here or by the team: one
     * brought back comes without its photos, whose rows did not change. Each
     * row as JSON ({fields, deleted}) and its seq, until its feature is here.
     */
    const val PENDING_ATTACHMENTS_TABLE = "geocrew_pending_attachments"
    const val PENDING_ATTACHMENTS_SCHEMA = "CREATE TABLE IF NOT EXISTS $PENDING_ATTACHMENTS_TABLE (uuid TEXT PRIMARY KEY NOT NULL, row TEXT NOT NULL, seq INTEGER NOT NULL)"

    /** The project's key in its own table for the seq its last pull reached (protocol v1 8.2): where the next one starts. */
    const val PULLED_KEY = "pulled_seq"

    /**
     * The project's key for the shared layers still to be pulled again from the start, comma separated, after this
     * member came to see more of them (protocol v1 10.4): kept till done, so a pull cut short does it again.
     */
    const val BACKFILL_KEY = "backfill_layers"

    /**
     * The project's key for the shared layers, comma separated, whose style this phone sent or put back for a conflict,
     * or whose fields it changed with the team, and that it has not pulled since: a style that names fields the team has
     * renamed goes anew.
     */
    const val DRAWN_KEY = "drawn_layers"

    /**
     * The project's key for the shared layers this member came to see less of and whose rows out of sight still have
     * to go from the phone (protocol v1 10.4 step 2), as JSON ({hidden, own}): kept till done, so a pull cut short
     * does it again.
     */
    const val NARROWED_KEY = "narrowed_layers"

    /**
     * The project's key for the files the server refused as over its max_file_size (protocol v1 9.2), as JSON
     * ({limit, files}): the limit it had then, and the files' hashes. They are not sent again while the limit stays.
     */
    const val TOO_LARGE_KEY = "too_large_files"

    /** The statements that make GeoCrew's own tables in a new project. */
    val SCHEMA = listOf(
        "CREATE TABLE $PROJECT_TABLE (key TEXT PRIMARY KEY NOT NULL, value TEXT NOT NULL)",
        "CREATE TABLE $LAYERS_TABLE (table_name TEXT PRIMARY KEY NOT NULL, id TEXT NOT NULL UNIQUE, template TEXT)",
        "CREATE TABLE $FIELDS_TABLE (table_name TEXT NOT NULL, column_name TEXT NOT NULL, id TEXT NOT NULL, " +
            "PRIMARY KEY (table_name, column_name), UNIQUE (table_name, id))",
    )

    /**
     * [FIELDS_TABLE] as projects made before 2026-11-28 have it, a field's id
     * unique among all layers' rather than its own layer's (protocol v1 7.2):
     * made again the new way when a shared layer needs it. Each statement in turn.
     */
    val FIELDS_PER_LAYER = listOf(
        "CREATE TABLE ${FIELDS_TABLE}_new (table_name TEXT NOT NULL, column_name TEXT NOT NULL, id TEXT NOT NULL, " +
            "PRIMARY KEY (table_name, column_name), UNIQUE (table_name, id))",
        "INSERT INTO ${FIELDS_TABLE}_new (table_name, column_name, id) SELECT table_name, column_name, id FROM $FIELDS_TABLE",
        "DROP TABLE $FIELDS_TABLE",
        "ALTER TABLE ${FIELDS_TABLE}_new RENAME TO $FIELDS_TABLE",
    )

    /** [s] as an SQL string literal. */
    fun quote(s: String): String = "'" + s.replace("'", "''") + "'"

    /** [s] as an SQL identifier. */
    fun identifier(s: String): String = "\"" + s.replace("\"", "\"\"") + "\""

    /** The longest project name. */
    const val MAX_NAME = 64

    /** Whether [name] starts with a symbol, like "(1)地质" or "#1": GDAL makes no GeoPackage layer called so. Full-width ones are none of these. */
    fun startsWithSymbol(name: String): Boolean = name.firstOrNull()?.let { it in '!'..'~' && !it.isLetterOrDigit() && it != '_' } == true

    /** Why a name cannot name a project folder; [message] is for programs and logs. */
    enum class NameProblem(val message: String) {
        EMPTY("the name is empty"),
        SPACE("the name starts or ends with a space"),
        TOO_LONG("the name is longer than $MAX_NAME characters"),
        DOT("the name cannot end with a dot"),
        CHARACTER("the name has a character folders cannot have: \\ / : * ? \" < > |"),
    }

    /**
     * Why [name] cannot name a project folder, or null when it can. The rules are
     * those of FAT and exFAT memory cards, which are the strictest.
     */
    fun nameProblem(name: String): NameProblem? = when {
        name.isBlank() -> NameProblem.EMPTY
        name != name.trim() -> NameProblem.SPACE
        name.length > MAX_NAME -> NameProblem.TOO_LONG
        name.endsWith(".") -> NameProblem.DOT
        name.any { it < ' ' || it == '\u007f' || it in "\\/:*?\"<>|" } -> NameProblem.CHARACTER
        else -> null
    }

    /**
     * A name for a new project to hold what [from] is called (a file, without
     * its extension): as it is when it can name one ([nameProblem]) and none
     * of [taken] has it, whatever the case; else with "_" for what folders
     * cannot have, cut to length, numbered. Empty when nothing of it is left.
     */
    fun nameFor(from: String, taken: Collection<String>): String {
        fun fitting(name: String, limit: Int): String {
            var end = minOf(name.length, limit)
            // No character of two halves cut in half.
            if (end in 1 until name.length && name[end - 1].isHighSurrogate()) end--
            return name.substring(0, end).trim { it == '.' || it.isWhitespace() }
        }
        val base = fitting(from.map { if (it < ' ' || it == '\u007f' || it in "\\/:*?\"<>|") '_' else it }.joinToString("").trim(), MAX_NAME)
        if (base.isEmpty()) return ""
        return generateSequence(1) { it + 1 }.map { if (it == 1) base else fitting(base, MAX_NAME - " $it".length) + " $it" }.first { n -> taken.none { it.equals(n, ignoreCase = true) } }
    }
}
