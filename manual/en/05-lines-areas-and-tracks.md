# 5. Lines, areas and tracks

> Status: experimental, not yet checked item by item on a real phone.

Lines are for routes, boundaries, faults and streams; areas are for geological bodies, survey areas and water. Lines and areas are drawn one vertex at a time. A track is a GPS route recorded as you walk, and is saved as a line when you finish.

## Drawing a line or an area

1. On the map, tap **Place point**, or in the **Menu** tap **Edit** → **Add feature**.
2. At the top of **Add to which layer**, choose **Line** or **Area**, then tap a layer.
   - Under each layer in the list is how many lines (or areas) it already has.
   - A layer that has no lines (or areas) yet says **New line layer** (**New area layer**); tap it to make one, see "Layer groups" below.
   - If none fits, tap **New layer**.
3. You are now drawing. There is a cross in the middle of the map, and the bar at the top shows the layer name, the number of vertices, and the length or area drawn so far.
4. Add vertices in either way:
   - move the map so the cross is on the spot, and tap **Add vertex**;
   - tap the spot on the map.
5. If you go wrong, tap **Undo** in the top bar, or press the phone's back button, to take one vertex back.
6. When you are done, tap **Finish** (the tick).
7. The form opens, titled **New line · layer name** or **New area · layer name**. Fill in the values and tap **Save**.

<!-- Screenshot: the cross, Add vertex and Finish while drawing a line -->

A line needs at least two vertices, an area at least three. The last vertex of an area does not need to go back to the first; GeoCrew joins them for you.

**Do not let the edges of an area cross** (for example, drawing a figure of eight). GeoCrew does not check this. A crossed area is still saved, but its area comes out wrong, and programs such as QGIS may treat it as a broken shape. If you drew one, move the vertices apart as in "Changing vertices".

Closing the form takes you back to drawing, and the vertices you drew are not lost. To give up, tap **Cancel** in the top bar, then **Discard** when asked **Discard the shape being drawn?**.

As with points, lines and areas you draw are only written into the project when you tap **Save** at the top left of the map.

## Changing vertices

While drawing a line or an area, and while editing a shape, you can change single vertices:

- **Pick**: tap a vertex. It gets bigger and turns blue, and the top bar says **Vertex n**.
- **Move**: tap **Move**. The map moves to the vertex, and the vertex follows the cross. Drag the map to put it in its new place and tap **Put here**. The cross is used instead of dragging with a finger so that your finger does not cover the vertex.
- **Delete**: pick it, then tap **Delete**.
- **Add a vertex after it**: with it picked, tap **Add vertex**, and the new vertex goes after it.
- **Insert between two vertices**: in the middle of each edge is a small hollow circle. Tap it to insert a vertex there, already picked.
- **Stop picking**: tap **Put down**.

**Undo** takes back any of these, one step at a time. The back button first stops a move, then puts down the picked vertex, then undoes, and when there is nothing left to undo, leaves drawing.

## Editing a shape

To change the shape of a line or area you already drew:

1. Open its form and tap **Edit shape**.
2. You are back to drawing, with its vertices, and can add and change vertices.
3. Tap **Finish**. The shape is changed, and you can undo it in one step.

Lines and areas made of several parts, and areas with holes, cannot be edited yet.

## Snapping

While drawing a line or an area, or moving a vertex, the cross (or the spot you tap) snaps to nearby points, lines and areas, and to the vertices of the shape you are drawing:

- Near a vertex it snaps to the vertex; otherwise it snaps to the nearest edge.
- When it snaps, a purple circle shows at the cross.
- It snaps to the feature's real coordinates, not to the rough place drawn on the map.
- It has to be very close to snap: by default about 2.5 mm on the screen. If it does not snap, zoom in a little and tap again. To change how close, go to **Settings** → **Map** → **Snapping distance**: **Near**, **Medium (default)**, **Far** or **Farther**.
- It only snaps to features drawn on the map: layers turned off on the **Layers** page, rasters and basemaps are not snapped to. To stop snapping to a layer, tap its ⋮ on the **Layers** page and turn off **Snap to this layer**. That only holds on this phone.
- Placing points does not snap: the point goes right in the middle of the cross.

Snapping is on by default. To turn it off, in the **Menu** tap **Edit** → **Snap**. You can also put **Snap** on the toolbar to turn it on and off quickly.

