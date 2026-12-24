# 14. The web console

> Status: experimental; not used by a real team yet.

Look at the team's data in a browser on a computer: a leader who stays behind sees what everyone has collected and where they are. Only team projects have it. How to sign in is in chapter 9, under "Looking at team data on a computer".

The web page shows the data, has the chat and gives out tasks, but cannot change data yet. Photos and conflicts still have to be looked at on the phone.

## Map and layers

- When it opens, the map goes to the team's data. A point or two recorded far away (saved without a fix as 0°, 0°, say) does not make the map zoom far out.
- On the left (at the top of a narrow window) are the layers; untick one to hide it. The number beside it says how many rows it has.
- What teammates sync up shows by itself, without reloading. A feature that just came in is bright yellow for 10 seconds.
- Click a feature on the map: it is ringed, and each of its fields and who collected it are listed. Click an empty place to put them away.

### Colours and labels

The web page draws each layer in the style set on the phone (chapter 6, "Style"), and follows when the leader changes it:

- One colour, by category, by class and by rules are all the same, and so are the points' shapes and sizes, the widths of lines and the fill of areas.
- Labels use the same field and run along lines; where they crowd, only some show until you zoom in.
- Attitude symbols are drawn too, and turn with the map.
- A layer set to show only when zoomed in does so here as well, and says **Shows when zoomed in** under its name.
- Areas are at the bottom, lines in the middle, points on top; within each, the layer higher in the list is on top.

For a layer coloured by something, click **>** beside its name to see what each colour means. Small text under a rule:

- **Cannot be used: a field in it is gone, or was renamed**: the phone cannot use it either; change it in the style on the phone.
- **The web page cannot work this one out**: its condition uses something only the phone can work out, such as date functions or `fid`. Its features have another colour on the web page; go by the phone.

A layer nobody has set a style for gets a colour here by the order the layers were made, which may differ from the one on your phone; set a colour on the phone and it is the same everywhere. A layer's opacity, its filter and the groups are each phone's own, and the web page does not follow them.

### Layers in projected coordinate systems

Layers in metres are converted for the map and lie in the same place as on the phone. It knows:

- the Gauss-Krüger systems of CGCS2000, Xian 1980, Beijing 1954 and New Beijing, 3° and 6° zones, with or without the zone in front of the easting;
- WGS 84 UTM, Web Mercator, and the grids of Hong Kong 1980 and Taiwan's TWD97;
- your own systems: with a central meridian of their own, or with seven parameters.

Without seven parameters, longitudes and latitudes on Xian 1980 and Beijing 1954 are used as if they were CGCS2000, as on the phone; they can be some tens of metres to over a hundred metres off.

Small text under a layer:

- **Its coordinate system is not known here, so the map leaves it out; the phone shows it**: it is none of the above. Its table still opens.
- **Rows are not on the earth, so the map leaves them out: their coordinates are probably wrong**: for example metres in a layer in degrees. Find them in the phone's table and correct them, or import again with the right coordinate system.

## Table

Click **Table** beside a layer to list its rows under the map; the last two columns are **Collected by** and **Collected at**. Choose another layer at the top left. Tens of thousands of rows, or a hundred thousand, scroll as well.

- **See it on the map**: click a row; its feature is ringed and the map goes there. A row without a position leaves the map where it is. Double-click a row, or press Enter on it, to open all its fields.
- **Choose several**: hold Shift and click another row to choose all between them, and the map zooms to show them; hold Ctrl (⌘ on a Mac) to add or take away one at a time.
- **With the keyboard**: click the table, then use ↑ ↓, PageUp, PageDown, Home and End.
- **Sort**: click a column's name for smallest first, again for largest first, a third time for no order. Hold Shift and click another column to sort by it too; the 1 and 2 beside the names say which counts first. Empty ones always come last.
- **Search**: type in **Search this table**; rows with the text in any column stay. With several words, a row needs them all.
- **Filter a column**: click the funnel beside its name. For numbers give the least and the most; for text, what it contains, or tick some of its values; or **Only the empty ones**.
- After a search or a filter, tick **Only these on the map** and the map shows of this layer only what the table does. **Clear** goes back to all, and so does closing the table.

