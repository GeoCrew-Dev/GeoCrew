# 8. Files, import and export

> Status: experimental, not yet checked item by item on a real phone.

GeoCrew has its own file manager for finding data files, importing data someone gave you into a project, and keeping track of exported files. A project's data can be exported to GeoPackage, Shapefile, KML, Excel and other common formats, to send to others or use on a computer.

## The file manager

### Opening it

- On the home screen, tap **Files** at the top right.
- On the map, tap **Menu** → **Data** → **Files**.

<!-- Screenshot: the file manager, with the shortcuts and path at the top and the list of files below -->

### Which places you can see

- With the **Files** permission allowed: all of the phone's storage. At the top are a few shortcuts: **GeoCrew**, **Downloads**, **WeChat** (only when that folder exists) and **Phone storage**.
- Without it: only the GeoCrew folder.

Under the shortcuts is the current path. Tap any part of the path to go straight back to it.

### Browsing

- Folders come first.
- Tap **Sort** at the top right to sort by **Name**, **Date** or **Size**. When sorting by name, numbers go by their size, so D2 comes before D10.
- **Show hidden files**: shows files whose names start with a dot.
- **Search**: type part of a name in **Search this folder**. Only the current folder is searched. Tap **Clear** to stop.
- The icons tell folders, vector data, rasters, pictures, archives and documents apart.

An empty folder says **Empty folder**; one that cannot be opened says **This folder cannot be read**.

### What you can do with a file

Tap a file, or tap **More** on its right:

| Action | What it does |
|---|---|
| **Open** | Opens it in another app |
| **Share** | Sends it through the phone's share menu |
| **Copy**, **Move** | See below |
| **Rename** | Changes its name |
| **Delete** | Deletes it after you confirm; for a folder it says how many items are inside |
| **Details** | See below |
| **Zip** | Packs it into a `.zip` of the same name next to it |
| **Unzip** | Only for a `.zip`; see below |
| **Import into “project”** | Only for vector data and archives; see "Importing vector data" |
| **Add to “project”** | Only for rasters; see "Adding a raster" |

### Copying and moving

1. Tap **Copy** or **Move** on the file.
2. A paste bar comes up at the bottom, saying **Copy “file name”** or **Move “file name”**.
3. Go to the folder you want it in.
4. Tap **Paste here**.

If the folder already has a file of that name, "(2)" is added to the new one's name.

### Unzipping

A zip is unpacked into a new folder of the same name next to it. If a folder of that name is already there, "(2)" is added to the name. Chinese file names in zips made by older Chinese software come out right too.

- Files whose names would put them outside that folder are not unpacked. Afterwards you see **n files have names that aren't safe and weren't unzipped**.
- If what comes out is too big (less than 200 MB would be left on the phone) or holds more than 20,000 files, nothing is unpacked and you see **Too large or too many files to unzip on this phone**. If this only shows partway through, the part already unpacked is deleted.

With many or large files, zipping and unzipping take a while: the screen says **Zipping** or **Unzipping** and which file it is at. Tap **Cancel** to stop; nothing half done is left behind. Syncing and track recording go on meanwhile. If files change while they are being zipped, no zip is made and you see **Files changed while they were being zipped, so no zip was made. Zip them again**.

### Picking several

1. Long-press a file to start picking.
2. Tap other files to add them; tap a picked one to drop it.
3. The top bar shows how many are picked, and has **Select all**.
4. The bottom bar has **Copy**, **Move**, **Share**, **Rename** (when only one is picked), **Zip**, **Details** and **Delete**. Folders cannot be shared.

Press Back to stop picking.

### Details

**Details** shows **Location** (with **Copy path**), **Modified** and **Size**. A folder also shows what it **Contains**: how many files and folders.

For a GIS data file there is more:

- Vector: **Format**, **Coordinate system**, and each layer's geometry type and number of features.
- Raster: **Format**, **Coordinate system**, **Pixels**, **Bands**, **Pixel size** and **Extent** (in longitude and latitude).

A file that cannot be read only says **This file cannot be read**.

### Files you cannot change