## Deleting a line or an area

Open its form, tap **Delete line** or **Delete area**, and confirm. You can still undo it until you save.

## Layer groups: points, lines and areas under one layer

A layer holds only one kind of shape: points, lines or areas. When you want both points and lines for the same kind of thing, for example springs and the lines their water runs along, use a layer group:

1. When placing a point or adding a feature, choose **Line**.
2. In the list, tap the layer that has only points. It says **New line layer** under it.
3. GeoCrew makes a new line layer called "the layer's name lines" (for a layer called Springs, "Springs lines"), with the same fields, allowed ranges, pick lists, coordinate system and colour as the first layer.
4. The two layers make a layer group, in the first layer's place.

A layer group shows together on the layers page; see chapter 6.

## Name labels

A line's name is written at its middle, along the line and the right way up. On very long lines (over six kilometres) it is written again every two or three kilometres, up to 7 times; when you zoom out and they do not fit, only the middle one is kept. An area's name is written in its middle, always the right way up. Labels turn with the map.

Which field the labels use is chosen in the layer's **Style**; see chapter 6.

## Recording a track

Track recording uses the phone's GPS to record as you walk, and goes on with the screen locked.

<!-- Screenshot: the track recording bar on the map -->

### Starting

1. In the **Menu**, tap **Location** → **Record track**. You can also put it on the toolbar.
2. The first time, you are asked for the notification permission, and the system also asks whether GeoCrew may be free of battery optimisation. Allow both, so that long recordings with the screen off do not stop.
3. A recording bar shows on the map, with **Recording track**, the length walked and the time; before there is a position it says **Waiting for GPS**. The notification bar also has an entry, with the length and the time.

Before it starts, GeoCrew checks two things:

- If location is not allowed, it asks for the location permission first. Once you allow it, tap **Record track** again.
- If the phone's location (GPS) switch is off, you see **Location is off**. Turn location on in the system's pull-down menu and tap again.

If it still cannot start, you see **Could not start recording**, for example when a track is already being recorded or the phone's storage cannot be written to.

### Pausing, resuming and discarding

- **Pause**: stop recording for now. The bar says **Track paused**.
- **Continue**: go on recording.
- **Discard**: drop this track, after you confirm **Discard this track?**.

The notification also has **Pause** and **Finish**.

### Finishing and saving

1. Tap **Finish** on the recording bar, or in the **Menu** tap **Location** → **Finish track**.
2. **Save track to which layer** opens. Choose a line layer, or make a new one. A new one is called **Tracks** by default, with fields for name, description, start time, end time and length.
3. In the form (**New track · layer name**) these fields are already filled in. Tap **Save**.
4. Then tap **Save** at the top left of the map to write it into the project. A saved track can be undone.

The time and height of each point are kept too: the line's form has a file **Track_date_time.gpx** under **Photos and files**.

- Tap **Track details and replay** for its length, how long it was recorded, how long you were moving and how fast, the climb, and when you stopped (a minute and a half or more within 15 m counts as a stop, or within up to 30 m where the position is less sure). The position jumps about while you stand still and makes the track longer and longer, so **Walked (stops left out)** is given beside the length, and the speed goes by it. **Replay on the map** sends an orange dot along the track again, with the time then, the distance, the height and the speed above it; drag the slider, pause, or tap **×60** to change how fast.
- Export the layer as GPX (chapter 8) and every point has its time and height, with a break where you paused; other track software reads it as it is.
- If the phone is full and the times and heights cannot be saved, you are asked: free some space and try again, or save only the line. A line alone shows no times later and cannot be replayed.
- For this one track alone, tap the GPX file to open it in another app or send it.
- The heights are above the ellipsoid, not above sea level: in China the two are metres to tens of metres apart.
- If you reshape the line afterwards, the points you left alone keep their times; those moved or added have none. If you remove the file, the times are gone.

If no points were recorded, you see **No track recorded**.

### How points are recorded

- The position is taken every 2 seconds to start with. **Settings** → **Record track** → **Position interval** changes that to 1, 5 or 10 seconds: a shorter interval gives a finer track and uses more battery. It takes effect the next time you start recording.
- Positions that may be more than 50 m off are dropped.
- A position less than 5 m from the last point (or less than half its accuracy) is not recorded, so standing still does not pile up points. **Settings** → **Record track** → **Minimum distance** changes the 5 m to 2, 10 or 20 m.
- Each point is written to the phone at once, so nothing is lost if the system closes the app.

