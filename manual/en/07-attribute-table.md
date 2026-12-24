# 7. The attribute table

> Status: experimental, not yet checked item by item on a real phone.

The attribute table lists all of a layer's features as a table: one row per feature, one column per field. With it you can see every record at a glance, find a point, and change values cell by cell without opening forms one by one. You can pick several rows to delete together, move to another layer or export, and put a word right all through a column at once.

## Opening the attribute table

1. On the map, open the **Layers** page.
2. Tap the ⋮ to the right of a layer, then **Attribute table**.

<!-- Screenshot: the attribute table, with the header, a few rows, and the search and edit buttons in the top bar -->

The table shows things as they are with unsaved changes: points you just added and values you just changed are already in it. A layer with no features at all says **No features**.

Above the table is how many features there are, such as "340 points". With a filter on the layer it reads "12 / 340 points · Filter: …", and the table has the 12 that match.

## Reading the table

- The first column is "fid", the feature's number; after it comes one column per field, with the field names as headers.
- When the table is wider than the screen, swipe left and right to see the other columns.
- Each cell shows one line; longer text ends with "…". To see all of it, tap the row to open the form, or tap the cell while editing values.
- Tap a header to sort by that column from small to large, again from large to small, and a third time to stop sorting. The arrow on the header shows how it is sorted now. To sort by one column and then by another, see "Laying the table out" below. Numbers sort by size, not as text; dates and times by when; empty cells always come last. Text sorts by the phone's language, and the order of Chinese is up to the phone.
- Dates and times show in the phone's time zone.
- An empty **Yes / no** field shows an empty cell; it does not count as **No**.
- The table shows no coordinates, photos or files. To see those, tap the row to open the form.
- Tapping a row goes back to the map, moves the map to that feature and opens its form.
- When the layer has no features yet, the top bar has no **Search** and no **Edit values**.

## Laying the table out

Press and hold a header for what can be done with its column:

- **Sorted up**, **Sorted down**: sort by this column alone. When the table is sorted by another already, there is also **Then sort by this one**: by rock first, say, and by depth where the rock is the same. The number beside the arrow says which goes first.
- **Group by this**: rows with the same value go together, under a line that says what it is and how many there are. Tap that line to close the group, and again to open it. Empty ones make the last group. **Stop grouping** ends it.
- **Keep at the left**: this column stays where it is as you swipe sideways. With the point's name kept there, you always see which point a value belongs to. Several columns can stay; when they are too wide together, the first of them give way, so that something of the others can be seen.
- **Hide**: the table does not show this column. Its values are still there.
- **Wider**, **Narrower**: or drag the line at the right edge of the header.

Tap the ⋮ at the top right for:

- **Columns to show**: every column is listed. Those ticked are shown; the pin keeps one at the left. This is where a hidden column comes back. **Back to normal** undoes hiding, pinning and widths.
- **Sum and mean**: a line at the bottom with the sum and the mean of each column of numbers, for the rows the table lists now; with groups, under each group too. Cells that are no number do not count. Dip directions, strikes and azimuths have none: the mean of 350° and 10° is not 180°.
- **Close all groups**, **Open all groups**: only while the table is grouped.

How the table is laid out is kept with the project on this phone, so it is the same next time. It is not sent to teammates and changes no data.

## Searching

1. Tap **Search** in the top bar.
2. Type what you are looking for in the search box.
3. Only rows with that text stay in the table. All columns are searched, capitals do not matter, and full-width letters and digits count as half-width ones. It searches what the table shows, so for a **Yes / no** field, search for "Yes".
4. When no row is found, it says **No matching features**.
5. Tap **Clear**, or press back, to close the search.

To search one column only, put the field name and a sign in front:

- `描述:灰岩` (description:limestone): rows whose description contains "灰岩".
- `点号=D003` (point number=D003): rows whose point number is exactly "D003". Number fields compare as numbers, so `深度=12.50` (depth=12.50) also finds 12.5.
- `深度>10` (depth>10): rows with a depth over 10; you can also write `<`, `>=` and `<=`. Cells that are not numbers do not count.
- Full-width signs work too, and so do `》`, `《`, `≥` and `≤` from a Chinese keyboard. When the field name is wrong, the whole line is searched as ordinary text.

To use several conditions at once, separate them with semicolons (full-width or half-width), and every condition must hold: `描述:灰岩；深度>10` finds rows whose description contains "灰岩" and whose depth is over 10.