- The files of the open project cannot be changed: you see **The open project's files cannot be changed**. Close the project first.
- The root of the phone's storage and the GeoCrew folder itself cannot be changed (**This folder stays**).
- A folder cannot be put inside itself.

## Importing vector data

A Shapefile, KML, GPX or similar file someone gave you can be copied into a project as a layer.

1. First open the project to import into.
2. Open the file manager and find the data file. A Shapefile can stay in its zip (`.zip`); there is no need to unzip it.
3. Tap the file, then **Import into “project name”**.
4. If the file has several layers, tick the ones you want and tap **Import**. A layer that does not say its coordinate system has **Does not say its coordinate system: you choose next** under it; tables without geometry, such as the styles QGIS keeps in the file, aren't listed.
5. A file that does not say its coordinate system asks you for it now; see "The file does not say its coordinate system" below. One that says it does not ask.
6. When it is done you see **Imported into “project name”**.

Formats you can import: GeoPackage, Shapefile (also inside a zip), GeoJSON, KML, GPX, and other vector formats GDAL can read.

The file manager offers **Import into** by the file's extension: `.gpkg` `.shp` `.geojson` `.geojsonl` `.kml` `.kmz` `.gpx` `.dxf` `.gml` `.tab` `.mif` `.fgb` `.sqlite` `.osm`, FileGDB folders whose names end in `.gdb`, and archives (`.zip` `.7z` `.rar` and so on). Tables (`.csv` `.tsv` `.xlsx` `.dbf`) and GeoJSON files named `.json` get it too. Of the archives, only a `.zip` is read straight from inside. Any other archive says it cannot be read: unzip it first.

Some things to know:

- Shapefiles in a zip may be inside folders, however deep. When several folders have some, all of them are listed for you to pick from.
- Features, the coordinate system and the fields are copied in together. What comes in is a copy; the original file does not change.
- Fields GeoCrew cannot edit (binary, lists and the like) are left out. Of two field names that differ only in capitals (such as `Name` and `NAME`), only the first is kept. A field called `fid` or `geom` comes in as `fid 2` or `geom 2`, with its values as they were: the layer uses those two names itself.
- A file with one layer gives the layer the file's name; a file with several keeps each layer's own name. A number is added when a name is already taken.
- A table comes in without shapes, see "Importing a table" below. One with only longitude and latitude columns does not become points; for that, turn it into GeoPackage or GeoJSON in QGIS on a computer first, then import that.
- For a big file, **Importing** comes up, saying **x of y**. Tap **Cancel** and it says **Stopping…**; once it has stopped, none of the layers and photos of this import are left. What was in the project before stays as it was.
- A failed import leaves nothing behind. When several layers are imported at once and one of them can't come in, none of them do.
- A KMZ's photos come in with it: pictures shown in a placemark's description, or written in the placemark's extra information, are attached to the matching features, and you see them when you open a feature. Pictures on the web are not downloaded. Paths with `..` in them, or paths pointing elsewhere on the phone, are not taken. When it is done you are told how many photos came and how many were left out. Photos are matched to features by the placemark's name and position; when it isn't clear which one, the photo is left out rather than put on the wrong one.
- The values each point, line or area of a KML or KMZ has (those exported by Ovital and GeoCrew have them) come in too, a column for each. A column that is numbers all through becomes a number field, which can be compared and colored by size; if even one value is not a number ("<0.05", "not measured"), the column is text. Numbers with zeros in front (007) and of 11 digits or more (phone and ID numbers) stay text too, with nothing lost.
- The description in a KML or KMZ is often a piece of a web page (the table you see in Google Earth). It comes in as text: each row of a table is a line, "name: value", and pictures and styles go (photos in the KMZ are still attached); pictures and links on the web leave their address. A description that is plain text already isn't touched.
- In some KMZs the main file holds only links, and the points and lines are in other KMLs in the package. GeoCrew follows the links and reads all of those KMLs: each folder becomes a layer, with its photos attached as usual, and a folder without a name goes by its KML's file name. Links to the web are not downloaded; when it is done you are told how many there were. Links are followed up to 5 deep and 100 KMLs in all, and paths with `..` in them are not taken. When a KMZ holds nothing but links to somewhere else, you are told so: go back to the app it came from, save the points and lines into the KMZ, and import it again.
- An imported layer is written into the project file straight away. There is no need to tap **Save**, and it cannot be undone. If you don't want it, use **Delete** on the Layers page.
- In a team project, an imported layer and its features go to the team at the next sync. Without permission to create layers, it stays on your phone and the layer shows **Not on the server yet**.
- A file with no vector data in it says **There is no vector data in it**.
- The file is first read in a separate process. If the file crashes the reading program then, GeoCrew itself is not affected; you only see that it cannot be read. That first read only looks at the start of the file. For the real import GeoCrew reads the whole file itself, so a file damaged in the middle can still make GeoCrew close at this step.

