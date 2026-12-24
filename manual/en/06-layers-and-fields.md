# 6. Layers and fields

> Status: experimental, not yet checked item by item on a real phone.

A layer holds one kind of feature, such as "field points", "routes" or "sample points". Each layer holds only one kind of shape (points, lines or areas) and has its own fields, colour and style. All layers are managed on the **Layers** page.

## Opening the Layers page

On the map, tap **Layers** in the toolbar, or tap **Layers** in the **Menu**.

<!-- Screenshot: the Layers page, with a few folded layers, a group, a raster and two basemaps -->

From top to bottom the page has:

1. **Layers**: point, line and area layers, groups, the rasters you added (imagery, DEMs and the like) and the basemaps are all in one list, those higher up drawn over those below. Until you change the order, vector layers are on top, rasters under them and basemaps at the bottom. A basemap says **Basemap** under its name.
2. **At the bottom**: **New layer** and **From file**. In a team project, layers a teammate deleted are listed here too; see "Layers the team deleted".

With no layers yet, it says **No layers**.

## Each layer's row

Each row, from left to right:

- **Drag handle** (≡): hold it and drag up or down to change the layers' order.
- **Legend swatch**: the layer's colour, shaped for points, lines or areas; a layer coloured by value shows its first few colours.
- **Name and count**: for example **Field points**, "12 points". With a filter on it reads "12 / 340 points": 12 of the 340 match. In a team project, a layer not yet on the server shows **Not on the server yet**.
- **Eye**: shows or hides the layer.
- **⋮** (**More**): everything you can do with the layer; see below.

Tap a row to unfold it and see the full legend and the **Opacity** slider.

Hidden layers are not in the list of layers when placing points.

## The order of layers

A layer higher in the list is drawn on top. There are two ways to change the order:

- Hold the handle at the left of the row and drag up or down; it is saved when you let go. Hold it at the top or bottom of the list for a moment and the list scrolls by itself, faster the longer you hold.
- Tap **Move up** or **Move down** in the ⋮ menu.

Rasters and basemaps drag just the same: drag imagery above some layers and it covers them; drag an area layer under half-transparent imagery and the imagery is drawn over it. When you can't see a layer, first check whether an opaque raster or basemap is above it.

Dragging only swaps places within one level: between top-level layers and groups, or between layers in the same group. A layer can't be dragged into another group; use **Move to group** in the ⋮ menu to move it in or out of a group.

- When you drag a group, it folds first and its layers go with it; it unfolds again in its new place when you let go.
- A raster can go in a group too, and is hidden with it. Basemaps stay at the top level, and a layer group of points, lines and areas takes only its own parts.
- Conflict marks, tracks, measurements and your own position are always on top; no raster covers them.

Where new and imported layers go: while nobody has changed the order in the project yet, new layers go after the other vector layers (in the order they were made). After the order has been changed once, new layers go at the top, as in QGIS. A new raster goes above the other rasters or, with none, above the basemaps. With **Ungroup**, the group's layers go back where the group was, in their old order.

## A layer's ⋮ menu

A vector layer's ⋮ has:

| Item | What it does |
|---|---|
| **Zoom to layer** | Zooms the map to the layer's extent |
| **Attribute table** | Opens the attribute table; see chapter 7 |
| **Show profile chart** | Only on layers made by **Elevation profile**; see "Profile chart" in chapter 3 |
| **Style** | Colour, size, colouring by value, labels; see below |
| **Copy or save style** | Puts the style on other layers, saves it to a file, or takes one from a file; see below |
| **Fields** | Add, delete and rename fields, value ranges, dropdown lists; see below |
| **Calculate field** | Fills a whole field with what an expression comes to; see below |
| **Filter**, **Clear filter** | Shows only the features that match; see "Filter" below |
| **Save filtered as layer** | Only while the layer has a filter; see "Filter" below |
| **Move up**, **Move down** | Changes the order |
| **Move to group** | Puts it in a group or takes it out |
| **Export** | Exports this one layer to a file; see chapter 8 |
| **New layer like this** | Makes a new empty layer with the same fields |
| **Copy layer** | Makes a copy together with its saved features; see below |
| **Rename** | Changes the layer's name |
| **Layer info** | **Geometry**, **Features**, **Fields**, **Coordinate system**, and the **South-west corner** and **North-east corner** of the features' extent (in the layer's own coordinate system: latitude and longitude to 6 decimal places, projected coordinates to 2; unsaved changes count too). An imported layer also shows **Source**: the file it came from, written "file name: layer name" when the file has several layers |
| **Read only** | Only for the team lead in a team project; see "Read-only layers" below |
| **Delete** | Deletes the layer and all its features |