### Notes

- **Only one track can be recorded at a time**, and it belongs to the project that was open when you started. It goes on recording when you leave that project. If you tap **Record track** in another project, you are told whose track is not finished: finish it in that project, tap **Move into this project** to save it here, or **Discard** it.
- **Deleting a project whose track is not finished**: when you delete the project's folder in **Files**, you are asked first: **Save the track first**, or **Delete the track too**. If the project was deleted some other way, tap **Record track** in any project to move that track in and save it, or to discard it.
- **The system closed the app**: open GeoCrew again, the bar says **Track interrupted**, and tap **Continue** to go on recording. Android does not let location start again by itself in the background, so you need to tap.
- **Notifications are turned off**: the bar says **Notifications are off. Tap to turn them on**. With notifications off, the system is more likely to stop the recording.
- **GeoCrew does not ask for "Allow all the time" location**: it records with a foreground service, with an entry in the notification bar all the time, so "Allow only while using the app" is enough to record with the screen locked.
- **Phones from Chinese brands**: some brands are strict about apps running in the background, and a long time with the screen off may still stop the recording. For each brand's background settings, see the last section of that brand's page in the install guide on the website. (To be checked: each brand's settings. For now this is not handled specially; see the to-do list.)
- **Recording for a very long time**: while recording, GeoCrew keeps the phone from going fully to sleep, but for 16 hours at most, so that a track you forget to finish does not drain the battery. Whether a recording longer than 16 hours in one go stops with the screen off after that is still to be checked. Tapping **Pause** and then **Continue** starts the 16 hours again.

## Following a line

A route drawn beforehand, a track somebody else walked, a survey line: the phone can lead you along it. Open the line and tap **Follow this line** in its form.

1. Choose which end to start from: how far you are from each is written there.
2. Choose how far off is too far: 20, 30, 50 or 100 m.
3. Tap **Start**. The line turns thick and green on the map; in the panel above it an arrow points the way, with how far it still is, how far you have come and how far off the line you are.

When you stray, the panel turns red and says how far off you are and which way to go, and a line on the map leads back. The phone buzzes (with a notification) and says so aloud, and again after a minute if you are still away. It also tells you when you are back on the line and when you reach its end.

- **To be told with the screen locked, tap Record track first**: a phone does not let an app that records no track go on taking positions once it is locked. The panel says so while no track is being recorded.
- Tap the loudspeaker on the panel to have it only buzz. A phone with no English voice beeps instead.
- Tap **Go the other way** to turn round, and **×** to stop. The line itself is not changed.
- What the position itself may be off does not count as straying: with an error of 15 m, you are 30 m off at 45 m from the line. With an error over 50 m nothing is said, and the panel says so. With GeoCrew’s notifications off the phone does not buzz; the panel says that too, tap it to turn them on.
- On a line that goes out and back the same way, or crosses itself, you are followed on from where you were, not from the other stretch.

## Common situations

- **Finish is grey and cannot be tapped**: a line has fewer than two vertices, or an area fewer than three. Add more.
- **Does an area need to go back to the first point?**: No. Tap **Finish** at the last vertex, and the last and first vertices are joined for you. While drawing, that edge is shown too, with a small hollow circle in the middle for inserting a vertex.
- **In woods or gorges a track is made of straight pieces**: positions that may be more than 50 m off are not recorded, so where the signal is poor it takes a while to record the next point, and the two are joined by a straight line. It gets better in open ground.
- **Standing still, the length does not go up**: positions less than 5 m from the last point are not recorded; this is normal.
- **The track stopped after the screen went off**: first look whether the entry is still in the notification bar. If not, the system most likely stopped GeoCrew to save power. Allow **Background running** as in chapter 1, and see the background settings on the brand pages of the website. Open GeoCrew again and tap **Continue** to go on recording. The part in between has no points.
- **Halfway through drawing I want another layer**: the top bar has no button to change the layer while drawing. Finish and save first, then move it as in chapter 6, "Moving features to another layer"; or tap **Cancel** to give up, tap **Place point** again, choose the layer and draw again.
