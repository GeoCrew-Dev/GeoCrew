# 4. Placing points and recording

> Status: experimental, not yet checked item by item on a real phone.

Placing a point means adding a point on the map, then filling in its values, taking photos and measuring attitudes. It is what you do most in the field, so **Place point** in the middle of the bottom of the map is the biggest button.

How to draw lines and areas is in chapter 5.

## How to place a point

<!-- Screenshot: the cross and the Place here button while placing a point -->

1. On the map, tap **Place point**.
2. **Add to which layer** opens. Along the top are **Point**, **Line** and **Area**. Choose **Point**, then tap a layer.
   - If there is no point layer yet, **New layer** opens straight away, with the name **Field points** filled in; see "Making a layer" below.
   - Tick **Remember this choice and don't ask again**, and from then on **Place point** adds to this layer straight away.
3. You are now placing a point: there is a cross in the middle of the map, a hint above it (**Move the map until the cross is on the spot**), and the longitude and latitude under the cross.
4. Drag the map until the cross is on the spot. To use the phone's position, tap **My position** and the cross moves to where you are. For a better one, tap the stopwatch beside it and stand still for the mean of many positions: see "Standing still for an average position" below.
5. The top says **Into "layer name"**. To use another layer this once, tap **Change** next to it.
6. Tap **Place here** at the bottom. To stop, tap **Cancel**.
7. The new point's form opens, titled **New point · layer name**. Fill in the values and tap **Save** (the tick) at the top right.
8. The point is added, and the bottom says **Added to "layer name"**.

The point is only added when you tap **Save** in the form. Closing the form adds nothing.

### Standing still for an average position

A phone's position jumps about. Standing on the spot and taking the mean of many takes that out. While placing a point, tap the stopwatch beside **My position**; in a point's form the same button is above the coordinates.

