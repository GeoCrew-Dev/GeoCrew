# 14. The web console

> Status: experimental; not used by a real team yet.

Look at the team's data in a browser on a computer: a leader who stays behind sees what everyone has collected and where they are. Only team projects have it. How to sign in is in chapter 9, under "Looking at team data on a computer".

For now the web page can only look, not change. Photos, conflicts and chat still have to be looked at on the phone.

## Map and layers

- When it opens, the map goes to the team's data. A point or two recorded far away (saved without a fix as 0°, 0°, say) does not make the map zoom far out.
- On the left (at the top of a narrow window) are the layers; untick one to hide it. The number beside it says how many rows it has.
- What teammates sync up shows by itself, without reloading. A feature that just came in is bright yellow for 10 seconds.
- Click a feature on the map to see each of its fields and who collected it.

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

Click **Table** beside a layer to list its rows under the map. Click a row and the map goes there; a row without a position leaves the map where it is. The last column is **Collected by**.

## Members

A green dot before a name means online. Teammates who share their position (chapter 9, "Sharing positions") are on the map with their names; without a new position for 5 minutes they turn grey.

## When you are done

Click **Sign out**. The web page keeps none of the team's data on the computer, but until you sign out, anyone who opens the same address there is signed in as you.
