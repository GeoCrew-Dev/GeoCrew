# 3. The map

> Status: experimental, not yet checked item by item on a real phone.

Opening a project takes you to the map. Most field work happens on this page: looking at the basemap, finding your way, placing points, drawing lines and areas, measuring.

## What's on the map page

<!-- Screenshot: the whole map page, marking Leave, the title, Save, the toolbar, Menu, Place point and the AI assistant -->

- **Top left**: the **Leave project** button, the project's name and the **Save** button. When there are unsaved changes, the project name is followed by **Unsaved**, and only then can **Save** be tapped.
- **Right-hand column**: the toolbar, see-through round buttons. To start with they are **Layers**, **Undo**, **Redo** and **My position**; you can change them; see "Editing the toolbar" below.
- **Bottom**: **Menu** on the left, **Place point** in the middle, **AI assistant** on the right.

These solid buttons always stay in place: Leave, the title, Save, Menu, Place point and the AI assistant.

## The menu

Tap **Menu** to open a menu in levels. The first level has **Layers** and a few kinds of tools; tap one to see its tools, and Back to go up a level.

| Kind | Tools in it |
|---|---|
| **Edit** | **Undo**, **Redo**, **Add feature**, **Select in a ring**, **Snap** |
| **Map** | **Show all**, **Contours**, **Search**, **Go to coordinates**, **North up**, **Basemap**, **Screenshot**, **Export map as PDF**, **Bookmarks**, **Lock rotation**, **Show who changed it**, **Edit toolbar** |
| **Measure** | **Measure distance**, **Measure area**, **Measure azimuth**, **Pick coordinates**, **Measure attitude**, **Measure lineation** |
| **Location** | **My position**, **Record track**, **Share my location**, **Satellites**, **External receiver**, **Sun and declination** |
| **Analysis** | **Convert coordinates**, and six groups of analysis tools, **Overlay**, **Shapes**, **Check**, **Statistics**, **Elevation** and **Geology** (experimental) |
| **Data** | **Sync**, **Export**, **Files** |
| **Project** | **Chat**, **Team**, **Sign in on a computer**, **LAN workspace**, **Project settings**, **Close project** |

Some tools only show in certain cases: **Show who changed it** only in team projects; no **North up** while rotation is locked; some team projects have no **Export**, **Export map as PDF** or **Screenshot**; see chapter 9.

## The basemap

The basemap comes from Tianditu, and you need to fill in your own Tianditu key first. Without one, the map says **No Tianditu key: the basemap is empty.**; tap **Set key**.

### Filling in the Tianditu key

1. Register on the Tianditu website and apply for a key. (To be checked: which application type to choose when applying on the Tianditu website.)
2. On GeoCrew's home screen, tap **Settings**, then **Tianditu key**.
3. Fill in the key. A key is 32 characters of digits and the letters a–f; you are told if it's wrong.
4. Tap **Save**.

The key is kept only on this phone.

### Changing the basemap

1. In the **Menu**, tap **Map** → **Basemap**.
2. Pick **Imagery**, **Map** or **Terrain**.

Each basemap comes with labels (place names). Each project keeps which basemaps it uses and how they lie over each other, in the project itself; this stays on this phone and is not synced to teammates.

**Terrain** only goes down to level 14; **Imagery** and **Map** go to level 18. Zooming the terrain map past level 14 just enlarges the level-14 map, so it gets blurry and the place names don't get any denser; for detail, switch to **Imagery** or **Map**.

### Several basemaps at once

Basemaps can lie over each other, such as a see-through geological map over imagery (experimental).

1. First pick the one at the bottom, such as **Imagery**.
2. Open **Basemap** again and tap **Put it over the others** (the icon of sheets with a plus) to the right of another. Up to 10 at once.
3. In the **Basemaps** section of the **Layers** page, lower the opacity of the one on top, and the one below shows through.

Tapping a basemap's name uses only that one: the others are taken off. Showing, hiding, opacity, order and removing are all in the **Basemaps** section of the **Layers** page; see chapter 6.

### Offline basemaps from files

A basemap with no signal: put a map file in the phone's GeoCrew folder and use it as it is (experimental). MBTiles, PMTiles, GeoPackage (with tiles) and GeoTIFF files work. GeoCrew provides no map files; you bring your own.

1. Copy the file into the GeoCrew folder, by cable or with a file manager; a folder inside it is fine too.
2. In **Basemap**, tap **Offline basemap from a file**. It lists the files it finds. Choose one, change its name if you like, and tap **Save**.

- The file is used where it is: not copied, and never changed. Don't move or rename it afterwards; the map tells you when it can't be found.
- A big GeoTIFF is slow zoomed out. Make its pyramids on a computer first, or turn it into MBTiles.
- Vector tiles are drawn in a ready-made look: water, roads, buildings, land cover and boundaries, with the names of places and roads. English names come first where the file has them, then the local ones.
- To take one off, tap the bin beside it. That only takes it off the list; the file stays.

### A basemap that does not fit your points (GCJ-02)

Some online maps of China (Amap, Tencent and the like) have every place some hundred metres off on purpose, as the rules there ask: these shifted coordinates are called GCJ-02. On such a basemap your points lie beside the road. GeoCrew can draw them shifted along with it (experimental, off unless you turn it on):

1. Use the basemap first, and make sure that it really does not fit: stand at a crossing and look at the blue dot, or compare with Tianditu's imagery.
2. Tap **Map** → **Basemap** in the **Menu**, find **Points don't fit … : shift them with it** further down, and turn it on.