## Changing values in the table

Instead of opening forms one by one, you can change values in the table directly:

1. Tap **Edit values** in the top bar to start editing values.
2. Tap the cell to change, and the **Edit value** dialog opens.
   - Fill in text and numbers as usual. Numbers can be typed with a full-width keyboard; full-width digits count as half-width ones. Mistakes are pointed out under the box at once: **Enter a number** for a number field, **Enter a whole number** for a whole-number field.
   - For a date, or a date and time, tap the calendar icon to the right of the box and pick it. A date can also be typed, as "2026-11-26", or you see **Enter a date as 2026-11-26**; a date and time can only be picked, not typed.
   - For a **Yes / no** field, choose **Yes** or **No**.
   - A field with a pick list is picked from the list; a field with an allowed range cannot be saved out of range.
3. Tap **Save**. When the value has not changed, or there is something wrong with it, **Save** is grey and cannot be tapped.
4. When you are done, tap **Done** in the top bar to stop editing values. Pressing back also stops editing values first.

While editing values, the top bar has **Undo** and **Redo**. They are the same as on the map: undo takes back the latest step in the whole project, which may be something you did on the map, not necessarily the cell you changed in the table.

**Values changed in the table, like those changed in a form, are only written into the project when you go back to the map and tap Save.**

Notes:

- While editing values, tapping a row does not go back to the map; you are tapping a cell.
- To empty a cell: delete everything in the box (for dates and times, tap **Clear**, an ×, to the right of the box) and tap **Save**, and the cell is empty. An empty cell is never wrong, even in a field with an allowed range.
- The feature's number (fid) cannot be changed; field types that cannot be filled in the form cannot be tapped in the table either.
- If the layer is not being edited yet, the first change starts editing it, as on the map.
- Layers whose file can only be read cannot be changed, and you see **This layer can be viewed but not changed**. Layers made read-only in a team can still be changed in the table, but the server does not take the changes when syncing (chapter 6, "Read-only layers").

When a whole column can be worked out (an area, one column divided by another), tap the ⋮ at the top right, then **Calculate field**, instead of filling it cell by cell; see "Calculating a field" in chapter 6. For a few rows only, press and hold them to pick them, then tap ⋮ → **Calculate field**.

## Finding and replacing

When the same word is wrong in many places of a column ("limestone" for "dolomite"), change them all at once:

1. Tap the ⋮ at the top right, then **Find and replace**; or press and hold a header, then **Find and replace**.
2. Choose the column to look in, and fill in **Find** and **Replace with**. Leave **Replace with** empty to take the found text out; a cell with nothing left becomes empty.
3. To change only cells that are exactly that, turn on **Only where it is the whole cell**: "limestone" then leaves "muddy limestone" alone. For letters you can also choose whether to **Match case**.
4. With a search open, choose between all rows and those found. For just a few rows, press and hold to pick them first, then tap ⋮ → **Find and replace**.
5. Tap **See the result first**: it says how many rows have it, what the first few would become, and how many cannot be changed and why (a number field that would no longer hold a number, for example).
6. Tap **Change …**.

Like changing one cell, this is an unsaved change: one undo takes all of it back, and it goes into the project when you tap **Save** on the map. Rows hidden by the layer's filter are not touched. Teammates' features you may not change stay as they are, and the result says how many. **Yes / no** fields and fields with a time cannot be replaced in.

## Copying as text

Tap the ⋮ at the top right, then **Copy as text**: the rows the table lists now (the columns shown, in this order, with their names on the first line) go to the clipboard. Pasted into Excel, each value lands in its own cell; you can paste them into a chat too. For just a few rows, pick them first, then tap ⋮ → **Copy as text**.

When there is more than the clipboard holds, it says so: search or pick some of the rows first, or export the layer as a table file. Data the team does not let out cannot be copied; where you may keep only your own, teammates' rows are left out and you are told how many.

## Picking rows to delete, move or export together

1. Long-press a row to start picking. The row changes colour, and the top bar says **1 selected**.
2. Tap other rows to add them, and tap picked rows to take them off. Tap **Select all** in the top bar to pick every row now listed in the table, and tap it again to pick none.
3. Tap **Delete** in the top bar, then **Delete** when asked **Delete n features?**. Or tap **Move to another layer**, choose a layer from the list and tap **Move**. Or tap ⋮ → **Copy to another layer**, choose a layer and tap **Copy**: that layer gets these features too, with their photos, and the ones here stay as they are. Or tap ⋮ → **Save as layer**, give it a name and tap **Run**, to save these features with their photos as a new layer; the first layer stays as it is. Or tap ⋮ → **Export** and then a format, to export only these rows to a file (chapter 8).
4. Tap the × in the top bar, or press back, to stop picking.