When no project is open, the file menu says **Import into a project**. First **Choose a project**, or tap **New project** at the top: its name is filled in from the file's, and you can change it. After the import, the message has a button to open that project. If the import fails, the new project is still there, without layers from this file.

### Common things when importing

**The file does not say its coordinate system.**
Usual for a Shapefile without its `.prj`, a CAD drawing (DXF), and a MapInfo file in "Non-Earth" coordinates. When you tap import, a box opens with a small map on top: red is what is in the file, the blue dot is what this project already has.

1. Read what the numbers tell:
   - An easting of eight digits has the zone's number in front (the 36 of `36586577`), and that settles the central meridian.
   - An easting of six digits has no zone in front: choose under **Central meridian**. Those near this project come first, and **More** has them all. The map's frame usually says which.
   - Longitudes and latitudes are said to be so.
2. Choose **Which datum**: CGCS2000, Xian 1980, Beijing 1954 or WGS 84. The numbers do not tell, so nothing is chosen for you: see what is written under the map's frame, or ask who gave you the file. With the wrong one the points are off by some tens of metres to over a hundred, and still look right.
3. Look at the small map, at the longitude and latitude after **It lies at**, and at how far it is from what the project has. When that is very far the line is red: most likely the central meridian is wrong. Choose another and look again.
4. If none is right, tap **Choose another system** to find one yourself, or to fill in seven parameters.
5. When it is right, tap **Import**.

Several layers in one file that do not say it, with coordinates alike, are asked about once. Those that are not alike (one in degrees, one in metres) are asked about one after the other, with which of how many after the title. When a file has northings (latitudes) before eastings, that is noticed and said: **The file has northings (latitudes) first: swap them**; tap it if that is not so. The file itself is not changed, and no `.prj` is put beside it.

**It says some features are off the map.**
The file says it is in longitude and latitude, but the numbers in it are hundreds of thousands or millions (metres): whoever made it set the wrong coordinate system. The features are in the layer and in its attribute table, but the map can't draw them. Open the menu, **Analysis** → **Shapes** → **Change coordinate system**, choose the layer, choose the right one under **What it is really in** (most likely a Gauss-Kruger zone; ask the sender if you don't know) and CGCS2000 under **Into coordinate system**. A new layer in the right place is saved, and you can delete the old one.

**Some fields are missing after import.**
Most likely they are binary, list or similar fields GeoCrew cannot edit, or names that differ only in capitals; see above. They are still in the original file.

**The imported layer's name has a number after it, or a `_` before it.**
A number means the project already had a layer of that name. A `_` means the name began with a symbol such as `(`, `#` or `-`, which a layer's name can't. You can **Rename** it from the layer's ⋮ menu.

**After importing a Shapefile, the Chinese text is garbled.**
For a Shapefile that doesn't say its encoding (no `.cpg` file), or a MapInfo file that doesn't (it says Neutral, or nothing), GeoCrew checks whether it is GBK and reads it as GBK if so. If it is still garbled, it is probably another encoding. Delete the layer on the **Layers** page and convert it once on a computer:

1. Drag the `.shp` into QGIS.
2. Right-click the layer → **Properties** → **Source**, and try different choices for **Data source encoding** (GBK, Big5, System and so on) until the Chinese in the attribute table looks right.
3. Right-click the layer → **Export** → **Save Features As**, choose GeoPackage as the format, and save.
4. Copy the saved `.gpkg` to the phone and import it into GeoCrew.