- Points, lines, areas, tracks, contours, teammates and your own blue dot are then drawn where that map has them. Tianditu, imagery and DEMs shown with it are moved too. Offline basemaps of vector tiles cannot be moved, and do not fit it.
- **Only the drawing is shifted.** What is saved, sent to your team and exported keeps its true coordinates, and a point placed on this map is turned back to its true place before it is saved. Forms and **Go to coordinates** always show true coordinates.
- The switch goes with the basemap: with another one, or with this one hidden, everything is drawn where it truly is.
- Leave it off for maps that fit already (Tianditu, MapTiler, your organisation's WMTS): they would be some hundred metres off.
- The formula is one found in public, never officially published, so there is no official figure for how good it is. Baidu's maps use another one (BD-09), which is not supported yet.

### MapTiler basemaps

MapTiler has satellite, outdoor, topographic and street maps (experimental). You need a key of your own, from cloud.maptiler.com.

1. In **Basemap**, tap **Add a MapTiler basemap**.
2. Choose a map, type the key and tap **Save**. GeoCrew asks MapTiler whether the key is good, and adds the map only if it is; the map then changes to it.

- The key is typed once: more MapTiler basemaps use the same one. To change it, tap the key to the right of the basemap. It is kept on this phone only: not synced, and not in the project file. While you type it shows as dots, so nobody sees it.
- MapTiler's terms: a free account is for non-commercial use only; you may not trace its maps to make data for commercial use; and you may not keep pictures of them, so screenshots and the small pictures on the home page leave this basemap out.
- Its credit and logo are at the bottom right of the map; tap one to open its web page.

There are no Mapbox, Azure or Google maps, as their terms don't allow an app like GeoCrew to use them.

### Choosing from a map service

Map services of an institute or a province are often WMTS or WMS: one address with many layers (experimental).

1. In **Basemap**, tap **Choose from a map service**.
2. Fill in **Service address** and tap **Read layers**. The address begins with `https://`, such as `https://…/wmts` or `https://…/wms`. If it has a key, type the whole of it: the key is kept apart, on this phone.
3. With many layers, type a few words in **Find a layer**. The grey ones can't be shown; under each it says why. Tap a layer.
4. The name and the credit are filled in as the server gives them; change them if you like. Tap **Save**, and the map changes to it.

- Tiles cut in longitude and latitude (WGS 84, CGCS2000), in the CGCS2000 Gauss-Krüger zones or in UTM show too: GeoCrew puts them where they belong on the map. Those in Xian 1980 or Beijing 1954 can't be shown yet.
- Tianditu's longitude and latitude tiles (`https://t0.tianditu.gov.cn/img_c/wmts?tk=your key`) are added this way too.
- A long list of layers takes a while to read; tap **Stop** if you don't want to wait.

### Adding a basemap of your own

If you have the tile address of another map service, you can add it (experimental). It works without a Tianditu key too:

1. In **Basemap**, tap **Add a basemap of your own**.
2. Fill in **Name**, **Tile address**, **Highest zoom** and **Credit**, then tap **Save**. The map changes to it.

- The address has to begin with `https://`, such as `https://…/{z}/{x}/{y}.png`: `{z}` is the zoom, `{x}` and `{y}` the column and row. Where rows are counted from the south (TMS), write `{-y}`; where there are servers a, b and c, write `{s}`. Where a key goes, put your key itself: GeoCrew keeps it apart from the address. Or write `{key}` there and type the key under **Key** below.
- For a WMTS or WMS address, use **Choose from a map service** above instead.
- Only Web Mercator tiles work here. Shifted maps (many online maps of China are) will be hundreds of metres off your points; GeoCrew doesn't correct that.
- **Credit** is shown at the bottom right of the map and in screenshots; word it as the provider asks. Check first that the provider allows this use.
- It is kept on this phone only: not synced, and not in the project file. A project only keeps which one it uses and its name; opened on another phone, the **Layers** page says **(not on this phone)**.
- To delete it, tap the bin beside it. It is taken off the open project too, which goes back to Tianditu imagery if it had no other; other projects no longer show it.

### Sending basemaps to teammates

Basemaps you added yourself can be saved as a file that teammates add on their phones, without typing the address again (experimental). Keys are not written to the file.

1. Under **Basemap**, tap **Send basemaps to teammates**, tick the ones to send, tap **Save as a file**, then **Share**.
2. Your teammate taps **Add from a teammate's file** under **Basemap** and picks that file.
3. Where it says **No key yet**, they tap it and fill in a key of their own.

- Offline basemaps from files on your phone can't go along: send the file itself.
- Any basemap with one of your keys in its name or address is left out, and you are told which. Some services hide the key in the middle of the address, where GeoCrew can't be sure: those are marked in red and not ticked. Tick one only after checking that it isn't a key.
- A basemap your teammate already has is not added twice.
- Tianditu needn't be sent: it's there once they fill in their own key.

### Map cache

Maps you have looked at are kept on the phone, so places you've seen still show when there is no signal.

- In the **Map** section of **Settings**, **Map cache** says how much is used of its limit, such as "120 MB used of 500 MB".
- Tap it to change the limit: 100 MB, 500 MB, 1 GB or 2 GB, 500 MB to start with. When it's full, the oldest is cleared first.
- Tap **Clear** on the right to clear the cache.
- GeoCrew never downloads maps ahead; it only keeps what you have looked at, for as long as the map server allows (whether they still show offline after that is to be checked). So before heading into the mountains, look over everywhere you're going while you still have a signal; that's all you'll be able to see.

(To be checked: how well the cache works offline has not been tried on a real phone yet.)

## Moving and zooming the map

- Drag the map with one finger.
- Spread or pinch two fingers to zoom, and turn two fingers to rotate the map.
- **Show all**: zooms to show every layer in the project.
- **North up**: turns the map back to north up.
- **Lock rotation**: north always stays up, and two fingers can't turn the map. Tap again (**Unlock rotation**) to go back. This setting holds for every project.

## Showing layers

Tap **Layers** in the toolbar to open the Layers page. The eye button in front of each layer shows or hides it. Unfold a layer to change its opacity. Details are in chapter 6.

## My position

The blue dot on the map is where you are:

- The circle round the blue dot is how accurate the position is, drawn in metres on the ground.
- The fan in front of the blue dot is the way the phone is facing, already turned to true north.

Tap **My position** in the toolbar to move the map to where you are. The first time, if location isn't allowed yet, the phone's permission box comes up first.

GeoCrew uses the phone's own location; it doesn't need Google services. When there is no position, it says **No position from the phone**. When the phone's location switch is off, tapping **My position** also says **No position from the phone** (**Location is off** is only shown when recording a track): pull down from the top of the screen, turn location on and tap again.

**If you turned location on after opening the map, the blue dot may not show**: **My position** can still move there, but the map has no blue dot or accuracy circle, and **Share my location**, if it's on, can't send your position. Lock the screen and unlock it again, or leave the map and come back, and it's fixed. Before setting out, turn location on first, then open the map.

### Satellites

In the **Menu**, tap **Location** → **Satellites** to see how well the phone is getting its position right now:

- Whether the position comes from satellites or from the network (a network position only says roughly where you are; don't use it for placing points).
- How many seconds ago the position was found, and roughly how many metres it may be off.
- How many satellites are seen and how many are used, listed separately for BeiDou, GPS, GLONASS, Galileo and so on, each followed by how strong the used satellites' signal is on average (higher is better; above 30 is usually good).

Right after location is turned on it takes a while, and the page says **Listening for satellites**. Indoors, between buildings or under trees, fewer satellites are used and the error is bigger. This page only shows; it doesn't record anything.

### External RTK receivers

A phone by itself is metres off. For centimetres, use an external RTK receiver (experimental; not tried with a real receiver yet).

First set it up in the receiver's own software: turn on NMEA output with GGA and GST, once a second.

1. Turn the receiver on. For Bluetooth, pair it in the phone's Bluetooth settings first; for USB, plug in the cable.
2. In the **Menu**, tap **Location** → **External receiver** and pick the receiver.
3. Choose which datum its coordinates are in: the same as your correction account's. If you're not sure, ask whoever bought the account.
4. Tap **Use its position**. The page shows whether the solution is fixed, float or single, how far off it may be, and how old the corrections are.

- **While it's in use, points, tracks, the blue dot and the camera all use its position. If it disconnects there is no position; GeoCrew never quietly goes back to the phone's**, so you are never metres off without knowing. To use the phone, tap **Stop using it, use the phone**.
- **Antenna height** is from the ground to the antenna, measured with a tape. It only affects heights; keep the pole upright.
- **Only place points with a fixed solution**: until it's fixed, **My position** doesn't move the crosshair and says what the solution is now.
- To keep each point's error, and whether it was a fixed solution, add **Position error and source** to the point layer; to be surer of a point, stand still for an average position. Both are in chapter 4.
- While the receiver is in use, a small strip on the map says whether the solution is fixed, float or single, how far off it may be, and for how many seconds no corrections came. It turns red when the solution is not fixed, corrections are lost or the receiver is not connected. Tap it to open the receiver's page.
- If a USB cable comes loose or Bluetooth is turned off for a while, it goes on by itself once that is put right.
- **Corrections (NTRIP)**: the phone fetches corrections over the internet and passes them to the receiver. Fill in the server, port, user name and password from your provider, tap **List mountpoints** and pick one, then **Start corrections**. Leave it empty if the receiver goes online itself or uses a radio. The password stays on this phone; with another server, port or user name it has to be typed again.
- Corrections in WGS 84 or ITRF are half a metre to a metre off CGCS2000 in China, and GeoCrew doesn't convert them. To match CGCS2000 maps, ask the provider for a CGCS2000 port or mountpoint.
- Receivers with Bluetooth Low Energy only, and USB cables with a CH340, CP210x or FTDI adapter, can't be connected yet.

### Sun and declination

In the **Menu**, tap **Location** → **Sun and declination**. At the top, choose whether it is worked out for **My position** or the **Middle of the map**; the arrows change the date. No network is needed.

- **Gets light, sunrise, sunset, gets dark**: at what time, and in which direction the sun comes up and goes down. By day it also says how long until sunset. This is for flat ground: in a valley the sun comes up later and goes down earlier. Times are good to about a minute.
- **Where the sun is**: its direction and height now. Drag the slider for another time, to see which slope is in the shade at three in the afternoon, say. Without a compass, facing the sun tells you where north is.
- **Magnetic declination**: how far a compass' north is from true north, east positive, west negative.
- **Grid convergence**: how far the upright lines of a map's grid are from true north. Pick the 3° or the 6° zone, whichever your map uses.
- **An azimuth read off a compass**: what to add or take off for the true azimuth, and to plot it on the map's grid. The other way about, an azimuth measured on the map and walked by the compass, is written below it. Leave it as it is if your compass is already set for declination.

The declination is from the World Magnetic Model WMM2025, good until the end of 2029. It knows nothing of iron, magnetite and power lines near you. The whole app uses the same one: measured azimuths, attitudes and photo directions are turned to true north by it.

### Going to a point

To walk back to a point you placed before, or to one marked at the desk:

1. Tap the point on the map to open its form, and tap **Go here**.
2. Choose how to go:
   - **On foot, led on the map**: an orange line joins your position to the point, with how far it is, which way to go and the azimuth. The arrow turns with the phone: when it points straight up, you are facing the point.
   - **By car, with Amap (Gaode)** or **By car, with Baidu Maps**: opens the map app on your phone with the destination filled in. GeoCrew hands over true coordinates, and the app converts them itself.
3. When you arrive it says **You're there**. While the position is still rough it says **It's close by; the position isn't exact enough yet**; wait for the error to shrink before you search.
4. Tap the cross on the right to stop.

It points in a straight line and doesn't know about rivers, cliffs or walls, so watch your way. On a phone without a compass the arrow is drawn as on a map with north up. In a team project kept inside the app (such as a confidential one), only walking is offered: its coordinates aren't handed to other map apps.

## Searching: place names, coordinates, bookmarks, features

In the **Menu**, tap **Map** → **Search** (add it to the toolbar if you use it often). One box searches:

- **Coordinates**: `34.48, 110.08`, `110.08 34.48` or `34°29′N 110°5′E`, longitude or latitude first. For projected coordinates, use **Go to coordinates**.
- **Bookmarks** of this project, by name.
- **Features in this project**: by name first, then by any other text of theirs. Those hidden by a filter are found too; a layer too big to be shown is not searched, and is named.
- **Place names** in files you put on the phone yourself; no network is needed.

Chinese names can be typed by the first letters of their pinyin (`hs`) or the whole of it (`huashan`). Among names that fit as well, the ones nearest the middle of the map come first.

Tap a place name and the map goes there and marks it with an orange dot, with its name and coordinates above: the arrow takes you there (on foot or by car), the magnifying glass goes back to the list, and **×** removes the mark. The dot is not saved in the project.

### Adding files of place names

GeoCrew comes with no place names; you find your own. With the search box empty, tap **Add a file of place names**, or put the file in the folder `地名` in the GeoCrew folder. What can be used:

| File | What it needs |
|---|---|
| A table as CSV or txt | A first line with the columns' names: one for the name (name, 名称, 地名), longitude (lon) and latitude (lat) in degrees; a kind (type) and other names (alias) are used when there. In UTF-8, or as Excel in Chinese saves it |
| GeoPackage | Layers with a field for the name, in any CRS; for areas and lines the middle is taken |
| GeoNames txt | A country's file from geonames.org, such as CN.zip: pick it as it is with **Add a file of place names**, it is unzipped for you; unzip it first when you put it in the folder yourself (the data is under CC BY: name the source where you use it) |

The first time a file is gone through, which shows how many names so far; after that only when it changes. Delete those you no longer want in **Files**.

## Going to coordinates

1. In the **Menu**, tap **Map** → **Go to coordinates**.
2. Pick a coordinate system. For a projected one (such as Gauss-Krüger), fill in **Northing (X)** and **Easting (Y)**.
3. Fill in the coordinates. Latitude and longitude can be decimal degrees or degrees, minutes and seconds, such as `114°18′18.5″` or `114 18 18.5`, with an `E`, `W`, `N` or `S` (or the Chinese 东, 西, 南, 北) in front or behind; 东经 and 北纬 work too, such as `E114°18′18.5″`, `30°36′北` or `东经114°18′`. West and south count as negative. Full-width digits and symbols typed with a Chinese keyboard work too.
4. Tap **Go**.

When the coordinates can't be converted, it says **These coordinates don't convert**.

With Gauss-Krüger coordinates, watch the zone number:

- **Northing (X)** is the distance to the equator, usually 7 digits. For **Easting (Y)**, look at how many digits the map sheet or instrument gives:
  - 8 digits with the zone number in the first two (such as `38512345.6` in 3° zone 38): pick a coordinate system with "zone 38" in its name, such as "CGCS2000 / 3-degree Gauss-Kruger zone 38".
  - 6 digits (such as `512345.6`): pick one with the central meridian in its name, such as "CGCS2000 / 3-degree Gauss-Kruger CM 114E".
- With the wrong one, the map jumps somewhere far away, or says the coordinates don't convert. The same happens if X and Y are swapped.
- 3° and 6° zones are numbered differently (3° zone 38 has its central meridian at 114°, 6° zone 19 at 111°); first find out which one your data uses.

For picking a coordinate system, see "The coordinate system picker" below.

## Measuring

Pick a tool under **Measure** in the **Menu**. While measuring there is a result bar under the map; tap the map to add points.

| Tool | How to use it | Result |
|---|---|---|
| **Measure distance** | Tap each point in turn | The total length along the line through the points |
| **Measure area** | Tap the points of a ring in turn | The area inside |
| **Measure azimuth** | Tap a start and an end | The true and magnetic azimuth and the distance; a third tap starts again |
| **Pick coordinates** | Tap a place on the map | Its latitude and longitude (decimal degrees and degrees, minutes, seconds) |

Buttons on the result bar:

- **Undo last point**: takes away the last point tapped.
- **Clear**: starts again.
- **Copy**: copies the result. **Pick coordinates** copies it as "latitude, longitude".
- **Close**: ends measuring.

Notes:

- Distances are worked out on the WGS84 ellipsoid.
- Areas are worked out on a sphere of the Earth's mean radius: good enough in the field, but not a survey-grade area.
- The magnetic azimuth uses the local declination from the World Magnetic Model.
- Distances and areas are flat (on the ellipsoid's surface) and don't count height differences: measured along a steep slope, they are shorter than the way you actually walk.
- The azimuth is the direction from the start towards the end. When the two points are far apart the direction slowly changes along the way; this is the one at the start. The declination is taken at the start too.
- When measuring an area, don't let the line cross itself (such as a figure of eight), or the area comes out wrong. There's no need to go back to the first point; GeoCrew joins it up itself.
- Taps while measuring don't snap to existing points or lines; the point is exactly where you tap. To measure between existing points, zoom in and tap carefully.
- Units: distances under 1 km are written in metres, to 0.1 m, such as "856.2 m"; from 1 km up in kilometres, such as "12.345 km". Areas under 1 hectare (10,000 m²) are in square metres; under 1 km² in hectares (ha), such as "2.35 ha"; larger in square kilometres (km²). One hectare is 15 mu. The length and area in the top bar while drawing lines and areas, and the length while recording a track, are written the same way.

<!-- Screenshot: the result bar while measuring a distance -->

For **Measure attitude** and **Measure lineation**, see chapter 4.

## Converting coordinates

1. In the **Menu**, tap **Analysis** → **Convert coordinates**.
2. Pick **From** and **To** coordinate systems.
3. Fill in the coordinates. The converted result shows underneath as you type.
4. You can tap **Map centre** to fill in the coordinates of the map's centre.
5. Tap **Swap** to swap the two coordinate systems.
6. Tap the copy button next to a result to copy it, or **Show on map** to move the map there.
7. Tap **Close** to finish.

Projected results are given to the millimetre, latitude and longitude to 7 decimal places, together with degrees, minutes and seconds.

### The coordinate system picker

Making a new layer, going to coordinates and converting coordinates all use the same coordinate system picker:

1. Tap the coordinate system field to open a full-screen search page.
2. Type in **Search name or code**. Chinese works too, such as "西安80", "北京54", "国家2000", "高斯", "三度带", "38带" or "中央经线114".
3. You can show only **Geographic** or **Projected** coordinate systems, or only those usable **Here**.
4. With nothing typed, it lists **Recent** and **Common** coordinate systems. **Common** works out from the map's centre which Gauss-Krüger 3° and 6° zones (with and without the zone number) and which UTM zone you are in.
5. You can also paste a PROJ string or WKT as a **Custom** coordinate system.

**Conversions between Xi'an 80, Beijing 54 and CGCS2000 are estimates**, with limited accuracy: they may be tens of metres off. With the local seven parameters they can be exact (experimental):

1. In the coordinate system picker, tap **Xian 1980 or Beijing 1954 with your seven parameters**.
2. Choose **Xian 1980** or **Beijing 1954**, then **Gauss-Krüger (X, Y)** or **Longitude and latitude**. For Gauss-Krüger, fill in the central meridian; where eastings begin with the zone number, **False easting (m)** does too: 39500000 for zone 39.
3. Fill in the seven parameters and tap **OK**. Use the set that goes from the old system to CGCS2000 or WGS 84, with shifts in metres, rotations in seconds and scale in ppm. With only three shifts, fill in 0 for the rotations and the scale.

- The set for the other way gives a result too, but one farther off. Check with a point whose coordinates you know in both: in **Convert coordinates**, from this system to CGCS2000.
- Next time, tap **Fill in the parameters used last** instead of typing them again.
- Seven parameters are usually good only for the area they were made for; elsewhere you need another set.
- For a layer you already have in Xian 1980 or Beijing 1954 (an imported Shapefile, say): menu **Analysis** → **Shapes** → **Change coordinate system**, choose the entry with your seven parameters under **What it is really in** and CGCS2000 under **Into coordinate system**. The converted layer is saved as a new one. A layer whose file gives the wrong coordinate system is put right the same way: choose the right one under **What it is really in**.

## Analysis tools (experimental)

Under **Menu** → **Analysis**, below **Convert coordinates**, are six groups of analysis tools: **Overlay**, **Shapes**, **Check**, **Statistics**, **Elevation** and **Geology**. Tap a group to list its tools; a group with no tools yet doesn't show. These are there now:

| Group | Tool | What it does |
|---|---|---|
| **Overlay** | **Clip** | Keeps only the parts of a layer inside the areas of another area layer; lines and areas are cut at the areas' edges. If an area's edges cross themselves, this (like Erase, Intersect and Union) can't be worked out and says so: use **Repair geometry** first |
| **Overlay** | **Erase** | The opposite of Clip: takes away the parts inside the areas |
| **Overlay** | **Intersect** | Keeps the parts inside the areas and gives them that area's fields (the field names start with the area layer's name, such as `地块_名称`; if that's taken, `地块2_名称`) |
| **Overlay** | **Union** | Lays two area layers over each other, cuts them where they meet, and gives each piece the fields of the areas it lies in |
| **Overlay** | **Merge layers** | Puts two point (or line, or area) layers into one, keeping the fields of both; a field with the same name but another type gets a field of its own, such as `深度2` |
| **Overlay** | **Join by location** | Gives each point the fields of the area it lies in, such as the formation a sample is in; you can keep only the points inside an area |
| **Overlay** | **Join by field** | Brings another layer's fields over by matching one field (such as the sample number); the number 7 and the text "7" match, but the texts "007" and "7" don't |
| **Shapes** | **Buffer** | Widens each point, line and area by a distance, giving an area layer |
| **Shapes** | **Simplify** | Takes out the vertices where lines and areas only bend a little, by metres; areas stay areas |
| **Shapes** | **Smooth** | Rounds off the corners of lines and areas, 1 to 5 times, each time doubling the vertices |
| **Shapes** | **Add points along lines** | Adds evenly spaced points on each segment of lines and areas, so no two points are further apart than the metres given; the new points lie on the old segments |
| **Shapes** | **Centre points** | Takes a centre point for each feature; with **Keep the point on the feature** ticked, even a hook-shaped area gets a point that lies inside it |
| **Shapes** | **Areas to lines** | Turns areas' edges into lines; the edge of each hole is a line too |
| **Shapes** | **Lines to areas** | Makes areas from lines joined end to end; a ring inside another ring becomes a hole, and lines not joined up don't count |
| **Shapes** | **Points to line** | Joins points into lines in the order of a field (such as the point number), and can split them into several lines by another field (such as the route); point 10 comes after 9 |
| **Shapes** | **Take out vertices** | Turns each vertex of lines and areas into a point, with the original fields and which vertex it is; you can keep only the two ends of lines |
| **Shapes** | **Split lines** | Cuts lines into pieces: by length (one piece every so many metres), by points (where points in a point layer lie near the line), or one piece between each two vertices |
| **Shapes** | **Bounds** | Draws a frame round each feature (or the whole layer): a north-south rectangle, the smallest turned rectangle, the convex hull, or a circle |
| **Shapes** | **Move, turn and scale** | Moves features some metres east and north, turns them some degrees clockwise and enlarges them some times; for example to put back boundaries from an old map that sit off as a whole |
| **Shapes** | **Thiessen polygons** | Draws for each point the area closer to it than to any other point, such as the area each rain gauge covers |
| **Shapes** | **Grid** | Lays square cells of the size given over the whole layer, each with its row and column number |
| **Shapes** | **Single parts** | Splits a feature with several areas (or lines, or points) into one feature each, copying the values |
| **Shapes** | **Split by field** | Splits a layer into several by the values of a field, such as one layer per lithology; features with that field empty are left out |
| **Shapes** | **Extract features** | Saves the features that meet a condition as a new layer, such as the points whose lithology is limestone; the condition is filled in as for a layer's filter, the fields, style and photos go along, and the layer itself stays as it is |
| **Shapes** | **Parallel lines** | Draws parallel lines on one or both sides of lines at the distance given, such as the edges on both sides of a road |
| **Shapes** | **Change coordinate system** | Puts the layer into another coordinate system and saves it as a new layer; where the layer says a wrong one, or to use seven parameters, fill in **What it is really in**; with Beijing 54 or Xi'an 80 it warns that the conversion is only an estimate |
| **Shapes** | **Points along lines** | Puts a point every so many metres along each line from its start, plus the start and the end, each with its distance from the start (`里程_米`); for example a sample point every 50 m along a section line |
| **Shapes** | **Point at a chainage** | Puts one point on each line at a given number of metres from its start; the distance is measured flat on the map, not along the slope; lines that aren't that long get no point, and you are told |
| **Shapes** | **Points onto lines** | Moves each point to the nearest place on the nearest line, recording its chainage along the line (`里程_米`) and how far off the line it was (`离线_米`), and gives it that line's fields; for example putting sample points onto a section line |
| **Shapes** | **Line crossings** | Puts points where lines cross or touch, with both lines' fields; with no other layer picked, it finds where the layer's own lines cross each other |
| **Shapes** | **Point by bearing and distance** | Works out a new point from each point by a bearing and a distance, such as fixing a target from a station by a compass reading and a paced distance; bearings are measured clockwise from true north, so add the declination to a magnetic bearing first; it can draw lines from the station too; for the bearing and for the distance, pick **One number** (the same for all points) or **A field of each point** |
| **Check** | **Check geometry** | Finds badly drawn lines and areas, such as ones crossing themselves or edges that don't close, and puts a point at each with what the problem is |
| **Check** | **Repair geometry** | Saves a repaired copy of badly drawn lines and areas, such as splitting a bow-tie area into two; ones without problems stay as they are. A line shrunk to one spot or an area flattened to a line can't be repaired: it is left out of the new layer, and you are told how many |
| **Check** | **Fill holes** | Fills the holes in areas, optionally only those smaller than the area given, such as little gaps left by tracing |
| **Check** | **Remove small areas** | Takes away scraps smaller than the area given (in m²), such as slivers left after an overlay; for features in several pieces only the small pieces go |
| **Check** | **Remove duplicates** | Takes away features in exactly the same place (and with the same values, to start with), such as a file imported twice; the first is kept |
| **Statistics** | **Field statistics** | Looks at a field's values: how many features, how many empty, the minimum, maximum, mean, median and standard deviation of numbers, and the most common values; makes no new layer |
| **Statistics** | **Count by area or by class** | Counts how many points are in each area (optionally adding up a field and working out how many per km²) and saves an area layer; or counts how many features have each value of a field and lists them |
| **Statistics** | **Nearest feature** | Finds for each point the nearest feature in another layer, with its values and the distance (in metres), such as which fault each sample is nearest to |
| **Statistics** | **Cluster points** | Sorts points that lie close together into clusters and writes the cluster number on each point; lone points get no number; the dialog says how many clusters there are |
| **Statistics** | **Standard deviational ellipse** | Shows which way a group of points spreads: draws an ellipse whose long axis is the way the points spread most, each half-axis one standard deviation; it can draw one per value of a field; a second layer holds each group's mean centre. Groups with fewer than three points, or all in a line, can't be drawn |
| **Statistics** | **Line length in areas** | How long the lines in each area are, such as the total length of faults in each map unit: the new layer is a copy of the area layer with a `线长_米` field; a line running exactly along the edge two areas share counts for both |
| **Statistics** | **Measure into fields** | Writes points' X and Y, lines' lengths and areas' areas and perimeters (in metres and m², on the ellipsoid) into new fields, saved as another layer |
| **Elevation** | **Contours** | Draws contour lines from a height raster (DEM) at the contour interval given, each line with its height |
| **Elevation** | **Raster value to points** | Gives each point the height from a DEM (or the value of another single-band raster) in a new field; it interpolates from the four cells around, not just the one it's in; points outside the raster get an empty value |
| **Elevation** | **Slope and aspect** | Works out the slope and aspect where each point lies (both in degrees, aspect clockwise from north; flat ground has no aspect); points on the DEM's outermost ring of cells can't be worked out |
| **Elevation** | **Elevation profile** | Takes a point every so many metres along a section line (plus the start and end), each with its chainage (the flat distance on the map) and height; tap **Show profile chart** when it is done, see "Profile chart" below |
| **Elevation** | **Elevation in areas** | The heights in each area: the number of cells, the lowest, highest, the difference, and the mean (counting only cells whose centres are inside); areas smaller than one cell can't be worked out and have 0 cells |
| **Elevation** | **Climb, grade and walking time** | For each line: the heights at the start and end, the lowest and highest, the total climb and descent, the length, the mean grade, and roughly how many minutes it takes to walk there and back (by Tobler's hiking function, without rests) |
| **Elevation** | **Relief round points** | The lowest and highest height within a distance of each point (100 m to start with), and the difference |
| **Elevation** | **Inverse distance to points** | Uses a number field of sample points, weighted by how far away they are, to work out a value at each point of another point layer; samples written like "<0.05" that aren't numbers are left out, and you're told how many |
| **Elevation** | **Quickest way on foot** | Goes from each point to the next in the layer's order, estimates walking speed from the slope, and finds the quickest way, with minutes and length for each leg; it only looks at slope, not vegetation or roads |
| **Geology** | **Apparent dip** | Given a section direction, works out each attitude's apparent dip in the section and which way it dips; a level bed (dip 0, dip direction may be empty) has an apparent dip of 0 |
| **Geology** | **Mean attitude** | The mean dip direction and dip of a set of attitudes, optionally grouped by a field such as the formation, one point per group with the count, the K value and the 95% confidence angle; nearly vertical beds dipping both ways average correctly too |
| **Geology** | **Fold hinge** | Works out the trend and plunge of a fold's hinge from attitudes on its two limbs, optionally grouped by fold; a group measured on only one limb can't give a hinge, and you're told |

They all work the same way:

1. Tap a tool and its form comes up. Layers and fields are picked from lists, choices are tapped, and numbers have their units beside them. Some boxes follow a choice: **Split lines** by length only asks how long each piece is, and by points only asks which point layer to use.
2. Fill it in and tap **Run**. The dialog can't be closed while it works, and says how far it is when it can count. If you don't want to wait, tap **Cancel**: it says **Stopping…**, then goes back to the form as you filled it in, and no layer is made (some tools take a moment to stop). When it's done it gives the new layer's name; tap **Open attribute table** to see its table, or **Zoom to layer** to show it on the map. **Field statistics** makes no layer and lists the numbers in the dialog.
3. If some features weren't used (for example ones with no shape), it says how many and why. When it can't be done (for example the layer has no areas, or too many points), it says why too.

Notes:

- The tools only use **saved** features. If the layer has unsaved changes, save or discard them first.
- The result is a new layer, saved at once and not undoable; if you don't want it, delete that layer. The original layer doesn't change.
- Buffers are measured in metres, in a projection centred on the median of the features' positions. If a feature in the layer is more than 500 km from that centre, it isn't done and you're told which layer, for example when a point was typed in as 0, 0 by mistake.
- Contours first turn the raster's values into real heights with the raster's own scale and offset.
- **Elevation in areas**, **Relief round points** and **Quickest way on foot** look at up to 4 million pixels of a DEM at once: about 3,600 km² with 30 m pixels, about 100 km² with 5 m pixels. Beyond that nothing is made: split the area and run it in parts.
- A tool makes a layer of at most 20,000 features and 500,000 vertices (for contours estimated first, from the size of the DEM and the interval). When there would be more, it makes nothing: clip the area smaller, or use a larger interval, distance or cell size.

### Profile chart

When **Elevation profile** is done, tap **Show profile chart** in its dialog. To see it again later, tap the layer's ⋮ on the layers page → **Show profile chart**.

- Distance runs across, height runs up. Above the chart are the heights at the start and end, the highest and lowest, and how many times larger heights are drawn.
- **Heights drawn** can be **Auto**, 1×, 2×, 5× or 10×. **Auto** picks one that shows the relief well. When the times you pick make the chart too tall for the screen, the whole chart is drawn smaller and the times stay the same.
- Hold a finger on the chart and move it: the distance and height there show above, and an orange dot marks the same place on the map.
- Where the DEM has no data the line breaks off.
- When the layer comes from several lines, or a line in several parts, pick one in **Which part**; one shows at a time.
- The picture button at the top right, **Save as a picture**, saves a PNG with a title, scales and units, which you can then share. Some team projects don't let data leave the app; then the button isn't there, see chapter 9.

The chart is found by the field `chainage_m`: if you rename it, ⋮ no longer has **Show profile chart**. With a filter on, the chart only has the points that match.

## Bookmarks

A bookmark remembers where the map is now and how far it's zoomed, so you can come back.

1. In the **Menu**, tap **Map** → **Bookmarks**.
2. Tap **Add**, fill in the **Name** and tap **Save**.
3. Later, tap a bookmark in the list and the map goes back there.
4. To get rid of one, tap the delete button on its right and confirm with **Delete**.

With no bookmarks yet, the list says **No bookmarks yet**.

Some things to know:

- A bookmark keeps the map's centre, zoom and rotation. With **Lock rotation** on, going back to a bookmark keeps north up. Each bookmark in the list shows its centre's latitude and longitude underneath.
- Adding and deleting bookmarks are saved into the project at once; there's no need to tap **Save**, and they can't be undone with **Undo**. Think before deleting.
- Bookmarks are kept in the project file, so they go along when the project is copied to another phone. A team project's bookmarks aren't synced; teammates can't see yours.

## Screenshots

1. In the **Menu**, tap **Map** → **Screenshot**.
2. The screenshot has only the map, without the buttons. It is saved as a PNG in `导出/` in the GeoCrew folder.
3. When it's done you see **Exported to** and where the file is. You can tap **Share** to send it.

If it doesn't work, it says **Screenshot failed**.

Some team projects can't take screenshots because of the team's settings; then the menu doesn't have it; see chapter 9.

## Exporting the map as a PDF

Draws what the map shows again on an A4 page, true to scale when printed (experimental).

1. Move the map to what you want to print. In the **Menu**, tap **Map** → **Export map as PDF**.
2. Change the **Title** if you like, and choose a **Scale**. The one chosen at first holds all that the map shows now; with a bigger one, only the middle is printed.
3. Tap **Export**. When it's done you see **Exported to** and where the file is. You can tap **Share** to send it.

- The page has a grid with its coordinates in metres, a scale bar, a north arrow and a legend. The legend lists only what is on the page.
- In China the map is drawn in the CGCS2000 3-degree zone for the middle of the map, without the zone number in front of the eastings; elsewhere in the UTM zone. The coordinate system is written at the bottom left.
- Colours, sizes, names and attitude symbols follow the layers' styles. White names can't be read on paper, so they are printed dark. Where names crowd each other, some are left out.
- Hidden layers and features left out by a filter are not printed. Nor are the basemap and rasters.
- The grid's lines run to grid north and the arrow points to true north, so a small difference between them is normal.
- Print at **actual size**, not **fit to page**, or the scale won't be right.
- In China, a map to be published has to be reviewed first.

When the map shows more than a page holds even at 1:2 500 000, it asks you to zoom in first.

## Show who changed it

In a team project, each feature's label can have an extra line of small text under it, saying who last changed it. Your own changes say **Me**.

1. In the **Menu**, tap **Map** → **Show who changed it**.
2. Tap again to turn it off.

This switch is remembered for each project.

For now it only shows the last person who changed it, not who collected it. (Later: showing who collected it.)

## Editing the toolbar

The toolbar column on the right can be set up the way you like:

1. In the **Menu**, tap **Map** → **Edit toolbar**.
2. The **On the toolbar** section has the buttons there now; you can **Move up**, **Move down** or **Take off** each one.
3. The other tools are listed below by kind; tap **Put on** to add one to the toolbar.
4. To go back to the default, tap **Default** at the top right.

When one column isn't enough, a second column goes to its left, two at most. Buttons that don't fit in two columns aren't shown; the editing page still lists them under **On the toolbar** and says nothing about it. Use those tools from the menu, or move the ones you use often up. How many fit in a column depends on the screen's height; fewer fit in landscape. The button of a tool in use (measuring, locked rotation, a track being recorded) lights up. The toolbar is set on the phone and is the same in every project.

## Rasters and heights

Raster files such as GeoTIFFs can be added to a project to show, such as imagery and DEMs. How to add them is in chapter 8.

Height data (DEMs) can be switched between three ways of showing, **Grey**, **Hillshade** and **Relief**, in the raster's menu on the **Layers** page.

After you replace a DEM with another file of the same name, GeoCrew reads it again when the map opens, and **Relief** spreads its colours from the new file's actual lowest to highest height. The `.aux.xml` file beside it is not deleted or changed.

### Contours of what the map shows

When the project has a DEM, tap **Map** → **Contours** in the **Menu**: contours of the part on the screen are drawn over the map. No layer is added and nothing is saved.

- How far apart they are goes by the zoom and is written above the map; they are wider in steep country and closer on flat ground. Every fifth is thicker, with its height.
- They are drawn again once the map comes to rest; the old ones stay until the new ones are ready.
- With several DEMs, the top one shown at that place is used; a picture in shades of grey comes after any DEM.
- With a big DEM this takes from a few seconds to a quarter of a minute, and the panel says so. **Make it faster zoomed out** on the **Layers** page speeds it up for good.
- Zoomed in closer than the DEM's own cells, the small bends in the lines are worked out, not real ground.
- To keep contours as a layer or export them, use the contour tool under **Analysis** → **Elevation** (see the analysis tools).

## Common situations

- **The basemap is blank**: check whether the Tianditu key is filled in and right, and whether the phone has a connection. Offline, only cached places show; once the signal is back, the missing parts fill in by themselves after a dozen seconds or so.
- **The blue dot doesn't move, or is far off**: go somewhere open and wait a while. A big accuracy circle means the position isn't accurate yet. Open **Location** → **Satellites** to see how many satellites are used and whether the position comes from satellites.
- **The fan points the wrong way**: the phone's compass is thrown off by iron and magnets nearby. Move away from them and wave the phone in a figure of eight to calibrate it. The map doesn't tell you to calibrate; only measuring an attitude says **The compass is not accurate**.

## Why it works this way

- **Why you need your own Tianditu key**: the GeoCrew project doesn't provide a shared key and doesn't host or hand out map data. Each person connecting straight to the map service with their own key is the safest under the law, and the data only goes between you and the map service. The cost is applying for a key once yourself.
- **Why you can't download an area of map ahead**: like a browser, GeoCrew's cache keeps the maps you've looked at by the rules the map server gives, and doesn't grab whole areas ahead, so as not to break the map service's rules. That's why you look over where you're going while you still have a signal.