Notes:

- While picking, tapping a row adds or takes it off; it does not go back to the map.
- With the search open, only the rows it found count as picked; rows the search hides are not deleted or moved.
- **Move to another layer** only lists layers shown on the map, of the same kind (a point layer lists only point layers, and likewise for lines and areas). To move to a hidden layer, show it on the layers page first.
- **Copy to another layer** lists the same layers, asks in the same way when some fields don't match, and converts positions between coordinate systems too. A copy is a feature of its own: changing it leaves the first one alone. When it is done, the message **Copied to** and the layer's name comes up.
- As when moving from the form: values of fields with the same name go along, while fields the other layer does not have and values that do not fit are lost, and it asks **Some values will be lost** first. Photos and files go with the features.
- Moving to a layer with another coordinate system works too, with the positions converted; if one point cannot be converted, none are moved this time.
- If one of them cannot be deleted or moved (for example, the layer can only be read), none are changed this time, and you are told why.
- Deleting, moving and copying are only unsaved changes, and are only written into the project when you go back to the map and tap **Save**. After any of them, the top bar has **Undo** and **Redo**: one undo brings all the rows back together.
- While editing values, you cannot long-press to pick rows; tap **Done** first.

### Picking on the map with a ring

When the features you want lie together on the map, going round them is quicker:

1. In the map's **Menu**, tap **Edit** → **Select in a ring**.
2. Tap the map a few times to go round an area; it can have any shape. If a tap goes wrong, take it back with **Undo last point**.
3. Tap **Select what is inside**. The layer's attribute table opens with the features in the ring picked and listed first, ready to delete, move, save as a layer or export.

If the ring has features of several layers, you are asked which layer's you want. A line or an area counts if any part of it is in the ring. Hidden layers, and features a filter leaves out, don't count.

## Why it works this way

- **Why values changed in the table still need saving on the map**: changing a value in the table is the same action as changing it in a form, and goes into the unsaved changes first. So a mistake can be undone, changes you do not want can be dropped with **Don't save**, and the project file is never left half changed.
- **Why the fid cannot be changed**: the fid is the number the GeoPackage file gives each feature itself. The file looks after it, and GeoCrew does not let you change it.

## Common situations

- **Tapping a cell does nothing**: first check whether you are editing values (the top right says **Done**). If not, tapping a row goes back to the map. If so, it may be the fid column, or a field that cannot be filled in the form either.
- **I want to delete or move many at once**: long-press a row to start picking; see "Picking rows to delete, move or export together" above. To narrow down the rows to delete first, search, then tap **Select all**.
- **A value I just changed does not show**: the attribute table shows things including unsaved changes. If it still does not show, close the attribute table and open it again.
- **Numbers sort wrongly, with 10 before 9**: if even one cell in a column is not a number (for example "约 10" or "10m"), the whole column sorts as text. Change those cells to plain numbers, or use a number field, and it sorts by size.
- **With the attribute table open, teammates' changes do not appear**: the attribute table reads its data when it opens, and only reads again when you change a value, undo or redo in it. For changes synced from teammates, go back to the map, sync, and open the attribute table again. It does not sync by itself while open either: syncing by itself when a teammate sends new data only happens while the map is open.
- **In a team project, I changed a teammate's point in the table, and syncing says n changes refused by the server**: the table lets you change any value, and GeoCrew does not first check whether your role in the team may change other people's data; the server refuses it when syncing. For what to do with refused changes, see chapter 9, "Changes the server refused". If you are not sure whether you may change teammates' points, ask the leader first.
- **Undo also undid a change on the map**: undo is shared by the whole project; see "Changing values in the table" above. If you undid too much, tap **Redo**.
- **I tapped a row, went back to the map, opened the attribute table again, and the search is gone**: the attribute table remembers how it is sorted and grouped and which columns are hidden, but not the search. Turning the phone does not matter: the search stays when you turn the phone with the attribute table open.
- **A column is missing**: it is probably hidden. Tap ⋮ → **Columns to show** and tick it.