(To be checked: the menu names in different versions of QGIS.)

**I ticked several layers and none came in.**
One of them couldn't, and then none of them stay, so you are never left with half of it. Tick fewer and import them in several goes to find which one it is.

### Why it works this way

- Importing makes a copy instead of opening the other person's file: that file may be in WeChat or the Downloads folder and can be cleared at any time. Once it is copied into the project, the data goes with the project, and backups, sync and export all treat it the same.
- A file that does not say its coordinate system always asks, and never guesses for you: with a wrong guess the points land hundreds of kilometres away, or only a hundred metres off and looking fine, which is more dangerous than not importing at all.

## Editing a file in place (GeoPackage, Shapefile)

(Experimental: not tried on a phone yet)

An import copies the data into the project and leaves the file alone. To have your changes written back into the file (when a computer and a phone take turns with one Shapefile, say), edit it in place:

1. In the file manager, tap the `.gpkg` or `.shp` file and choose **Edit this file in place**.
2. Read what it says, then tap **Open to edit**. Its layers are in the project now; the layers page says **of faults.shp**.
3. Change them like any other layer: values, shapes, new features, deletions.
4. Tap **Save** on the map. After the project, the file is written too, and the message says so.

- Before the first time, a copy of the file as it was is kept beside it, with `original` in its name (`faults.original.shp`). This happens once; delete the copy yourself when you don't need it.
- Only the features you changed are written; nothing else in the file changes. A Shapefile in GBK stays in GBK.
- The file is never half written: a whole new one is made beside it, then takes its place at once. If the power goes, the file is either as before or as after.
- If it couldn't be written, you are told why, and the layers page says how many changes are not in the file yet. Once that is put right, choose **Write into the original file** in the layer's ⋮ menu.
- Nothing is written while another app has the file open, or when another app has changed it since you opened it, so as not to undo that. Export the layer as a new file then.
- A field you add to the layer in the project isn't in the file: its values are in the project only.
- Writing needs free space three times the size of the file.
- To stop writing back, choose **Don't change the original any more** in the layer's ⋮ menu. It is then a layer like any other.
- Shapefiles without their `.shx` or `.dbf`, zips, KML and other formats, and team projects can't be edited this way.

## Importing a table (Excel, CSV, DBF)

Assay results, a list of boreholes and other tables without places can be in a project too, kept and synced with its layers.

1. Tap the file in the file manager, then **Import into “project name”**. When an Excel file has several sheets, tick the ones you want and tap **Import**; hidden sheets aren't listed.
2. When it is done you are told how many rows came in.
3. On the layers page the table has a table icon, with its number of rows. Tap its name to open the attribute table. Looking, changing, filtering, calculating fields and exporting work as for any layer.
4. To add a row, tap **Add a row** at the top right of the attribute table, then tap its cells to fill them in.

To bring a table's values to a layer, use **Analysis** → **Overlay** → **Join by field**: pick the sample points and their sample number, then the table and its sample number. The result is a new layer; it does not follow later changes to the table.

Some things to know:

- The first row names the columns. A title or an author above it is skipped. A column without a name is called by its number; a name used twice gets a number added.
- A column that holds only numbers becomes a number field. Names like `007`, phone numbers and `12.10` stay text, with every digit. A column of dates becomes a date field; dates with a time of day stay text.
- CSVs saved by Excel in Chinese are in GBK; they are recognised and read properly.
- Older `.xls` files and Excel files with a password can't be read, and you are told what to do. Of a formula, its result comes in; of merged cells, only the first has the value.
- 100,000 rows at most, and files up to 20 MB.

A table isn't on the map, so on the layers page it has no switch, **Style** or **Zoom to layer**. It can be exported as CSV, Excel and GeoPackage.

## Adding a raster

Imagery, scanned geological maps (GeoTIFFs with coordinates), DEMs and offline map files (MBTiles with picture tiles) can be added to a project to show on the map:

- In the file manager, tap the file, then **Add to “project name”**;
- or tap **From file** at the bottom of the **Layers** page.