When a layer is too big for the phone's memory (mostly imported ones, with tens or hundreds of thousands of features, or lines and areas with very many vertices), its row says **Too big, not shown. Set a filter to see part of it** in red. The map doesn't draw it, and its attribute table says the same. Tap ⋮ → **Filter** and set a condition: once what it lets through is small enough, the map and the table show it, as only those features are read and the rest stay in the file. The project opens as usual and the other layers are not affected, and you can still use **Export**, **Rename** and **Delete** on this one. To see all of it, cut it into smaller pieces or simplify it on a computer first, then import that.

### Deleting a layer

1. Tap **Delete** in the ⋮ menu.
2. Confirm **Delete “layer name”?**. The message says the layer and its features will both be deleted, and **this can't be undone**.

Renaming and deleting are written to the file at once and can't be undone, so you are asked first.

### Copying a layer

1. Tap **Copy layer** in the ⋮ menu.
2. The name is "layer name copy" to start with; you can change it. If that name is taken, a number is added, such as "Field points copy 2".
3. Tap **Copy**.

The copy goes where a new layer would go (see "The order of layers" above). Its fields (with their value ranges and dropdown lists), shape type, coordinate system and style are the same as the original's, and the features and their values are copied too. After that the two layers are separate.

- Only saved features are copied. If the layer has unsaved changes, you are asked to save or discard them first.
- Attachments such as photos and files are not copied; they stay on the original layer's features.
- Like a new layer, the copy is written into the project straight away and can't be undone; if you don't want it, delete it.
- In a team project, the copy is handed to the team at the next sync, like a new layer.

## Groups

When there are many layers you can group them, for example putting "springs", "wells" and "water samples" in a "hydrology" group.

1. Tap **Move to group** in the layer's ⋮ menu.
2. Pick an existing group, or tap **New group** and fill in **Group name**, or tap **Out of the group**. Two groups can't have the same name (capital letters don't count as different). When the name is taken it says **There is a group with this name** and can't be saved.

A group's ⋮ has **Move up**, **Move down**, **Rename** and **Ungroup**. A group's eye shows or hides all its layers at once; tap the group to fold or unfold it.

Groups are kept only on this phone and are not synced to teammates.

### Layer groups

As chapter 5 says: when you add a line to a layer that only holds points, a "layer name lines" layer is made by itself and forms a layer group with the original layer. A layer group looks just like a group and is shown in the original layer's place.

## Making a new layer

1. Tap **New layer** at the bottom of the Layers page.
2. Fill in **Layer name**, pick **Point**, **Line** or **Area**, and pick a **Coordinate system**.
3. Tap **Create**.

New point, line and area layers come with two fields, a name and a description.

### Picking a coordinate system

A new layer's coordinate system is CGCS2000 latitude and longitude (code EPSG:4490) to start with. That is usually what to use. If your organisation wants a Gauss-Krüger projection, change it here. Tap **Coordinate system** to open the page for picking one:

1. With nothing typed, **Recent** is at the top and **Common** below it. **Common** has: CGCS2000 latitude and longitude; the CGCS2000 Gauss-Krüger 3° and 6° zones for where the map is now (one with the zone number in front of the coordinates and one without); WGS 84 latitude and longitude and the UTM zone here; Web Mercator; Xi'an 1980; Beijing 1954.
2. To find another, type in **Search name or code**. You can type a code (such as `4547`), or Chinese, such as 「国家2000 3度带 38带」, 「中央经线114」, 「西安80」, 「北京54」, 「新北京54」, 「高斯」, 「通用横轴墨卡托」 or 「兰伯特」. When nothing matches it says **Nothing found**.
3. **Geographic** and **Projected** below narrow the kind; at least one of the two stays on. **Here** lists only the ones that can be used where the map is now.
4. Each row has the name on top and the code and where it applies underneath. Tap a row to pick it and go back to the new layer.

**Gauss-Krüger with a central meridian of your own**: with nothing typed, the top row is **Gauss-Krüger with your own central meridian**. Tap it and fill in **Central meridian (°)** (as `114.5` or as `114°30′`). The false easting, false northing and scale factor usually stay as they are. Tap **OK**. This only works on CGCS2000; local coordinate systems on Xi'an 80 or Beijing 54 also need conversion parameters, which can't be filled in here.

**A local coordinate system**: when your organisation gives parameters rather than a code, paste the whole PROJ definition (starting with `+proj=`) or WKT into the search box. If GeoCrew can read it, a row marked **Custom** shows at the top; tap it. If it can't, no row shows. Custom coordinate systems don't go into **Recent**, so you have to paste it again next time; it's best to keep the definition in a note on your phone.

Some things to know:

- The names and areas in the list are in English, as written in the coordinate system database (PROJ); CGCS2000 latitude and longitude, for example, is "China Geodetic Coordinate System 2000". Go by the code underneath, such as `EPSG:4490`. On a phone in Chinese, those of China's datums show under Chinese names, with the English one beside the code; both can be searched.
- With the wrong zone, points land hundreds of kilometres away and still look fine. If you're not sure, ask which zone to use first, or use the default CGCS2000 latitude and longitude.
- Once the layer is made, its **Coordinate system** shows in the layer's ⋮ → **Layer info**. **A layer's coordinate system can't be changed after it is made** (GeoCrew has no place to change it, and the protocol doesn't allow it for team layers). If you picked the wrong one, make a new layer with the right one and move the features over one by one as described in "Moving features to another layer" below; their positions are converted.

## Filter

To see only one kind of feature, such as points where the lithology is limestone, or holes deeper than 10 m, give the layer a filter. With a filter set, **the map, the attribute table and exports** only have the features that match. The layer's other features are still there; nothing is deleted. In a team project, sync still sends all features; the filter only changes what this phone shows.

1. Layer ⋮ → **Filter**.
2. Pick a field, then how to compare: **is**, **is not**, **contains**, **more than**, **less than** or **is empty**, and fill in the **Value**. **is empty** needs no value.
3. To use several conditions together, tap **Add a condition**, then pick **Meet all** or **Meet any one**.
4. Tap **Filter**.

Once set, the count in the layer's row reads "12 / 340 points" (12 of the 340 match), with something like **Filter: Lithology is limestone** after it. The project card on the home screen only gives the total. To take it off, tap ⋮ → **Clear filter**.

To save what the filter shows as a layer of its own, tap ⋮ → **Save filtered as layer**, give it a name (left empty, it is the layer's name and "_Extract features") and tap **Run**. The new layer has the same fields, coordinate system and style, and the photos go along; the first layer stays as it is, and from then on each is edited by itself. It also works while the layer has unsaved edits: what was last saved goes, and it says so. With no filter set, use **Analysis** → **Shapes** → **Extract features** and fill in the condition there; for just a few features, pick them in the attribute table (chapter 7). In a team's online project where you may keep only your own features, teammates' do not go along, and it says how many. The other tools under **Analysis** do the same: a new layer is made only from the features you may keep, and can't be made when they are all teammates'. Tools that only show numbers (field statistics, counting by a field's values) still count everything.

- **is not** also keeps features where the field is empty: "is not limestone" includes features with no lithology filled in.
- **contains** doesn't care about capital letters.
- Number fields are compared as numbers. Numbers written in a text field are compared as numbers too; an empty value is neither more nor less.
- Unsaved changes go through the same filter: a feature whose value you changed shows or hides by its new value at once.
- If you know SQL, tap **Write it as SQL** and write one SQLite condition, such as `"深度" > 10 AND "岩性" <> '灰岩'`. Only one condition, with no semicolons. If it's wrong or uses a field the layer doesn't have, you are told and it isn't saved. Written this way, a text field is compared as text; to compare it as a number, write `CAST("样号" AS REAL) > 5`. A condition not made with the choices above can only be changed as text when you open it again.
- For more than a field, a comparison and a value, tap **Functions**: the functions you can use, in groups (**Shape**, **Text**, **Numbers**, **Dates**), each with what it does and an example. Tap one to put it in at the cursor; tap a field under **Fields** to put that in. For example:
  - `line_length() > 100`: lines longer than 100 m; `area() > 1000000`: areas over 1 km². Lengths and areas are worked out on the ellipsoid, whatever the layer's coordinate system.
  - `in_area('Work area') = 1`: what lies in the areas of the layer "Work area"; `distance_to_layer('Faults') < 200`: what is less than 200 m from a fault. When that layer changes, so does what the filter shows; when it is renamed, the condition follows. Given the layer itself, it measures to the nearest other feature: `distance_to_layer('Field points') < 5` finds points so close that one may have been recorded twice.
  - `to_number("grade") > 0.5`: compares a text field as numbers; "<0.05" does not count.
  - `days_between("date", today()) > 30`: recorded more than 30 days ago.
  - They work in a style's rules and in the condition of **Extract features** too. If something is written wrong, the window stays open and says what.
- When a field is renamed, the filter follows; when a field is deleted, a filter that uses it is cleared. The same goes for changes your teammates make.
- When a field in the filter can't be found, the filter can't be used. Then everything shows, and the attribute table says **The filter cannot be used** at the top. Just set a new one.
- You can add and change points while a filter is on. One that doesn't match isn't shown on the map, and a line at the bottom of the screen says so; it has been added, it isn't lost. Point numbers go on from all the layer's features.
- **The tools under Analysis work only on what the filter shows** (saved features); under the layer picked in the form it says **Only the 12 features its filter shows**. For a tool that takes two layers, both layers' filters count. While a filter can't be used the tool won't run: put it right or clear it first.

## Style

Tap **Style** in the layer's ⋮ menu to open **Style of layer name**.

<!-- Screenshot: the style page, with Single, By value, Ranges and Rules and a preview -->

