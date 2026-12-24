# 14. Figures and results

(All of this chapter is experimental and has not been checked on a phone yet.)

Under **Menu** → **Analysis** on the map, below **Convert coordinates**, are three figures drawn straight from a layer's values: **Stereonet**, **Rose diagram** and **Statistics figures**.

## What all three share

1. Tap the figure's name to open its page. Pick the **Layer** first; with only one layer in the project it is picked already.
2. A layer with fields that are plainly known (Dip direction, Dip, Trend, Plunge) is drawn at once; otherwise pick the fields yourself further down.
3. Under the figure stand the numbers it comes to, then the choices of how it is drawn. The figure follows every change at once; the layer's data does not change. With the phone on its side the figure is on the left and the rest on the right.

- **Which features**: with a filter on the layer, only those it shows, and the filter is written under the layer's name. Changes not saved yet count too.
- **Only a few**: press and hold a row in the attribute table, pick more, then ⋮ → **Draw a stereonet**, **Draw a rose diagram** or **Draw statistics**. The page says "Only the 5 picked"; tap **The whole layer** for all of them.
- **Values missing or wrong** are left out, and the page says how many and why.
- **Saving**: tap **Save this figure** at the top right and choose a picture (PNG), a PDF or an SVG. It is saved on white, with the layer's name and the numbers under the figure, in the exports folder of the GeoCrew folder, and can be shared at once. An SVG can be worked on in a drawing program: text stays text and lines stay lines. A team project whose data may not leave the app (chapter 9) cannot save figures.
- **Coming back**: after **Show on map** has taken you to the map, open the same figure again and what you had chosen is still there.

## Stereonet

Shows where attitudes gather, on the lower half of a sphere. Planes and lines (striae, hinges and others with a trend and a plunge) can share one figure.

- **Tap a point** and its name and attitude come up below; **Show on map** goes to it. Points on top of each other are listed together.
- **Draw** (any of these):
  - **Poles of planes**: each plane as a point, the line at right angles to it. Best for many planes.
  - **Planes as curves**: each plane as an arc.
  - **Means**: the mean plane as a thick arc and a star; the mean of lines is a star too. The values are written below with the precision k (larger is tighter) and the 95% cone.
  - **Fold axes**: the line the planes bend about, a dot in a ring. With only one limb measured there is none, and the page says so.
  - **Net lines**: the net, every 10 degrees.
- **Lines of equal density**: **Counted in 1% circles** gives the percentage of points within 1% of the area about each place; **Smoothed (Kamb)** draws smoother lines, counted in standard deviations above an even spread. Higher is tighter. They are drawn over all the points, whatever their colour.
- **Projection**: **Equal area** for density, **Equal angle** for measuring angles.
- **Colour by field**: by formation, say. Each value gets a colour and a shape, and its own mean and fold axis. With more than 8 values the 8 most common get colours and the rest become **Other**.
- **Fields to use**: pick other fields. When the data holds strikes, not dip directions, switch on **This field holds the strike**: the dip is taken to the right of the strike, strike + 90°. It switches itself on for a field with "strike" in its name.

## Rose diagram

Shows which way directions gather. The longer a petal, the more lie that way; the red line is the mean.

- **Directions of**:
  - **Strikes of planes**, **Dip directions**: from a field of dip directions or of strikes. For strikes **This field holds the strike** has to be on, which it is by itself for a field with "strike" in its name; the figure says which field it is from. Level planes have no strike and are left out.
  - **A field of directions**: any field of bearings from 0 to 360, such as joint strikes or flow.
  - **Lines as drawn**: each piece of each line of a line layer, such as faults or channels.
- **One end or two**: **Two** for strikes and joints, whose ends are alike, which makes the figure the same both ways; **One** for flow or slip.
- **Petals by**: for lines, their **Length** or the **Number of pieces**. A line tapped in with more points has more pieces, so length is usually right.
- **Degrees to a petal**: 5°, 10° or 15°.
- **Gathered**: 0 is every way alike, 1 all the same way. When it says "No direction stands out", the red line means little.
- Tap a petal to see its share; **Mark these 12 on the map** rings them on the map.