Some things to know:

- **A raster is not copied into the project.** The project only records where the file is. If the file is moved or deleted, the layer says **File not found**.
- If you replace the file with a new one of the same name (for example a DEM exported again), GeoCrew reads it again the next time the map opens and shows it with the new file's extent and bands. If the new file is not a raster, it is drawn as it was read before.
- Rasters are not synced with the team.
- A file that is not a raster says **This is not a raster**; one without a coordinate system says **It does not say where it is**.
- Rasters in any coordinate system can be shown; GeoCrew converts them as it draws. Paletted images and 16-bit and floating-point data are turned into something viewable by themselves.
- Very large images (thousands to tens of thousands of pixels, without overviews) may be slow to draw zoomed out; see **Make it faster zoomed out** in chapter 6. (To be checked: the speed on a real phone.)

For a raster's display settings, see chapter 6.

### Keeping a raster with the project

When a raster file is outside the project folder, the project records its full location on this phone. Copy the project to another phone or a computer and the raster is **File not found**. When it is inside the project folder, the project records where it is within that folder, so copying the whole project folder takes the raster along.

1. In the file manager, tap **Copy** on the raster file.
2. Go into this project's folder inside the `GeoCrew` folder and tap **Paste here**.
3. Tap **Add to “project name”** on the copy you just pasted. If you added the outside copy before, delete the old one on the **Layers** page.

This has a cost too:

- Deleting the project deletes the rasters in its folder with it.
- The project folder gets bigger and takes longer to copy to a computer.
- Team sync still doesn't carry rasters; each teammate has to copy their own.

### GeoCrew closes as soon as the project opens, after adding a raster

GeoCrew draws rasters itself. If the file is damaged in the middle (for example it was not copied completely), GeoCrew may close when it reaches the damaged part. The raster is recorded in the project, so opening the project draws it again and it closes again.

1. On the home screen, tap **Files**, find the raster file, and **Rename** it or **Move** it somewhere else.
2. Open the project. The raster says **File not found**, and GeoCrew no longer draws it.
3. Delete the raster on the **Layers** page.
4. Copy a complete file again and **Add to “project name”**.

## Exporting

### Exporting the whole project

1. Save your changes first. Nothing is exported while there are unsaved changes.
2. On the map, tap **Menu** → **Data** → **Export**.
3. Tap a format.
4. When it is done you see **Exported to** and where the file is. You can tap **Share** to send it.

### Exporting one layer

1. On the **Layers** page, tap the layer's ⋮, then **Export**.
2. In **Export layer name**, tap a format.

### Exporting only some features

- **What the map shows**: when exporting the whole project or one layer, there are two choices above the formats, **All of it** and **What the map shows**. Pick the second to export only the features you can see on the map screen now: points on the screen, lines and areas with some part on the screen, or areas that cover the whole screen. When exporting from the **Layers** page, it uses what the screen showed when you last left the map; if you haven't opened the map yet, this choice isn't there. When the map is turned, the area goes by the screen's four corners, so it takes in a little more than you see.
- **Rows picked in the attribute table**: in the attribute table, long-press to pick a few rows, tap ⋮ → **Export** in the top bar, then tap a format. Only the picked rows are exported.
- If the layer has a filter (chapter 6), only the features that match it are exported; where you pick the format it says **Of a layer with a filter, only the features the filter shows are exported.**
- If the filter or the part you chose leaves out every feature, you see **There is nothing to export** and no file is made.
- This works for every format. GeoCrew first copies these features into a temporary project, exports that as usual, then deletes it. The original project is not touched.

### Where exported files go

All exported files go in `导出/` inside the GeoCrew folder. Their names carry the project name (and layer name) and the time. Every export is a new file; earlier ones are never overwritten.

The file name is "project name-layer name-date-time", for example `北山填图-采样点-20261201-143005.xlsx`; a whole-project export has no layer name. Of very long names only the beginning is used. Characters file names can't use, such as `\ / : * ? " < > |`, are replaced by underscores. A whole project exported as GeoJSON, CSV or DXF gets a name ending like `.geojson.zip`, with one file per layer in the zip, named after the layer; of two layer names that differ only in capitals, the second file gets " 2" added to its name. DXF with **All in one file** gives one `.dxf`.