1. Choose for how long: 10 seconds to 10 minutes, 1 minute unless you change it.
2. Hold the phone (or the receiver) over the point, tap **Start** and keep still. The screen stays on.
3. While it measures you see how many seconds are left, how many readings are used, how many strayed and were left out, the scatter and the standard error, and where each reading fell. Tap **Stop** at any time.
4. Tap **Use this position**: the cross (or the form's coordinates) goes to the mean. Or **Measure again**.

- **Scatter**: about how far off one reading is.
- **Standard error**: about how far off the mean is. Two positions a second apart are mostly off in the same direction and are not two separate measurements; GeoCrew counts them for less by how alike they are, so standing there several times as long does not make the error that much smaller.
- The standard error only goes by how the readings scatter. Under a cliff or in a wood they can all be off to one side, which does not show; so the **Position error** kept with the point is never smaller than what the phone (or receiver) itself reports.
- With an external receiver, once there are 5 fixed solutions only those are used. With **Only place points with a fixed solution** on, nothing else is counted at all.

### Keeping how a point was found

To keep with each point how far off it may be and whether it was a fixed solution, add these fields to the point layer: on the **Layers** page, ⋮ on the layer → **Fields** → **Add field**, and pick the type **Position error and source**. It adds three fields at once:

| Field | What it keeps |
|---|---|
| Position error (m) | The error the phone or receiver reports |
| Position from | **Phone**, **Fixed solution**, **Float solution** and so on; for a mean, also how many readings and its standard error |
| Ellipsoidal height (m) | The height the phone or receiver gives, above the ellipsoid, **not above sea level**: in China the two are metres to tens of metres apart |

Points put at **My position** or at an average position then get them filled in by the form. They stay empty for points picked on the map or typed as coordinates, and are emptied again if you change the coordinates afterwards, so that no error is kept for another place. The same goes for a point saved earlier; put its coordinates back and the fields come back too.

### Point names numbered for you

In a new point's form, the point name already has the next number: the layer's highest `D` number plus one, with at least three digits. If there is already `D012`, the new point is `D013`. A few notes:

- Only names of a capital `D` and digits count; `d012`, `D-12` or `北山01` do not. If you want another prefix, change each point yourself; after that, the numbering still goes on from the highest `D` number.
- The number is worked out from the points this layer has on the map now, unsaved ones included. If you delete the point with the highest number, the next point gets that number again.
- Layers other than "Field points" are numbered too: if a point layer has a field called 点名, 名称 or Name, that field is filled.
- **When two people in a team place points at the same time, their numbers clash**; see chapter 9, "Other things in a team project".

**An added point is not yet in the file.** It is only written into the project when you tap **Save** at the top left of the map. Until then you can **Undo**. If the app is closed unexpectedly, nothing is lost: it comes back the next time you open the project.

### Added to the wrong layer

Right after adding a point, the message at the bottom has **Change layer**; tap it to move the point to another layer. To move it later, tap **Move to another layer** in the point's form. See chapter 6.

### Going back to being asked each time

If you ticked **Remember this choice and don't ask again** and want to change it back: in the **Menu**, tap **Project** → **Project settings**, tap **Layer for new points**, choose **Ask each time** from the list, and tap **OK**.

If the remembered layer is deleted or hidden, the next **Place point** asks again. Hidden layers are not in the **Add to which layer** list.

## Making a layer

If no layer fits when you place a point, tap **New layer** in **Add to which layer**:

1. Fill in **Layer name**. It cannot start with `gpkg_`, `rtree_`, `sqlite_` or `geocrew_`, and cannot be the same as an existing layer.
2. Choose **Point**, **Line** or **Area**.
3. Choose the **Coordinate system**, as in chapter 3, "Choosing a coordinate system".
4. Tap **Create**.

A new point layer has only two fields: the point name and a description. Add other fields yourself; see below.

## The point's form

Tap a point on the map, or place one, and this full-screen form opens.

<!-- Screenshot: the point's form, with the coordinates at the top and the values and Photos and files below -->

From top to bottom:

1. **Coordinates**: longitude and latitude. You can change them here; a wrong value is pointed out at once (longitude must be from −180 to 180, latitude from −90 to 90).
   - Tap **My position** to fill in the phone's position, with its accuracy next to it, for example **Accuracy ±3.5 m**.
   - If the layer is in a projected coordinate system, you can switch between **Lon/Lat** and **X/Y** and fill in **Northing (X)** and **Easting (Y)**.
   - Longitude and latitude can be filled in as degrees, minutes and seconds, for example `114°18′18.5″` or `114 18 18.5`, or only to minutes, for example `114°18.308′`. They may start or end with `E`, `N`, 东, 北, 东经 or 北纬 (chapter 3, "Going to a coordinate"). Minutes and seconds must be below 60, and only the last part can have decimals.
2. **Values**: the layer's fields.
3. **Photos and files**: see below.
4. At the bottom are **Go here** (see "Going to a point" in chapter 3), **Move to another layer** and the delete button (**Delete point**).

When you are done, tap **Save** (the tick) at the top right. Fields you did not change are left alone. Tap **Close** at the top left to drop what you changed this time.

### Deleting a point

1. Open the point's form and tap **Delete point**.
2. Confirm **Delete this point?**. Until you save, you can still undo it.

## Kinds of field and how to fill them in

| Kind | How to fill it in | Message when it is wrong |
|---|---|---|
| **Text** | Anything | — |
| **Number** | A number, decimals allowed | **Enter a number** |
| **Whole number** | A whole number | **Enter a whole number** |
| **Date** | Type it, or pick it with the calendar button next to it | **Enter a date as 2026-11-26** |
| **Date and time** | Pick the date, then the time (24-hour clock) | — |
| **Yes / no** | A switch | — |
| **Attitude** | Dip direction and dip, two whole numbers, with a compass button next to them | **Enter a whole number** |
| **Position error and source** | Three fields, filled in as the point is placed; you can change them. See "Keeping how a point was found" above | **Enter a number** |
| **Lineation** | Trend and plunge, two whole numbers, with a lineation button next to them | **Enter a whole number** |

A few notes:

- Full-width digits and signs from a Chinese keyboard are understood too, for example "１２３．５" or "－5".
- A comma in a number is not taken as a decimal point, so "1,500" is never read as 1.5.
- Dates and times are stored in world time (UTC) and shown in the phone's time zone.
- A date, or a date and time, can be cleared.
- With the phone turned sideways, dates are typed straight in and times are typed as numbers, which is easier with a keyboard.

How to add fields is in chapter 6.

## Allowed ranges

A number field can have a smallest and largest value (set as in chapter 6). Once set:

- On the layers page, the field shows its range, for example "Number · 0–90".
- In the form, a number out of range is pointed out at once, for example **Must be from 0 to 90** or **Must be at least 0**, and the form cannot be saved.

## Pick lists

A text field can have a set of choices (set as in chapter 6). Once set:

- In the form, tap the field and pick from the list, or clear it.
- A value filled in before that is not in the list still shows, marked **Not in the list** underneath.

## Photos and files

The **Photos and files** section of the form adds photos and files to a point.

1. Tap **Add**.
2. Choose one:
   - **Take a photo**: opens GeoCrew's own camera, with the back camera.
   - **Take a video**: tap the red dot to start and again to stop; the video goes onto the point at once. One is 5 minutes at most, and stops by itself then.
   - **Record sound**: starts recording at once. Tap **Stop** when you are done; you can listen to it first, then **Keep** adds it to the point and **Don't keep** throws it away.
   - **From photos**: pick a photo or video from the phone's gallery.
   - **Choose a file**: pick any file.

   One at a time: tap **Add** again for each one.
3. Photos show as small pictures. Tap one to see it large; recordings and videos play when tapped; other files open in another app when tapped. In a team project kept **In the app only**, other files do not open: you see **This team's files can't be opened in other apps**, and the large picture page has no **Open with** (chapter 9).
4. To take one off, tap **Remove** at the top right of its small picture.

**Photos and files are only kept in the project once you tap Save in the form, and then Save on the map.** As with the point's values, you can undo.

A photo taken with GeoCrew's camera records the true-north bearing the phone was facing, the longitude and latitude, the accuracy and the time. The position is also written into the photo's EXIF.

A few notes:

- The bearing is where the **back** of the phone faces, which is where the lens points. Hold the phone upright, facing what you are photographing, for the bearing to be right.
- Spread two fingers to zoom in and pinch to zoom out; how far you are zoomed is written above the shutter. The flash is at the top right, and each tap changes it: **Flash off**, **Flash auto**, **Flash on**. Phones without a flash don't show it. It is off each time the camera opens.
- If you take a photo right after opening the camera, satellite positioning may not have come in yet. Then the phone's last position from the past 2 minutes is used, and the time recorded is the time of that position. With no position in the past 2 minutes, the photo has no position.
- With no position, the local magnetic declination cannot be worked out, so the bearing is from magnetic north, not true north.
- Iron and vehicles nearby throw the bearing off. As when measuring attitudes, move away from them first.
- Photos you take stay in the project and do not go into the phone's gallery.

Photos and files are kept in `附件/` in the project folder, named by a hash of their contents, so the same file is only kept once.

### Messages you may see

- **The camera is not allowed. Allow it in the system settings.**: you turned down the camera permission before. Allow it for GeoCrew in the system settings.
- **The photo was not taken. Try again.**
- **This file cannot be added.**
- **Not on this phone**: a teammate's file in a team project has not been downloaded yet; see chapter 9.

- **The microphone is not allowed. Allow it in the system settings.**: you turned down the microphone permission before. Allow it for GeoCrew in the system settings.
- **Too short: nothing was recorded.**: less than a second does not count; tap **Try again**.
- **The microphone is busy. Try again.**: close any app that is recording or in a call first.

Stay in GeoCrew while recording: switching to another app or locking the phone stops the recording. What was recorded is still there to keep when you come back. One recording is an hour at most, about 30 MB.

A video stops like a recording when you switch to another app, and what was filmed is added. Videos are 720 lines high and take tens of MB a minute, so in a team project they take long to upload over a weak signal. Without the microphone permission you can still film, with no sound. Tapping the cross at the top left before stopping throws the video away.

- **The video was not taken. Try again.**: less than a second does not count; a full phone does this too, so make room first.

## Photos to points

Put a day's photos, from a camera or the phone, on the map at once: each becomes a point with the photo on it.

1. On the map: **Menu** → **Edit** → **Photos to points** → **Pick photos**. Pick as many as you like, and **Pick more** later.
2. Pick the layer they go into, or **New layer** if there is none for points yet.
3. Pick the names: **Go on from the layer’s numbers** (D013 after D012), or **Use the photo’s file name**.
4. The list says of each photo where it will go:
   - **Has its own position**: most phone photos do. The point goes where the photo was taken.
   - **No position in the photo**: most camera photos. Under **Track to look up photos without a position**, tick the track you recorded that day: the photo goes where you were at that time. It can be a track saved in this project, the one being recorded, or one from other software with **Pick a GPX file**.
   - One that cannot be placed says why, and becomes no point. Untick what you do not want.
5. **Show on the map**: the orange points are the ones to be added. Check them; **Back to change** goes back.
6. Tap **Save N points**. They are numbered in the order the photos were taken; those that do not say when come last. They are like points placed by hand: one undo takes them all back, and they go into the project's file when you tap **Save** at the top right of the map.

**When the camera's clock was wrong**: a minute off is sixty or seventy metres on foot. Take a photo of the phone's clock showing seconds, compare it with that photo's time, and say how much it differs under **Was the camera’s clock right?**. If the camera was on another time zone, off by whole hours, the page asks **Camera 8 hours fast?**; tap it to fill that in.

Notes:

- Your photos stay as they are; the project keeps a copy.
- Pick the same photos again and those already on this layer say so, and are not ticked.
- Photos sent through WeChat or QQ have mostly lost their position and time (sometimes not when sent as originals), and cannot become points.
- If your gallery shows a position but this page finds none: grant **Files** under **Settings** → **Permissions** on the home page, then pick it again. Without it, Android takes the position out of a photo before handing it to another app.
- If the layer has the fields for how a point was found, they say **Photo** or **Track, by time**, and how far off it may be.

## Attitudes

When a layer has two number fields for dip direction and dip, the form has a **Measure attitude** compass button. When adding a field, choose the **Attitude** kind to add both whole-number fields, dip direction and dip, at once.

Fields named 倾向 and 倾角 in Chinese, or dip direction and dip in English (capitals do not matter), all count.

### Measuring an attitude

1. In the form, tap the compass button to open the **Measure attitude** page.
2. Put the back of the phone flat against the surface you are measuring. The underside of a bed works too; it is worked out as the side facing up.
3. Hold it steady. The reading is the average of the last 0.8 seconds; when your hand is steady, the reading turns the theme colour.
4. The page shows **Dip direction**, **Dip** and strike.
5. Tap the round **Record** button at the bottom. The dip direction and dip are filled into the form in whole degrees. If the layer has a strike field, the strike is filled in by the right-hand rule (dip direction minus 90°).

<!-- Screenshot: the measure attitude page, with dip direction, dip, strike and the round button at the bottom -->

A few notes:

- The local magnetic declination is already added, so the dip direction is from true north. The declination is worked out from the point's position, or, if the point has none yet, from the phone's position in the last ten minutes. **If the point has no position and the phone has had none in the last ten minutes, no declination is added and the dip direction is from magnetic north.** The page says **No position, so the dip direction is from magnetic north, not true north. Find your position first.** So find your position first, then measure.
- If you tap **Record** while your hand is not steady, it records the last reading that turned the theme colour (steady). Only if it was never steady does it record the reading of that moment.
- When it says **The compass is not accurate**, move away from iron and magnets, wave the phone in a figure of eight to calibrate it, and measure again.
- When the dip is 0 (a level surface), only the dip, 0, is filled in, and the dip direction and strike are left empty, because a level surface has no dip direction.
- When it says **This phone has no compass**, this phone cannot measure attitudes; fill them in by hand.

Measured attitudes can be drawn on the map: turn on **Attitude symbols** in the layer's **Style**; see chapter 6.

### Measuring without recording

1. In the **Menu**, tap **Measure** → **Measure attitude**. For a lineation, tap **Measure** → **Measure lineation** and lay the phone's long edge along the lineation.
2. Once it is in place, tap the round **Hold** button at the bottom. The reading stops, so you can lift the phone and read it.
3. Tap it again (**Let go**) to go on measuring.

What you measure this way is not written into any feature.

(Coming later: several attitudes for one point.)

## Lineations

When a layer has two number fields for trend and plunge, the form shows them side by side, with a **Measure lineation** button (a ruler icon) next to them. When adding a field, choose the **Lineation** kind to add both whole-number fields at once. Fields named 倾伏向 and 倾伏角 in Chinese, or trend and plunge in English (capitals do not matter), all count.

### Measuring a lineation

1. In the form, tap the **Measure lineation** button to open the **Measure lineation** page.
2. Lay the phone's long edge along the lineation, either way round: if the top of the phone points up, it is turned round for you and worked out toward the end that plunges down.
3. Hold it steady until the reading turns the theme colour.
4. The page shows **Trend** and **Plunge**.
5. Tap the round **Record** button at the bottom. The trend and plunge are filled into the form in whole degrees.

A few notes:

- Like the dip direction, the trend already has the local magnetic declination added, so it is from true north. **If the point has no position and the phone has had none in the last ten minutes, the trend is from magnetic north**, and the page says **No position, so the trend is from magnetic north, not true north. Find your position first.**
- When a lineation stands straight up (plunge 90°), only the plunge, 90, is filled in, and the trend is left empty.
- The messages when the compass is not accurate, or the phone has no compass, are the same as for attitudes.

## Common situations

- **Tapping My position does nothing, and no permission box appears**: most likely location has not been allowed yet. Go back to the home screen, tap **Settings** → **Permissions**, tap **Allow** next to **Location**, and choose "Precise" (chapter 1, "Things to watch").
- **My position takes a long time**: a position from the last 10 seconds is used straight away; otherwise it waits up to 30 seconds. Indoors or in a gorge it may find none, and says **No position from the phone**.
- **The number of points on the home screen has not changed**: the home screen counts only saved points. Go back to the map and tap **Save**.
- **The dip direction does not match the compass**: GeoCrew's dip direction is from true north; a geological compass reads magnetic north directly. They differ by the local magnetic declination. If your compass is already set for the declination, the two should be close. If they are still far apart, move away from iron and magnets, calibrate with a figure of eight, and measure again. If the phone case has a magnet (a magnetic mount, a cover with a magnetic clasp), take it off first.
- **A coordinate cannot be converted into the layer's coordinate system**: if the layer is in a projected coordinate system and the position is too far from its zone, you see **This position doesn't convert into the layer's coordinate system**.

## Why it works this way

- Dip directions are stored from true north: most maps and other people's data use true north. Stored from magnetic north, they would no longer match in another place, or a few years later (the declination slowly changes).
- The reading is averaged over the last 0.8 seconds and changes colour only when steady: a phone's sensor readings shake all the time. Averaging and waiting for them to settle makes what is recorded reliable.