## Statistics figures

Shows how the numbers in a field spread and which stand out: arsenic in soil, the flow of springs, the width of joints.

- **Draw**:
  - **Histogram**: how many in each step; **Width of the bars** changes the step. Tap a bar to mark what is in it on the map.
  - **Cumulative probability**: the percentage at or below each number. Points on a straight line mean a normal distribution; a bend often means two sets of data mixed.
  - **Box plot**: the box is the middle half, the line in it the median, the black diamond the mean, and points beyond the whiskers lie far off. **A box for each value of** gives one for each rock type, say.
  - **Scatter plot**: one field across and one up, with their correlation below.
- **Mean + 2 SD**: the red dashed line. Those above it are red; **Mark the 3 above on the map** goes to the map and rings them.
- **Logarithms**: for values many times apart, as in geochemistry. The mean is then the geometric mean and the standard deviation is of the logarithms. Numbers of 0 or less have no logarithm and are left out.
- Text such as `<0.05` is no number and is left out; the page says how many.

## Field notebook

Puts the records together as a book, in Word or PDF: day by day and route by route, each record with its name, time, coordinates, description, attitude and other fields, and photos; each day begins with a small map.

1. On the map, **Menu** → **Data** → **Field notebook**. Save the layers' changes first; you are told if there are any not saved.
2. Tap the layers to write under **Layers**. There can be several: field points, samples and photo points together.
3. **Days**: all, today, or from one day to another.
4. Tap **Make** at the top right. With many photos it takes a while; **Cancel** stops it and leaves no half-written file.
5. Once written it can be shared straight away. The file is in the exports folder under the GeoCrew folder.

The other choices:

- **Field for the date**: a layer's only date field is used by itself; without one, the time of a point's first photo. With several date fields you pick one. Records with neither come last, under *Without a date*, when all days are written; with days picked they are left out, and you are told how many.
- **Field for the route**: the field that holds the route's number; each day is then split by route.
- **Fields to write**: tap one to leave it out. Empty fields are never written.
- **Photos**: large, middle, small or none. Below each stands when it was taken and which way it looks. One to a row takes some 200 to 400 KB each.
- **Coordinates**: decimal degrees, degrees with minutes and seconds, or metres in the CGCS2000 3-degree zone (N north, E east, with the central meridian). Points outside China stay in degrees.
- A photo that is not on this phone (a teammate's, not downloaded yet) or cannot be opened is said so in its place, and you are told how many. Download the photos on the sync page first.
- When a layer has a filter on, only what it shows is written: the page shows the filter, and says at the end how many were not written.
- A point very far from all others (typed as 0,0, say) is not on its day's small map; its name stands under it.
- A team project that may not give data out (see chapter 9) makes none.

## Samples: numbers, labels and the laboratory's form

1. **A sample layer**: when adding a point on the map, make a new layer, of points, and choose **Samples** below. It has a sample number, type, time, depth, tests and description; more fields can be added.
2. **Numbers by themselves**: the first is S001. Change it to your own (24TY-001, say) and the next goes on from the last: 24TY-002. When several of a team take samples, **each uses a prefix of their own** (LI-001, ZHANG-001): type the first number yourself, and the next ones go on from the last one given on your own phone, not from a teammate's. The time is filled in as now, and can be changed.
3. **Labels**: **Menu** → **Data** → **Sample labels and form**, choose **Labels** and 10, 24 or 40 to an A4 page, then **Make**. It is a PDF; print it at actual size, not scaled. With 24 each is 70 × 37 mm, as common label paper has them; on plain paper cut along the dashes. Say how many places of the first sheet are used already to go on from the next.
4. **Form for the laboratory**: on the same page, as Excel, Word or PDF. Who sends them and to whom may stay empty, to be written in by hand.
5. **Finding a sample by its label**: at the top of the same page tap **Scan a label to find its sample** and hold the label's QR code in the picture; the map then goes to that sample and opens its form. **Light on** helps in the dark, and two fingers zoom in on a small label. When the label is wet or torn, or the camera is not allowed, type the number below and tap **Find**. Of several with one number you tap one. The names of points in other layers are found so too.

- A label's QR code holds the sample's number only, so a laboratory's scanner reads it too. Numbers begin at S001 in every project: the label of another project finds the sample of that number in this one. The project's name is printed at the foot of the label.
- Samples without a number get no label; numbers used twice are printed, and listed for you.
- With a filter on the layer, only what it shows is made, and the page shows the filter. Save changes first.

## Measured section

Walk along a line, measure each stretch and note each bed; the app works out level distances, heights and true thicknesses, and draws a section and a column. **Menu** on the map → **Analysis** → **Measured section**.

1. **The layers**: the first time, tap **Make the layers for it**. You get two point layers, **Section legs** and **Section beds**. A project can have several sections: rows with the same **Section** number in both layers are one.
2. **Legs**: one for each stretch, from the start. Fill in the azimuth (the way you walk, from true north), the slope (up is plus, down is minus, level is 0) and the slope length (along the ground). The numbers go on by themselves: 0-1, 1-2. With a start height on the first leg the section shows true heights.
3. **Beds**: each says on which leg and how far along it it ends; it begins where the one before ends. Leave the distance empty when it ends with the leg. Then its rock, unit, dip direction and dip. A bed not measured goes by the nearest one that was; the table says which.
4. **Look**: **Section** shows the ground and each bed at its apparent dip, at one scale both ways; **Column** has the beds one on the other by true thickness; **Legs and beds** lists the numbers. Tap a bed in a figure for its rock and thickness; **Show on map** opens its form.

You can also add points to these two layers on the map; the numbers are filled in there too. What you add is an edit not saved, to be saved or undone on the map like any other.

- What is filled in wrong is listed under the figure; **Put right** opens the row. A wrong leg stops the whole section. Put right what is in red before using the numbers: a wrong bed is left out and its ground counted as the next bed's, which comes out too thick; with a leg missing (0-1 and 2-3, but no 1-2) all places and thicknesses after it are wrong. A file saved all the same says so too.
- **On the line from start to end** draws it along the way from the first stop to the last. When legs turn back it would lie on itself, and the app draws it **Along the legs**.
- A thickness with a minus: the bed is walked back through, past a fold's hinge most likely, or its attitude or the azimuth is wrong. It is taken off the sum. The column has each stretch of beds once: what is walked back through, or through once more, is not in it.
- Which bed is on top of the column goes by the dips. The app cannot tell when beds are overturned: change **On top of the column** yourself.
- **Save to a file** at the top: Excel holds the two tables; Word and PDF have tables, section and column together, the section on a page of its own on its side; one figure can be saved alone too. Save your changes on the map first.
- Filters on the layers do not matter: a section is made of all rows with its number.

A pattern goes by the words for the rock: "grey limestone with shale" is drawn as limestone. What is not known stays blank; nothing is guessed.

## Borehole columns

Draws a table of beds with their depths, of a borehole, a well, a trench or a logged profile, as a column. On the map, **Menu** → **Analysis** → **Borehole column**; or pick rows in the attribute table and tap ⋮ → **Draw the column**, which draws the hole of the first.

1. **The data**: a layer with a row for each bed: its hole, the depths it goes from and to, and its rock. Import a table you have as CSV or Excel (chapter 8); otherwise tap **New layer of borehole beds**, then **Add a bed** for one after the other. Where it begins and its number are filled in after the last one. **Add a hole** begins the next hole.
2. **Which hole**: pick it under **Hole**.
3. **Scale**: by itself, the largest at which the hole fits a page. Pick a larger one and the column goes over several pages; turn them with **Page before** and **Next page**.
4. **Save to a file** at the top: this hole alone (PDF, Word, PNG, SVG), or all holes in one PDF or Word file. One that takes several pages goes into PDF or Word only. Save your changes on the map first.

- Fields called From, To, Top, Bottom and the like are found by themselves; pick others under **Fields to use**. One of the two depths is enough: the beds then follow on one another.
- Beds that overlap, leave a gap or end above where they begin are listed under the figure; **Put right** opens the row. A gap stays blank: it is not filled with the beds around it.
- A long description is moved down and joined to its bed by a line. Tap a bed for its depths and thickness.
- Patterns go by the words for the rock or soil. One that is not known stays blank, and it says which.
- A filter on the layer makes no difference: all rows of the hole are drawn.

## Section across the map

Draw a line on the map and see what lies under it, as far as the map can say: the ground comes from the heights (DEM), the units and faults the line crosses are set on it, and attitudes nearby are drawn at their apparent dips. On the map: Menu → Analysis → Section across the map.

1. **What it needs**: a raster of heights, added on the layers page (chapter 8). Units, faults and attitudes are used where you have them; leave out the rest.
2. **The section line**: tap Draw a section line on the map, tap the start, the bends and the end, then Done. It goes into the layer Section lines, where it can be changed or deleted like any other. Back on the page it is picked already. Any other line will do too: a fault, a road, a river.
3. With edits not saved, the page has Save the edits: tap it and the section is drawn.
4. **The layers**: under Units pick a layer of areas, then the field of their names; where the rocks are in another field, pick it for the patterns. Under Attitudes pick a layer of points and the fields of the dip direction and dip; with strikes, turn on This field holds the strike. Faults with a dip direction and dip run down at their apparent dip; the others get a short stroke at the ground.
5. **Reading it**: A, the start, is on the left, A′ on the right. Tap a unit for its name and where it begins and ends; Show on map goes to its area.
6. Save to a file, at the top right: PDF, Word, PNG or SVG, at the scale picked under Scale when saved.

- **Only a narrow strip under the ground is drawn**. Nobody has seen what lies deeper, and the map does not say. The dashed lines between units run down as the nearest attitude on the section does: they are inferred. Without attitudes they are not drawn.
- **Draw heights larger**: for gentle ground. Slopes and dips then look steeper than they are; the attitudes written stay as measured, and a line under the section says so.
- **Which attitudes**: each is taken to the line along its strike, and used when that is no farther than a tenth of the line's length; pick 50 m to 5000 m instead if you like. How many were too far off or not filled in is said under the section.
- Where there are no heights nothing is drawn; where no unit is, it is left blank; where units lie over each other, the smaller is drawn. Each is said with its distances.
- With a filter on, only what it lets through is used.
- The section line must be whole: one in several parts will not do.

## Kriging

From numbers at points (grades, thicknesses, water levels), works out what lies between them, as a raster; and, if you like, an error map that says where it can be trusted and where it is a guess.

1. Map **Menu** → **Analysis** → **Kriging**. Pick a layer of points and a field with numbers. With a filter on the layer, only those it lets through are used. Edits not saved yet don't count: save first.
2. Look at the figure: across is how far apart two points are, up is how unlike their values are; a larger dot stands for more pairs, and the red line is the curve fitted through them (the variogram). Mostly the farther apart, the more unlike, until it levels off at the **range**.
3. Read what is under it: how many points were used, the curve's numbers, and the check, in which each point is left out in turn, worked out from the others, and compared with its own value. The nearer the correlation is to 1, the better.
4. If the curve fits badly, try another shape (spherical, exponential, Gaussian), or turn on **Set the numbers myself**. The **nugget** is the difference there is even close by (sampling, the laboratory), the **rise** what comes with distance, the **range** where it stops growing.
5. Leave **Pixel size** empty for one that suits. Tap **Make the raster**, then **Show on map**.

- This is ordinary kriging. Each place uses the 24 points nearest to it; right at a point it has that point's value. It covers the box round the points and a little more (a twentieth of its longer side).
- The error map has standard errors, in the field's own unit. In about two places of three the true value is within that much of what was worked out. Far from the points the error is large: don't draw conclusions there.
- The rasters are GeoTIFFs in the project's folder. Like any raster they can be coloured in bands and made see-through on the layers page, and used by tools such as profiles and raster values at points.
- It takes at least 8 points at different places. Several at one place are taken together by their mean. Ten thousand points can be done, in some seconds to tens of seconds, and you can stop it.
- A few very high values bend the curve: look at them in **Statistics figures** first. Whether to leave them out is up to you.
- In a team project, teammates' points that may not stay on the phone are not used, and you are told how many.

## Outcrops and attitudes from three points

Both are on the map under Menu → Analysis → Geology, and make a new layer; the points stay as they are.

**Outcrop from an attitude**: you measured a bed, a seam, a vein or a fault in one place and want to know where to look for it farther on.

1. Pick the **Layer**: points with a dip direction and a dip. For a single point, pick it in the attribute table and extract it into a layer first, or put a filter on.
2. Pick the **DEM** and **How far from the point to follow it**, 500 m to start with.
3. You get a layer of lines, each with its point's name and attitude. Walk to the line and look.

- It takes the plane to go on straight, and draws where it meets the ground. Beds bend and faults cut them: the farther from the point, the less it is worth. Take it as a hint.
- The plane goes through the point at the height the DEM has there, not a height written with the point. A coarse DEM gives a rough line.
- Points outside the DEM are left out, and it says how many.

**Attitude from three points**: you saw one bed in three places, or three boreholes met it, and want its dip direction and dip.

1. Pick the **Layer** with the three points, or more. For several beds at once, **Group by field** takes the field with the beds' names; each group needs three points.
2. **Where the points' heights come from**: the DEM for points on the ground; for a bed met in boreholes, or heights you surveyed, a field.
3. You get a layer of points, each in the middle of its own, with the dip direction, the dip and how many points it is from.

- The three must not lie nearly in a line: that holds no one plane, and it says so. The farther apart the better: with points close together, a metre or two of height changes the dip a lot.
- Of more than three it takes the plane nearest to all of them; **off_m** is how far the farthest lies from it. When that is large, the points are not on one plane, or one of them is wrong.

## Word lists

Rocks, ages and other words you keep typing, filled in with a tap.

- **Filling in a form**: a field called Rock, Lithology, Age or Period has a book icon at its right. Tap it, type a few letters to find a word, tap the word. After words you typed yourself ("Grey, medium-bedded") it is added at the end. For a word that is not there, type it and tap **Use “…” and add it to the list**.
- **Ages** can be written by code (J) or name (Jurassic); fields with "code" in their name take the code. Go on typing to make it J2s.
- **Managing the lists**: Menu → Data → **Word lists**. Pick a list at the top; add words, remove them, or **Import a CSV** (with several columns it asks which; UTF-8 and GBK are both read). **New list** makes one of your own: give it the name of the field, and it is offered there. **Fields that use it** changes the names.
- The lists are kept on this phone, for all projects. Changing them never touches data already filled in.
- **Sharing one with the team**: layers page → ⋮ beside the field → **Dropdown list** → **Add the words of a word list** → **Save**. A dropdown list belongs to the layer, so after a sync everybody picks from the same one; from then on the field takes only words of the list.

**Colours by age**: the layer's **Style** → by category → the field with the units → **Colour each class by its age**. It knows J, J2s and Middle Jurassic; within a system the lower part is darker and the upper lighter, and the legend runs from young to old. A formation's name alone, or the code of a granite (γ), says no age: those keep their colour, for you to change. The colours follow the custom of geological maps and are our own, not those of a standard; change an age's colour by tapping its dot under Word lists → Ages.

## Check before handing over, and the package

Menu → Data → **Check before handing over** goes through the layers you hand over and lists what is missing or wrong; a tap takes you there to fix it. Then it packs everything in one file.

1. Pick the **Layers to hand over**: the others are not looked at, and nothing of them goes in the package. If a layer holds the outline of the work area, pick it under **Work area**; it goes along.
2. Below, what was found, by kind and with how many. Open a kind and tap one: the map opens that feature (two areas over each other are both selected, a gap is shown). Fix it, save, and open the page again to look anew.
3. **Pack**, at the top right, makes a zip in `GeoCrew/导出` on the phone, ready to share.

| Looked for | How |
|---|---|
| No position | A feature with no shape |
| No name, name used twice | In layers of points; twice within one layer, capitals or not |
| No description | The layer has a field for it, and it is empty |
| No photo | In layers of points |
| Photos not on this phone | A teammate's photo that has not been downloaded: sync first |
| Outside the work area | A corner more than 1 m outside; it says how far the farthest is |
| Areas over each other, gaps between areas | Within one layer of areas; from 1 m² on, or what you pick under **List overlaps and gaps of**. Neighbours that share an edge do not overlap |

- Only saved data is looked at. Features a filter hides are looked at too, as they are handed over as well.
- Ground left empty on purpose, such as a lake, is listed as a gap: you be the judge.
- A gap open at one end is found when it is under 10 m wide and runs between two areas for 20 m or more; a wider one counts as outside. With a **Work area** chosen, and a layer that covers more than half of it, all ground left empty within it is listed: the surest way.
- What could not be looked at is said below, with the reason. If your fields have other names, pick them under **Field with the points' names** and **Field with the descriptions**.
- A layer with more than 3000 areas is not looked at for overlaps and gaps.

The package holds:

- `project.gpkg`: the layers you chose, for QGIS and ArcGIS.
- `Map.pdf`: of these layers, those that show, on one sheet of A4, with no basemap. If they reach too far or there is nothing to draw, it is left out, and that is said.
- `Field notebook`: the records of the layers of points, as PDF or Word. Where a filter is on, only what it lets through.
- `Photos`: photos and recordings named after their points (`D001-1.jpg`, `D001-2.jpg`). `Photos.csv` in it says which is of which point, when it was taken and which way it faces.
- `Contents`: what is in the package, how many features each layer has and in which CRS, and what is still wrong.

You can pack before all is fixed: what is left is written in the list. Of a team's online project only data that may be taken away goes in.

## Marks on the map

Features marked from a figure have an orange ring, or an orange edge for lines and areas, and a panel says "Soil: 3 marked".

- **Attribute table** opens the layer's table with these rows picked, at the top.
- ✕ puts the marks away. They do not change the layer and are not synced to the team.

## Where the sums come from

- The projections, mean planes and densities were checked against the open-source mplstereonet; the mean of a rose diagram and the statistics against numpy and scipy.
- **Smoothed** density is Kamb's (1959), smoothed as Vollmer (1995) does.
- "No direction stands out" is Rayleigh's test at 5%.
- Kriging's values, errors and point-by-point check were compared with the open-source PyKrige 1.7, to within a millionth; the curve is fitted by least squares weighted by pairs over distance squared, compared with SciPy.
- Apparent dip in a section across the map: tan apparent dip = tan dip × cos(way of the section − dip direction).
- True thickness in a measured section: slope length × (sin dip × cos slope × cos(azimuth − dip direction) + sin slope × cos dip). Checked against the 17 legs of table 1 in Xu Bianyuan, Regional Geology of China 17(1), 1998, pp. 81–86, to within 0.05 m.