### The formats

| Format | Good for | Notes |
|---|---|---|
| GeoPackage (`.gpkg`) | QGIS and ArcGIS; keeps the most | The whole project in one file, with all layers, fields and the coordinate system |
| GeoPackage with photos (`.gpkg`) | The same, with the photos in the one file | Photos, recordings and other attachments are packed in; the file gets much bigger |
| Shapefile (`.zip`) | Software that only takes Shapefiles | Zipped; Chinese values in UTF-8 (with a `.cpg` file) |
| Shapefile (GBK, for older Chinese software) | Older software that only takes GBK | Zipped; Chinese values in GBK |
| KML (`.kml`) | Viewing in Ovital (奥维) or Google Earth | One folder per layer, drawn in the layer's colour; coordinates turned into WGS84 |
| KMZ (`.kmz`) | The same, with photos | Photos packed inside, shown in each placemark's description |
| GeoJSON (`.geojson`) | Web pages and programs | Coordinates turned into WGS84 longitude and latitude |
| CSV (`.csv`) | Looking at the table in Excel | A point's coordinates in the first two columns; lines and areas written as WKT text |
| Excel (`.xlsx`) | Opening straight in Excel | One sheet per layer; points get two coordinate columns, lines and areas only their values |
| GPX (`.gpx`) | Loading into a GPS, Ovital and similar | Only points (waypoints) and lines (tracks); areas are not exported |
| DXF (`.dxf`) | CAD | Only the shapes, no values; areas have a fill and their edges as lines; features with no position cannot be drawn, and you are told how many there were. One layer is in its own coordinate system; a whole project can go into one file, see below |

Some things to know:

- A whole project exported as GeoJSON, CSV or DXF gives one file per layer, packed into one zip. The file ending is shown to the right of each button.
- The CSV starts with a byte-order mark, so Chinese doesn't come out garbled in Excel. The coordinate columns are named by the coordinate system: longitude and latitude ("经度, 纬度") for latitude-longitude, "Y（东）, X（北）" for projected coordinates.
- "Multipoint" layers imported from elsewhere (several points in one feature): in CSV the coordinates aren't split into two columns but written as one column of WKT text; in Excel there are no coordinates, only the values.
- In Excel each layer gets one sheet named after the layer, at most 31 characters, with `: \ / ? * [ ]` replaced by underscores and a number added to repeated names. Column types (number, text, date) follow the layer's fields.
- When an area layer is exported on its own, GPX is not in the list of formats. A GPX export with only areas says **GPX holds points and lines only**.
- Two formats carry photos: KMZ and **GeoPackage with photos**. KMZ carries only pictures; the other carries every attachment.
- In a **GeoPackage with photos**, the attachments are in the `data` column of the table `geocrew_attachments`, tied to the features the way the GeoPackage standard has it, so QGIS can read them. Files that aren't on the phone (a teammate's photo whose original hasn't been downloaded) and those over 64 MB aren't packed; if there is a thumbnail, that goes in instead, and the message after the export says how many.
- Send a **GeoPackage with photos** to another GeoCrew user, and when they import it, the photos and other attachments are on their features again. Photos other software packs into a GeoPackage by the same standard (media tables of the Related Tables Extension) come in too.
- A few rare characters and emoji can't be held in GBK and are dropped when you pick the GBK Shapefile. The message after the export says **n values have characters GBK can't hold, and they'll be missing from the exported file, for example: …**; use the examples to check.
- When a layer has records under it (attitudes or samples at a point), exporting that layer by itself as GeoPackage puts the tables of records in the same file, tied to the points they belong to. In other formats, export the table of records by itself; it gets a column that says whose each one is.
- When only the part in view, the filtered features or the ones you picked are exported, only the records under those go.
- A Shapefile keeps at most 254 bytes of a value: about 84 Chinese characters, or 127 in GBK. Only the start of a longer description is exported, and the message after the export says **n values are too long for a Shapefile…**. For all of it, use GeoPackage or Excel.
- A Shapefile's field names take at most 10 bytes: 3 Chinese characters, or 5 in GBK. Longer ones keep only their start, with `_1`, `_2` added where two come out the same.