At the top, pick how to colour it:

- **Single**: one colour for the whole layer.
- **By value**: open the list under **Field** and pick a field, and each value it has gets a colour, for example by lithology. Tap any class to change its colour. Other values go into **Other**. At most 100 classes are listed: with more values than that, the ones most features have come first, and a line says how many go into **Other**. The small sliders icon on the right of each class opens its size and look: a class can have its own point size and shape, line width and line, and outline colour. What you leave alone is as the layer has it, and changes with it; **As the layer** gives all of it up. A class sized before with "×1.5" and the like stays that size.
- **Ranges**: pick a number field under **Field**, then the number of **Classes**, how to split them (**Equal**, **Quantile** or **Natural**: Natural keeps the numbers in each class as close together as it can, and the classes well apart) and a **Colour ramp**, to colour by the size of the number, for example by grade. Each class's colour can be changed too.
  - When you need to set the breaks yourself (such as the grade limits in a standard), pick **Manual**: fill in each break from smallest to largest, each pair of neighbouring numbers making one class, and use **One more range** and **One fewer** to add or remove. Values below the first break or above the last count as **Other**. Tap **Change the bounds** later to change them again. Manual breaks don't follow **Classes**, and switching to another field goes back to **Equal**.
  - Under the colour ramp are a few ready ones: **Blue to red**, **Green, yellow, red**, **White to black** and **Light to dark** (using the layer's own colour). You can also tap the dots at either end of the ramp to pick the colours yourself. Changing the ramp keeps any breaks you filled in and only changes the colours.
- **Rules**: write conditions yourself, one colour for each rule, such as red for "depth over 10 and lithology is limestone".
  - Tap **Add a rule**, pick a field and how to compare it, and fill in the value; conditions are filled in as for the layer's filter, and can be written as SQL too. **Name** may be left empty; filled in, the legend shows it.
  - Rules are looked at from the top down: a feature takes the colour of the first one it meets, and one that meets none counts as **Other**. The arrow on the right moves a rule up, and the cross removes it.
  - Tap the dot on the left to change the colour, and the rule's words to change its condition. The small sliders icon on the right is for the rule's size and look, as in **By value**.
  - A rule that says **Can't be used: a field in it is gone or was renamed.** does nothing: tap it to change the condition, or remove it.

Further down:

- Point layers have **Shape of points**: **Circle** (to start with), **Square**, **Triangle**, **Diamond** or **Cross**. The map, the legend in the layer list and the preview at the top all draw it. Classes, ranges and rules with no shape of their own take this one.
- **Point size**, **Line width**, **Fill** (how see-through an area's fill is).
- Lines and areas have a **Line**: **Solid**, **Dashed**, **Dotted** or **Dash-dot**, for areas along the edge. A wider line has longer strokes and gaps. Broken lines are drawn over solid ones.
- Areas have a **Pattern**: those of 36 rocks and soils, limestone, sandstone, granite, clay and on, drawn over the colour in the colour of the edge. Once areas are drawn by value of a field of rocks, **Give each class the pattern of the rock it names** does it for all at once; a class whose name is not known stays as it is, and its small sliders icon lets you pick one.
- Lines have **Marks along the line**: teeth for a reverse fault, ticks for a normal one, arrows for left and right slip, dots for an unconformity. Teeth, ticks and dots stand on the right of the way the line was drawn; if that is the wrong side, tap **On its left**. For a fault you only suppose, choose **Dashed** as well.
- Patterns and marks are the same on the map, in the legend and in a PDF map; sections and columns use the same patterns.
- Points and areas have an **Outline colour**: **Usual** (white round a point, an area's own colour round an area), **None**, or **Pick one**.
- **Labels** come from **One field**, where you open the list and pick which field to write on the map, or **None** (the name field is labelled to start with), or from **An expression** you write, such as `"Name" || ' ' || "Rock"` for "D001 Limestone". `||` joins the pieces; when one of them is empty the feature has no label, unless you write `ifnull("Rock", '')`. When a field is renamed the expression follows; when it is deleted, a field labels the layer again.
- **Colour round the letters** is the rim of the labels, which can also be none. **Moved right by** and **Moved down by** shift them a little; a line's label moves along its line.
- Once a field is picked for labels, you can choose the text size underneath (small, medium or large; medium to start with) and colour (white, black, yellow, red or blue; white to start with). Dark text gets a white outline and light text a black one, so both can be read on the basemap.
- The next row picks when labels show: **Always** (to start with), **When zoomed in** (when the screen is about a dozen kilometres across, the size of a township) or **When zoomed in far** (when the screen is about two kilometres across, the size of a village). With many points, pick one of the last two, so the screen isn't full of text when you zoom out to see everything.
- **When the layer shows**, at the bottom, is for the whole layer, with the same three choices. For a layer crowded with points or lines, pick one of the last two: it isn't drawn while you look at everything from far out, which keeps the map clear and quick, and comes up once you zoom in. The **Layers** page says **shows when zoomed in** for such a layer.
- **Attitude symbols**: this switch only shows in a point layer with dip direction and dip fields, and is off to start with. Turned on, each point on the map gets an attitude symbol: a short line along the strike, a small tick in the middle pointing down the dip, and the dip written beside it. Points with a symbol no longer get a dot. A point with a dip of 0 (a level bed, even with no dip direction) gets an even cross, with no number and no dot. A point with no dip filled in, or with a dip other than 0 but no dip direction, has no symbol and still gets a dot. The symbol uses the point's colour; with north up the number reads upright, and the symbol turns with the map.
- **Default**: goes back to the default style.

Tap **Save** when you're done. The map, the list of layers and the list of layers when placing points all use this colour.

When a layer's row is unfolded, its legend shows what value, range or rule each colour stands for.

### Using a style on other layers

A layer's ⋮ → **Copy or save style**, then pick what to do at the top:

- **Copy to other layers**: tick the layers to change and tap **Copy**. The styles they had are replaced; this can't be undone.
- **Save to a file**: makes a small file in the export folder (the layer's name and "style", `.json`), and **Share** sends it to someone. It holds the style only, no features. When the team doesn't let its data leave the app, it can't be saved.
- **Take from a file**: lists the styles saved in the export folder; pick one and tap **Use it**. For one someone sent you, tap **Choose another file on this phone**. It works in another project and on another phone.

When a layer lacks a field the style needs, it gets what it can take, and what it can't is written out: without the field that classes or ranges go by, all of it is one colour; rules it can't use are left out; without the field for labels, the name field is used if there is one. It also says when the field is there but none of its values is one the style has a colour for.

### Picking a colour

Tapping a colour opens the colour picker:

- The large panel picks saturation and brightness, the bar under it picks the hue, and the bar beside it picks how see-through it is.
- The **Red**, **Green** and **Blue** bars each show, while you drag, the colour you'd get there.
- The **Hex** box takes a colour directly, without a `#` in front (one typed is taken out). Six digits are red, green and blue, such as `FF0000` for red, and change only the colour, not how see-through it is. To include that, type eight digits with it in the **last** two, such as `FF000080` for half see-through red.
- Below are preset colours. Only one row shows to start with; tap the button at its end to see them all (**More colours**), and **Fewer colours** to fold them again.
- Nothing changes until you tap **OK**.

## Fields

Tap **Fields** in the layer's ⋮ menu to open the layer's fields. Each field has a row with its name and type, and its value range or dropdown list after it if it has one.

### Adding a field

1. Tap **Add field**.
2. Fill in **Field name** and pick a **Type**: **Text**, **Number**, **Whole number**, **Date**, **Date and time**, **Yes / no**, **Attitude** or **Lineation**.
3. For a number or whole number you can fill in the smallest and largest value under **Value range (optional)**, and for text the choices, one on each line, under **Dropdown list (optional)**. Both can be changed later in the field's menu, see below.
4. Tap **Add field**.

**Attitude** adds two whole-number fields at once, **Dip direction** and **Dip**, and the form can then measure attitude with the compass; see chapter 4. **Lineation** adds two whole-number fields at once, **Trend** and **Plunge**, and the form can then measure lineations with the phone; see chapter 4 too. With these two, there's no field name to fill in.

A field name can't be one the layer already has (**The layer already has this field**). Some details:

- Capital letters don't count as different: with "Lith" already there, "lith" is taken too.
- "fid" and "geom" are names the file uses itself and can't be field names; these also say **The layer already has this field**.
- A field name can be at most 64 characters; with no name, or one too long, **Add field** is greyed out.
- A layer can have only one set of attitude fields: once it has a dip direction or dip field (in Chinese or English, or a name like `dipdir` imported from other software), **Add field** is greyed out for **Attitude**.
- The same goes for lineation, one set per layer: once it has a trend or plunge field (in Chinese or English), **Add field** is greyed out for **Lineation**.

### Saving changes first

Adding, renaming and deleting fields change the file at once and **can't be undone**. So if there are unsaved changes, GeoCrew first asks you to **Save changes first**: tap **Save and add**, **Save and rename** or **Save and delete** to save and then change the field.

### Renaming a field

1. Tap the menu on the right of the field, then **Rename**.
2. Fill in the new name and tap **Save**.

After a rename, the field's values stay the same, and styles, labels and the filter that use it follow the new name.

In a filter you wrote as SQL, a field name without double quotes can't be told for sure, so it isn't changed, and you see **The filter of “layer name” may use the renamed field. Check it**. Put the new name in under the layer's ⋮ → **Filter**.

### Deleting a field

1. Tap the menu on the right of the field, then **Delete**.
2. Confirm **Delete field “field name”?**. This field's value in every feature is deleted, and this can't be undone.

A deleted field is no longer used for colouring by value, ranges or labels; a style that used it goes back to a single colour, and the rules of a style that use it are removed; the question says how many. If the layer's filter uses the field, the question says so, and the filter is cleared with it: every feature shows.

### Value range

Only number fields can have one.

1. Tap the menu on the right of the field, then **Value range**.
2. Fill in **Minimum** and **Maximum**. You can fill in just one end. If the maximum is smaller than the minimum, it says **Below the minimum**.
3. Tap **Save**.

Once set, a number outside the range typed in the form or the attribute table is pointed out at once and can't be saved. The AI assistant and other ways in can't write values outside the range either.

The value range uses the GeoPackage standard's field domains, which QGIS can read too. (To be checked: whether QGIS warns when editing a project with value ranges.)

### Dropdown list

Only text fields can have one.

1. Tap the menu on the right of the field, then **Dropdown list**.
2. In **Choices, one per line**, write one choice per line, for example one lithology per line.
3. Tap **Save**. The field's row then shows how many choices it has.

Once set, the form and the attribute table pick from the list. Values filled in earlier that aren't in the list still show, marked **Not in the list**.

### Default and checks

Let the form fill things in for you, and watch for what is missing or wrong.

1. Tap the menu on the right of the field, then **Default and checks**.
2. Under **Fill in for a new feature**, choose one:
   - **The time now**: for date, date and time, and text fields.
   - **My nickname**: the one you joined the team with. A project without a team fills in nothing yet.
   - **Same as the last one**: whatever the feature you added before has. Good for a route number or a crew that stays the same all day. In a team it looks at the ones you added, not your teammates'.
   - **A fixed value**: the same every time.
   - **Work it out**: an expression, written as for filters and calculating a field, with the same **Functions**. For example `round(longitude(), 3)`. It can also use what was just filled in for other fields.
3. Under **Check**, turn on what you want:
   - **Must be filled in**: the field has a * after its name in the form.
   - **No repeats**: compared with every other feature of the layer, capital letters or not. Turn it on for the name, and two D012s show at once.
   - **A condition of my own**: what a value must meet, for example `"Dip" <= 90`, and what to say when it doesn't. An empty field doesn't break it.
4. Tap **Save**. The field's row says what is set.

What is filled in can be changed or cleared like anything you type. When a value isn't right, there are red words under the field, and saving lists them once more: **Go back**, or **Save anyway**. There is always an exception in the field, so nothing stops you. A value range or a dropdown list is different: a wrong value there can't be saved.

- This is only for features added in the form. Imported ones, ones made by tools and ones from teammates are neither filled in nor checked.
- On a team's layer, one person sets it and everyone has it.
- If a field used in a condition is deleted, the condition is ignored and the field's row says **its expression uses a field that is gone**.

### Calculating a field

Values that can be worked out need no typing one by one: the area of each area, the length of each line, one field divided by another, numbers written another way.

1. Tap **Calculate field** in the layer's ⋮, or at the top right of the attribute table. For a few features only, press and hold them in the table to pick them, then tap **Calculate field** in the ⋮ there.
2. Choose the **Field to put the result in**. If none will do, tap **New field**: it goes into the project at once and can't be undone, and with unsaved changes you are asked to save first.
3. If the layer has a filter, choose **All** or **Those the filter shows**.
4. Write the **Expression**, as in a filter: **Functions** lists the functions, and a tap on a field's name puts it in. For example:
   - `round(area() / 1000000, 3)`: the area in square kilometres, to three decimals;
   - `"Pebbles" * 100.0 / "Total"`: a percentage. Write `100.0`, not `100`: dividing two whole numbers loses the decimals;
   - `'D' || "Name"`: the name with a D before it.
5. Tap **See the result first**. The first 5 features are shown as *old value → result*, then how many there are, how many will change, and how many will not and why (they have that value already, or there is no result).
6. If it looks right, tap **Change these N**. To change the expression, tap **Back to the form**, then look again.

- A feature that already has the value it comes to is not written again and is no edit, so it can't replace a change a teammate has yet to upload.
- Features with no result keep the value they have, unless you turn on **Empty those with no result**.
- The result is not saved yet, as with values typed in a form: go back to the map and tap **Save**. **Undo** takes all of it back in one step.
- Nothing is bent to fit: decimals don't go into a whole-number field (put `round( )` around them), nor values outside the field's range or not in its drop-down list. You are told how many.
- It is worked out once, when you tap. If shapes or other fields change later, calculate again.
- In a team project where you may change only your own features, teammates' are left as they are and counted; on a layer that is read-only for you it can't be done.

## Moving features to another layer

A point, line or area added to the wrong layer can be moved over, like cutting and pasting.

1. Open the feature's form and tap **Move to another layer** at the bottom. For a point you've just added, you can also tap **Change layer** on the message bar.
2. **Move to which layer** comes up. It only lists layers of the same kind (points only to point layers, lines to lines, areas to areas), and not hidden layers.
3. Tap a layer. You can also tap **New layer** to make one and move it in.
4. If the layer you pick lacks some fields, it first says **Some values will be lost**, listing the fields that layer doesn't have. Tap **Move anyway** to move it without those values, or **Cancel** not to move it.

Some things to know:

- Fields are matched by name. When a field of the same name has a different type, or the value is outside the other field's value range, that value counts as lost too and is listed in the message.
- Photos and files move with it.
- When the two layers have different coordinate systems, the position is converted. If it can't be, it says **These layers use different coordinate systems, so it can't be moved yet** and doesn't move it.
- A move is one change and can be undone; as usual, go back to the map and tap **Save**.
- If it's already in that layer, it says **It's already in this layer**.
- From a layer whose file doesn't allow deleting features (some formats are read only), features can't be moved; it says **This layer can be viewed but not changed**. A layer the team set to read only isn't stopped on the phone; after the move, the server refuses it at sync; see "Read-only layers" below.

## Raster layers

Each raster can be shown or hidden and has an opacity. Its ⋮ has:

- **Zoom to layer**;
- **Grey**, **Hillshade** and **Relief**: three ways to show height data;
- **Move up**, **Move down**, **Move to group**: as for a layer; it can go above vector layers;
- **Make it faster zoomed out**: only for a very big raster without smaller copies; such a raster says **slow zoomed out** under its name;
- **Remove**: removes it from the project; the file is not deleted.

When the file is moved or deleted, the raster says **File not found**.

**Make it faster zoomed out** makes smaller copies of the raster (a pyramid) and keeps them in a new file beside it, named after the raster with `.ovr` added:

- It first tells you how much space that may take, and starts only when you tap **Make**;
- The raster itself is not changed. A very big one takes several minutes, and you can cancel;
- When you move or copy the raster, take the `.ovr` along and it stays fast. QGIS and ArcGIS know it too;
- If you no longer want it, delete the `.ovr` in the file manager.

### How height data is shown

**Grey**, **Hillshade** and **Relief** only show for single-band rasters without a palette, such as a DEM. Colour imagery and scanned maps don't have them.

1. In the **Rasters** section, tap the ⋮ on the right of the raster.
2. Pick one; the one in use has a tick in front:
   - **Grey**: low ground black, high ground white. This is how it starts.
   - **Hillshade**: the terrain as if lit from several directions, so every slope can be seen and no side is all black.
   - **Relief**: colours from the lowest to the highest height in this image, green low down, then yellow, brown and dark red, and white at the top; places with no data are clear.
3. The map changes at once.

With **Hillshade** picked, tap the raster's row to unfold it: under the opacity is **Light from**. **All sides** to start with; or pick one of eight directions such as north-west, north or north-east to light it only from there. When looking for linear structures, try a few directions: ridges, faults and joints at right angles to the light stand out most.

With **Relief** picked, unfold the row: under the opacity is **Colours, low to high**. **Terrain** to start with (green, yellow, brown, white); **Blue to red** goes from dark blue low down through pale yellow to dark red high up, good for ground with little relief; **Earth** is one colour, pale low down and dark high up.

Below that is **Bands at heights**: **None: the colours run smoothly** to start with. Tap **Set** on the right and fill in the heights to split at, such as "500, 1000, 1500" (in metres, separated by commas or spaces, in any order, at most 12). After saving, the map is coloured by band: one colour below 500 m, one from 500 to 1000 m, and so on, and one above 1500 m; the bands' colours are taken evenly along the ramp picked above, from low to high. This way the colours go by fixed heights, and two neighbouring DEMs with the same bands match up. To go back to smooth colours, open **Set**, clear the numbers and save.

At the bottom, **Shade the slopes too** lays a hillshade over the colours when turned on: the colours stay, slopes facing the light are brighter and those facing away darker, so the relief shows at a glance. **Light from** then shows above it too, and its direction can be picked as for **Hillshade**. Tap it again to turn it off.

Some things to know:

- Showing or hiding, opacity and how it's shown are saved into the project at once. There's no need to tap **Save**, and they can't be undone; to change back, pick again.
- Without bands, **Relief** colours by this image's own lowest and highest heights, not by fixed heights. Two neighbouring DEMs are each coloured on their own, so the colours don't match; use **Bands at heights** to make them match.
- When GeoCrew can't work out the hillshade or relief, it shows the raster in **Grey**.
- 16-bit and floating-point single-band data is stretched to grey levels from 0 to 255 for **Grey**.

For adding rasters, see chapter 8.

## Basemaps

The basemaps this project uses are in the list too; those higher up are drawn on top. A project where nothing was changed has two rows, **Tianditu labels** and **Tianditu imagery**. Each can be shown or hidden and has its own opacity. Tap ⋮ for:

- **Move up** and **Move down**: change the order; it can go above rasters and layers too, to have transparent place names over your imagery for example.
- **Remove**: take it off this project. The basemap itself stays on the phone; add it again from **Menu** → **Map** → **Basemap**.

One marked **(not on this phone)** was added on another phone, or was deleted from this phone's list of basemaps, and does not show. To add one more, see "Several basemaps at once" in chapter 3.

## Read-only layers

Only in team projects, and only the team lead can set this.

1. Tap **Read only** in a shared layer's ⋮ menu.
2. Turn on **Members can look but not change it** and tap **Save**.

Once set, members can only look at this layer; they can't add, change or delete features.

For now the phone doesn't stop them: members can still add points and change values on this layer, and saving works, but at sync the server refuses it. It shows under **Changes the server refused** on the team page (chapter 9), and the data stays on that member's phone. So after making a layer read only, it's best to tell the team, so nobody records in it for nothing.

Separately, the team lead can make a whole member read only; see chapter 9.

## Layers the team deleted

In a team project, when a teammate deletes a shared layer, your sync hides that layer on your phone; the data stays in the file.

At the bottom of the Layers page it then says **Layers the team deleted** with how many there are:

1. Tap it to list the deleted layers.
2. To have one back, tap **Bring back**. Once it's restored on the server, syncing goes on and the layer and its features come back.

Restoring needs permission to manage layers, usually the team lead's.

## Changing layers and fields in a team project

Layers and fields shared with the team have one structure everyone uses, so some changes need a connection:

- **Can be done offline**: making a layer, adding a field, renaming a layer, changing a style, changing the order. They go to the server at the next sync. Ones not yet sent say **Not on the server yet**.
- **Need a connection**: renaming a field, deleting a field, changing a dropdown list, deleting a shared layer. Offline, it says **This layer or field is shared with the team. Change it while online**.
- **Synced to teammates**: layer names, styles and order. If you change the order, teammates' order changes after they sync. If two people changed the same layer while both offline, the later edit wins and the other goes into a conflict; see chapter 9. Groups are only on your own phone and aren't synced.
- **Only on your own phone**: value ranges. They can be set on team layers too, but aren't sent to the server; teammates' phones don't have the range, they can still fill in numbers outside it, and the server accepts them. For a range the whole team must keep to, agree on it with them first.

Messages you may see:

- **A teammate just changed this layer. It's updated now, so try again**: a teammate was changing it at the same time as you. GeoCrew has already fetched the newest structure; just do it again.
- **A teammate already uses this field name in this layer**: pick another name.
- **A teammate has a field "x" in this layer, so yours is now "x 2"**: you and a teammate each added a field of the same name but a different type while offline, and at sync yours was renamed. Fields of the same type are merged into one.
- **The filter of “layer name” used a field that was deleted, so the filter was cleared**: a teammate deleted the field your filter used. The layer now shows everything; set a new filter if you need one.

## Common situations

**I can't tap Create or Save when making or renaming a layer.**
Check the name: it can't be empty and can be at most 64 characters; when renaming, it can't be the same as before either. Spaces at the start and end are taken out by themselves.

**It says The project already has a layer with this name, but there isn't one.**
Layer names ignore capital letters: `Road` and `road` count as the same name. Pick another name.

**It says Names can't start with gpkg_, rtree_, sqlite_ or geocrew_.**
Those starts are used by GeoPackage files and by GeoCrew itself for their own tables, so a layer can't have them. Start the name differently.

**Adding a field says The layer already has this field, but it isn't in the list.**
Field names ignore capital letters too. Also, `fid` and `geom` are used by the file itself (the feature number and the shape) and can't be field names.

**I deleted the wrong layer or field.**
Neither can be undone. Use the daily backups in **Project settings** to go back to the day before you deleted it (a team project can only **Save as a new project**); see chapter 2. So check the name in the confirmation before you delete.

**My teammates can't see the groups I made.**
Groups are kept only on your phone and aren't synced. Teammates have to make their own.

**A layer with many points makes the map slow to open.**
Labels are drawn one by one. With tens of thousands of points, each with a name, the map takes a long time to draw at first and uses a lot of memory. In the layer's **Style**, set **Label** to **None** and the map gets fast; to see a point's name, open its form.

## Why it works this way

- Layer and field names ignore capital letters: GeoPackage files and much GIS software ignore them, so two names that differ only in capitals clash once copied to a computer.
- Saving your other changes and asking again before changing fields or deleting layers: these are written to the file at once and can't be undone, and changing a field makes GeoCrew reopen the project file, so unsaved changes are saved first.