## By person and by time

Click **Filter** on the left:

- click names to see only what those people collected;
- click **Today**, **Yesterday** or **Last 7 days**, or **Choose days** for a first and a last day.

The map and the tables follow together, and a layer then says "3 of 64". **Show all** ends it. Unticking a layer on the map closes its table as well.

**Collected at** is the earliest time any of the row's fields was filled in; if every field has been changed since, it is the time of a change. Days are those of your computer's time zone.

## When someone calls for help

When a teammate calls for help on the phone, the whole page turns red and says who it is, what they wrote and how long ago, with a sound every two seconds. They are told that you have seen it.

- **Show on map**: the map goes to them. The red **SOS** is where they are, and moves when they send a new position.
- **I am going**, **I cannot go**: tells everyone. Who has answered what is listed below.
- **Close**: puts it aside and stops the sound. Until the call is ended a red strip stays at the top; click it to open the call again.
- **They are safe: end the call**: only the leader has it; make sure they are safe first. The one who called can end it on the phone too.

Browsers let a page make a sound only after something in it was clicked, so click anywhere once after opening it if you are keeping watch. With the computer muted or the page closed, you will not be told.

Calling for help, roll calls and outings cannot be done on the web page yet; use the phone.

## Tasks

Click **Tasks** at the top right. The red number is what was given to you and you have not seen. What tasks are and who can give them is in chapter 9, "Tasks".

On the map, purple flags are for you to do, grey ones are for others, and red ones are past their due time; click a flag to open it. Tasks that are done or cancelled have no flag until you open them from the list.

- **Give one**: click **Give a task**, choose **Point**, **Line** or **Area**, click it out on the map (**Undo last point** takes one back), then **Next**. Write what to do, tick who should do it, fill in a due time if there is one, and click **Send**.
- **Send someone to a feature**: click it on the map, then **Give a task**.
- **See how it goes**: open a task to see for each person **Not seen yet**, **Seen**, **On it** or **Done**, with what they wrote and photographed when they were done. It updates by itself.
- **Change or cancel**: open it and click **Change task** or **Cancel task**; a cancelled one can be brought back with **Bring back**. For another place, cancel it and give a new one.
- **One of yours**: click **On it**, and **Done** when it is, with a word or photos if you like; **Not done yet** takes it back.

## Chat

Click **Chat** at the top right: beside the map (over the whole page in a narrow window) are the lobby, the channels and the direct messages. The red number is what you have not read; the browser's tab shows it too. It is the same chat as on the phone (chapter 10), and what you read in one place counts as read in the other.

- **Send**: type and press Enter; Shift and Enter starts a new line. **@** names a teammate.
- **Files and photos**: click **File**, drag them in, or paste a screenshot, nine to a message at most. Click a photo to see it large.
- **A place**: click **Location**, then a place on the map; it goes with your next message.
- **A feature on the map**: click it on the map, then **Send to chat**.
- **Voice**: click **Voice** and talk, then click again to stop and send, two minutes at most. Click one you received to hear it. The browser has to be allowed to use the microphone; some browsers cannot record a format that phones play, and the page says so.
- **See it on the map**: click a place or a feature in a message and the map goes there.
- **Reply, react, edit, delete**: click **⋯** beside a message. You can edit for 5 minutes after sending; a deleted message is gone for everyone, for good.
- **Direct messages**: click **Message a teammate**. They are kept on the server: whoever runs it can read them.

When a message does not go out, what you wrote stays, with the reason under it; send it again once connected, and it will not come twice. Making and changing channels is still done on the phone.

In a team whose data may not stay on phones (chapter 9), files in the chat have no **Save** on the web page.

Files and voice can be sent only from an address that starts with `https://`; that is the browsers' rule.

## Members

A green dot before a name means online. Teammates who share their position (chapter 9, "Sharing positions") are on the map with their names; without a new position for 5 minutes they turn grey.

## When you are done

Click **Sign out**. The web page keeps none of the team's data on the computer, but until you sign out, anyone who opens the same address there is signed in as you.