### The whole project as one DXF

1. On the map, tap **Menu** → **Data** → **Export**, then **DXF**.
2. Choose **A file for each layer** (packed into a zip) or **All in one file**.
3. For one file, choose the coordinate system of the drawing. When the layers use different ones, tap one of them and the others are converted to it; to use none of them, tap **Another…**. Longitude and latitude brings up a warning: CAD takes degrees for metres, and lengths and areas come out wrong, so a projected one is better.
4. Tap **Export**.

In the drawing:

- Each layer is a layer in CAD, with the same name. Characters CAD layer names can't have (`< > / \ " : ; ? * | = ,`) are dropped, and names that then come out alike get a number.
- The color is the one in the layer's style. It is set on the CAD layer, so changing the layer's color in CAD changes its features. A layer colored by category goes out in one color too.
- Next to each point is its name (from fields such as the point's name), with letters sized to suit the drawing. The names are in a CAD layer of their own, called "layer name_names": turn it off in CAD to hide them, and the points stay.
- Areas are see-through fills with a line all round (round each hole too) that CAD can snap to. They are at the bottom, with lines above them and points on top.
- Chinese is in GBK, which older CAD software reads too.
- Filters and **What the map shows** work here as well.
- Features that can't be converted to the coordinate system you chose (mostly because their position is wrong) and features with no position are left out; when it is done you are told how many of each.

### A Shapefile's Chinese is garbled in older software

By default GeoCrew exports Shapefiles in UTF-8, with a `.cpg` file in the zip saying so. Software that reads `.cpg` (QGIS, newer ArcGIS) opens it without garbling. If older software that only takes GBK shows garbled text, export again and choose **Shapefile (GBK, for older Chinese software)**.

### Some team projects can't be exported

When the team's settings don't let data leave the app, **Export** is not in the menu and a layer's **Export** can't be tapped; sometimes you can only export the data you collected yourself. You see **This team's data can't leave the app**. See chapter 9.

## Opening files other apps send to GeoCrew

> This section has only been checked on an emulator, not on a real phone (to be checked: whether GeoCrew can be picked in WeChat, QQ and different brands' file managers).

KML, GPX, zipped Shapefiles and GeoTIFFs someone sends you in WeChat can be handed straight to GeoCrew:

1. In WeChat or a file manager, tap the file and choose "Open with another app", or tap "Share".
2. Choose **GeoCrew** in the list of apps.
3. GeoCrew opens and shows **Receiving files**. The files are copied into `导入/` inside the GeoCrew folder.
4. When it is done you see **Received n files**, and the file manager opens the `导入/` folder.
5. Tap a file, then **Import into “project name”** or **Add to “project name”**, as above.

Some things to know:

- What can be handed to GeoCrew: KML, KMZ, GPX, GeoJSON, GeoPackage, zip archives, GeoTIFF, DXF, CSV, and files whose type the other app can't tell (often the case for `.shp` and `.gpkg`). Photos and documents are not among them. Nor are Excel files: save one on the phone, then find it in the file manager and import it.
- The file is copied over; the original stays as it is. It goes into `导入/` because GIS files are read by their path, and the other app only gives a temporary address.
- If `导入/` already has a file of the same name, the whole batch gets a number added to its names, for example `路线 (2).shp`, `路线 (2).dbf`, so a Shapefile's files still match.
- When some files can't be read (the other app already deleted them, or won't let GeoCrew read them), the message says **n files could not be read**.
- If GeoCrew is opened for the first time and is still on the permissions page, finish that page first, then receive the files.
- When no project is open, the file menu says **Import into a project** and **Add to a project**; choose the project first.
- Files in `导入/` are not deleted by themselves. Once they are imported into a project they are no longer needed; clear them out in the file manager now and then.
- A Shapefile needs its `.shp`, `.shx`, `.dbf` and `.prj` files together. It's best to ask the sender to zip them; if they come one by one, pick them all at once and share them to GeoCrew.
