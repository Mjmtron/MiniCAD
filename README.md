# MiniCAD (Android, Kotlin) - AutoCAD-style 2D drafting

Open the folder in Android Studio (Hedgehog+), let Gradle sync, Run.
Pure Android framework + Kotlin, no third-party dependencies. minSdk 29 / targetSdk 34.

## Same workflow on phone, tablet, Chromebook, DeX
| Action            | Mouse + keyboard                     | Touch                               |
|-------------------|--------------------------------------|-------------------------------------|
| Aim / hover       | move mouse                           | drag - crosshair follows finger     |
| Pick a point      | left click                           | lift finger                         |
| Enter / repeat    | Enter, Space, right-click            | Enter button                        |
| Cancel            | Esc                                  | Esc button                          |
| Pan               | middle-drag                          | two fingers (or Pan button, P)      |
| Zoom              | wheel                                | pinch (or ZE = zoom extents)        |
| Window select     | drag left->right (blue, enclosed)    | same                                |
| Crossing select   | drag right->left (green, touching)   | same                                |
| Shift+click       | remove from selection                | tap a selected object to deselect   |
| Type values       | just type (goes to command line)     | tap the command field               |

Every ribbon button shows its keyboard alias underneath (L, PL, REC, C, A, M, CO, RO, SC, MI, O, TR, EX, F, CHA, S, AR, X, BR, J, LEN, DLI, DAL, E, LA, LAYISO, LAYUNISO, P, ZE, U).
Status bar toggles show their function keys: F3 OSNAP (hold = choose modes), F7 GRID, F8 ORTHO, F9 SNAP, F10 POLAR (chip = increment), F11 OTRACK, F12 DYN.
**Undo (↶) / Redo (↷)** buttons are pinned at the left of the ribbon (always visible, 48 dp, greyed out when nothing to undo/redo). Ctrl+Z undo, Ctrl+Y redo, `U`/`UNDO`/`REDO` on the command line. Inside a running command Undo steps back (LINE/PLINE) or cancels it; it never also undoes the previous finished operation.
 Ctrl+A select all, Ctrl+S save DXF, Delete erases the selection.

## Touch aiming (finger never hides the snap point)
- While a command is placing a point, the crosshair floats **64 dp above your fingertip** (dashed leader line + ring show where your finger is). Near the bottom edge the offset shrinks so every pixel stays reachable.
- A **magnifier loupe** (2.5x) appears in the top corner away from your hand and always shows the snap marker + its name (Endpoint, Midpoint ...). Border turns yellow when a snap is locked.
- Snap markers are larger on touch, snap range is 22 dp (12 dp with a mouse), and you feel a small **haptic tick** each time a new snap point locks.
- Status bar **AIM** toggles the offset off if you prefer the crosshair directly under the finger.

## Object snap tracking (OTRACK)
- **Acquire:** hold on an Endpoint/Midpoint/Center/Quadrant/Intersection snap. A ring fills (about 0.5 s), you feel a buzz, and a teal `+` stays on the point. Finger jitter no longer restarts the hold.
- **Release:** hold on an acquired point again to remove it (up to 7 points; all clear when the command ends).
- **Track lines:** move near a horizontal/vertical (or every polar angle when POLAR is on) line through an acquired point; two lines snap to their intersection.
- **Works with ORTHO now:** the ortho line from the last point snaps where it crosses an acquired point's tracking line.
- **Readout:** tooltip shows `Track: distance < angle` from the acquired point.
- **Type a distance:** while a single tracking path is showing, type a number + Enter to place the point that far from the acquired point along the path (negative = opposite way).

## Precision input
- OSNAP: endpoint, midpoint, centre, quadrant, intersection, node (points), perpendicular (not on ellipses), nearest (yellow markers + tooltip)
- OTRACK: hover ~0.5 s on a snap point to acquire it (+), then align horizontally / vertically / at polar angles; two lines give an intersection
- POLAR: 5 / 10 / 15 / 22.5 / 30 / 45 / 90 degree increments, ORTHO, grid snap
- Dynamic input, exactly like AutoCAD: after the first point the tooltip shows editable **Length** and **Angle** fields
  (Rectangle: **Width** / **Height**). Type the length, press **Tab** (or the on-screen "Tab" button) to lock it and jump to Angle,
  type the angle, press **Enter**. The line previews live while you type. Tab on an empty field skips it; clear a locked field + Tab unlocks it.
  Typing only a length = direct distance along the cursor direction; only an angle = direction locked, length from the cursor.
  Also accepted: `10<45` `<30` `5,3` (relative when DYN on) `@5,3` `#5,3` (absolute).

## Tools
Draw: Line, Polyline, Rectangle, Circle (radius/diameter), Arc (3-point), Point, Ray, Xline, Ellipse, Hatch, Spline
Modify: Erase, Move, Copy, Rotate, Scale (factor or reference), Mirror, Offset, Trim, Extend (Trim<->Extend option), Fillet, Chamfer, Stretch, Array (rectangular / polar), Explode, Break, Join, Lengthen
Annotate: Dimension Linear (H/V auto or forced) and Aligned
Grips: select objects, drag a blue grip (or click grip, click target). Dimension grips: A, B, dimension-line position, text position -> reposition a dimension by dragging.
Polylines are exploded automatically when Trim/Extend/Fillet/Chamfer/Break need a single segment.
Fillet works between any two of line / arc / circle / polyline segment (circles are never trimmed); type `T` at the FILLET prompt to toggle Trim / No-trim. Nothing in the drawing changes until the second object is picked, so Esc or a failed fillet leaves it untouched.
Fillet/Chamfer radius: tap a preset chip (`r=2 r=5 r=10 r=20`), or tap **Radius** (keyboard opens) and type a value, or just type `10` / `R10` / `r=10` at the prompt (Chamfer: `5` or `5,8`). You can also change it between the first and second pick; the preview updates. The radius is kept for the next fillet. After the first line is picked it turns yellow and a live preview of the corner follows your aim point; lift to confirm.

## Layers (Layer Properties Manager: LA)
Name, On/Off, Freeze/Thaw, Lock/Unlock, Colour (ACI), Linetype (Continuous, Dashed, Hidden, Center, Phantom), Lineweight (LWT toggle), New / Rename / Delete.
Rules like AutoCAD: layer 0 can't be deleted/renamed, current layer can't be frozen/deleted, layers holding objects can't be deleted,
locked layers are visible/snappable/usable as cutting edges but can't be edited, off/frozen layers are hidden and not snappable.
The layer dropdown changes the current layer, or moves the selected objects to that layer.
LAYISO / LAYUNISO isolate / restore layers.

## Files (open / save from device storage)
- **Open** (Ctrl+O) uses the system file picker: any folder, Downloads, SD card, Drive, USB.
  "Open with MiniCAD" also works from a file manager / share sheet for `.dxf` files.
- **Save** (Ctrl+S) opens the system "Save as" picker (suggests the opened file's name, `.dxf`). **New** = Ctrl+N. A warning appears before unsaved work is replaced.
- Format: ASCII DXF (R12 style). Reads LINE, CIRCLE, ARC, LWPOLYLINE, POLYLINE and the LAYER table (colour, linetype, on/frozen/locked); layers used but undefined are created.
  Unsupported entities (blocks/INSERT, TEXT, HATCH, SPLINE, ...) are skipped and listed in the command line; arc segments of polylines are straightened. Binary DXF is not supported.
- Dimensions saved by MiniCAD re-open as real, editable dimensions (a DXF comment carries their data; other CAD programs show lines + arrowheads + text).

## Code map
Model.kt (shapes, layers, undo) - Geometry.kt (intersections, dimensions) - Modify.kt (trim/extend/fillet/offset/...) -
Snap.kt (OSNAP) - DxfReader.kt (open) - Engine.kt (input resolution, tracking, selection, grips) - Commands.kt - CadView.kt (canvas/mouse/touch) - MainActivity.kt (UI) - Dxf.kt
Engine/Commands/Modify are plain Kotlin (no Android imports) and were unit-tested headlessly.


## Tests
`./run_tests.sh` compiles the Android-free core with `kotlinc` and runs `tests/Tests.kt` (no JUnit needed). See `AUDIT.md` for status.


## Object properties (colour / linetype / lineweight / linetype scale)
Every object has optional overrides; the default is BYLAYER, resolved when drawing, so changing a layer updates every object that inherits from it.

| Command | Alias | What it does |
|---|---|---|
| `CHPROP` | - | Select objects, then `C`olor (1-255, BYLAYER), `LA`yer, `LT`ype, `S` (ltScale), `LW`eight (mm, snapped to standard values; BYLAYER). Whole command = one undo step. Objects on locked/hidden layers are not changed. |
| `MATCHPROP` | `MA` | Pick a source, then destinations: layer and all properties are copied. |
| `LTSCALE` | `LTS` | Global linetype scale (undoable). |
| `CELTSCALE` | - | Linetype scale given to newly drawn objects (existing objects unchanged). |

Linetypes: Continuous, Dashed, Hidden, Center, Phantom, DashDot, Dot, Divide, Border. Final dash length = base pattern x LTSCALE x object scale. DXF: entity colour (62), linetype (6), scale (48), lineweight (370), layer lineweight (370), `$LTSCALE`, `$CELTSCALE` are written and read; unknown linetype names are reported on import and shown continuous.


## Top bar (mobile layout)
- **Row 1, always visible:** Undo, Redo, current layer (tap = switch layer), Pan, Fit (zoom extents), and a ⋮ menu (New / Open / Save DXF, layer manager, isolate / unisolate).
- **Row 2, tabs:** Draw, Modify, Edit, Dim, Props. Tap the selected tab again to collapse the tool strip (handy in landscape, where it starts collapsed).
- **Row 3, tools of the selected tab** (48 dp tall). Starting a command by typing (e.g. `TR`) switches to its tab and highlights the tool.
  - Draw: Line, Polyline, Rect, Polygon, Circle, Arc. Modify: Move, Copy, Rotate, Scale, Mirror, Offset, Array, Stretch, Erase.
  - Edit: Trim, Extend, Fillet, Chamfer, Break, Join, Lengthen, Explode, PEdit. Annot: Text, MText, Edit text, Linear, Aligned, Radius, Diameter, Angular, Center, Dim style. Select: Select, QSelect, Similar, Change (CHPROP), Match, LT Scale (layer tools are in the layer chip and the ⋮ menu). Info: Distance, Area, ID, List.

## ARRAY
`AR` (or the Array tool) -> select objects -> `R` / `P` (or the Rectangular / Polar chips).
- Rectangular: rows, columns, row spacing, column spacing (negative = down / left).
- Polar: centre (click or type `x,y`), items (including the original), angle to fill (+ CCW, - CW; 360 = full circle), rotate items Yes/No.
- A live preview of the finished array is drawn as you answer; after the last question Enter accepts, Esc cancels. At the preview you can re-edit any value by name or chip (Rows, Columns, RowSp, ColSp / Center, Items, Angle, Rotate). One undo step. Limit 10,000 items; zero spacing and invalid counts are rejected without changing the drawing.


## CHAMFER
`CHA` -> `D`istance (d1, d2), `A`ngle (length on the first line, then the angle from the first line) or `T`rim (toggle; shared with FILLET like AutoCAD's TRIMMODE). With 45 on a right-angle corner both distances are equal. Lines that do not reach the corner are extended; distances of 0 join the lines at the corner. Errors name the problem ("first distance is longer than the first line allows", "lines are parallel", "angle too large for this corner"). Like AutoCAD, CHAMFER works on lines and polyline segments only (not arcs or circles).

## Typed numbers
Everything you type as a number is parsed strictly: `nan`, `Infinity`, `1e999`, `0x10`, `5f`/`5d` are rejected instead of reaching a command.

## OFFSET
Distance must be positive and finite. **Polylines with arc segments are supported**: lines shift sideways, arcs keep their centre and grow or shrink by the distance (an arc whose radius would reach zero refuses the whole offset). Line/line corners are mitred as before; at an inside corner that involves an arc the two offset curves are intersected; an outside corner that involves an arc is closed with a round arc of the offset radius about the original vertex; tangent joints stay tangent. A polyline offset is refused ("would collapse, self-intersect or have no size") when a segment flips or vanishes or two segments would cross; self-intersection trimming is not implemented, so such cases are refused rather than producing wrong geometry.


## Measuring (Info tab)
| Command | Alias | Result |
|---|---|---|
| `DIST` | `DI` | Pick two points: distance, angle in the XY plane, delta X / delta Y (shown in the message line). |
| `ID` | - | Pick a point: its X, Y. |
| `AREA` | `AA` | Pick corner points (Enter / Done to finish, `U` removes the last point; live outline shown): area and perimeter. `O` = Object: tap a closed polyline or a circle. |
| `LIST` | `LI`, `LS` | Select objects (or pre-select): type, layer, geometry, length / area, and any property overrides, in a dialog with a Copy button. First 50 objects. |
Measuring never changes the drawing and adds no undo entries. Results use up to 4 decimals (stored geometry is never rounded).

## POLYGON
`POL` -> number of sides (3-1024, remembered) -> centre (or `E`dge) -> `I`nscribed / `C`ircumscribed (remembered) -> tap or type the radius. Inscribed: the tapped point is a corner; circumscribed: it is the middle of an edge. The tapped direction sets the rotation. Edge option: two points; the polygon is built to the left of the first -> second point (like AutoCAD). The result is a closed polyline on the current layer with the current CELTSCALE; live preview while aiming; one undo step.


## Units (`UN` / `UNITS`, also in the ⋮ menu)
Prompts: length format -> length precision -> angle format -> angle precision -> drawing units. Enter keeps the value in `<>`, `Done` applies early, Esc discards. Applying is one undo step and the settings are saved in the DXF header (`$LUNITS`, `$LUPREC`, `$AUNITS`, `$AUPREC`, `$INSUNITS`).

| Setting | Options | Shows (62.5 units) |
|---|---|---|
| Decimal (default, precision 4) | 0-8 places | `62.5` |
| Engineering | decimal inches | `5'-2.5"` |
| Architectural | fractions down to 1/2^precision | `5'-2 1/2"` |
| Fractional | fractions down to 1/2^precision | `62 1/2` |
| Angles | Degrees / Deg-min-sec / Radians, 0-8 places | `53.13°`, `53°07'48"`, `0.9273r` |

- **Typing:** lengths and angles you type are read in the same format. Architectural / engineering / fractional: a plain number is inches; `5'`, `5'-2 1/2"`, `5'2.5`, `1/2`, `3-1/4"` all work (also in `x,y`, `@len<angle`, dynamic input, and the radius / distance / spacing prompts). Angles accept `45`, `45.5`, `0.785r`, `45d30'15"`. Scale factors, counts and lineweights are plain numbers.
- **Display only:** formats and precision never change stored geometry. A radius typed as `2 1/3"` is stored exactly (2.3333...) and displayed as `2 5/16"` at 1/16 precision.
- Prompts, dynamic-input labels, status-bar coordinates, dimension text, DIST / AREA / LIST output and error messages all follow the units.


## Text
| Command | Alias | What it does |
|---|---|---|
| `TEXT` | `DT` | Start point (or `J`ustify: Left / Center / Right) -> height -> rotation -> type the text. One line. |
| `MTEXT` | `T`, `MT` | Same prompts; then one line per Enter, an empty Enter finishes. One object with several lines. |
| `DDEDIT` | `ED` | Tap a text object, then type its new contents (line by line for multi-line text). |

- Height and justification are remembered. Height / rotation can be typed (in the drawing units) or tapped. A live preview follows the cursor.
- Typed text is never interpreted as a command or coordinate while the "Enter text" prompt is active.
- Tap anywhere inside the text box to select it; window / crossing selection use the box. Text snaps at its insertion point (INS). MOVE, COPY, ROTATE, SCALE, STRETCH, ARRAY, ERASE, MATCHPROP, CHPROP, LIST and grips (move + rotate) work on text; mirrored text keeps its orientation (like AutoCAD MIRRTEXT = 0). TRIM / EXTEND / FILLET / CHAMFER / OFFSET refuse text with a message.
- Text is drawn in a monospace font so the selection box matches what you see. No fonts, bold / italic or colour runs; no word wrap.
- DXF: single-line text is written as `TEXT` and multi-line as `MTEXT`; `°`, `±` and `⌀` are written as `%%d`, `%%p`, `%%c`. Import understands TEXT (justification, rotation), MTEXT (attachment point, rotation, `\P`, font / height / colour codes removed, stacked fractions, `\U+xxxx`, continuation chunks) and `%%` codes. Text style, width factor, oblique angle, aligned / fit justification and word wrap are reported on import (the text itself is kept).


## ARC methods (`A`)
The same prompt flow as AutoCAD; the options also appear as chips.
| Start with | then | Method |
|---|---|---|
| tap start | tap a second point, tap the end | 3 points |
| tap start | `C`enter -> end point | Start, Center, End (counter-clockwise; the end point only gives the final direction) |
| | ... -> `A`ngle | Start, Center, Angle (+ counter-clockwise, - clockwise) |
| | ... -> `L`ength | Start, Center, chord Length (negative = major arc) |
| tap start | `E`nd -> `A`ngle | Start, End, Angle (+ counter-clockwise, - clockwise) |
| | ... -> `D`irection | Start, End, Direction (type an angle or tap a point: tangent direction at the start) |
| | ... -> `R`adius | Start, End, Radius (negative = major arc) |
| | ... -> tap the centre | Start, End, Center |
| `C` first | centre -> start -> end / `A` / `L` | Center, Start, End / Angle / Length |
Typed values follow the drawing units; impossible input (end on the start ray, chord longer than the diameter, radius smaller than half the chord, direction along the chord, angle 0 or 360) gives a message, keeps the command waiting and never creates geometry. Live preview while aiming. One undo step.


## Dimensions
| Command | Alias | What it does |
|---|---|---|
| `DIMLINEAR` / `DIMALIGNED` | `DLI` / `DAL` | unchanged |
| `DIMRADIUS` | `DRA`, `DIMRAD` | Tap an arc or circle, then the text location: outside the circle = leader with an arrow on the circle, inside = line along the radius. Text `R5`. |
| `DIMDIAMETER` | `DDI`, `DIMDIA` | Same; inside = a line across the whole circle with two arrows, outside = leader to the nearer end. Text `Ø10`. |
| `DIMANGULAR` | `DAN`, `DIMANG` | Tap two lines (the tapped halves define the rays), or an arc (its included angle), or a circle (then a second point on it), or `V`ertex (vertex + two points); then the arc location. The dimension arc is the one between the two rays that contains your tap, so tapping the outer side gives the reflex angle (e.g. 270°). Text uses the drawing's angle format. |
| `DIMCENTER` | `DCE` | Centre mark (two crossing lines, sized by the arrow size) on an arc or circle. Plain lines, not a dimension. |
| `DIMSTYLE` | `D`, `DST` | Text height, arrow size, extension-line gap, extension-line overshoot, overall scale. Enter keeps a value, `Done` applies early, Esc discards, one undo step. Typed in the drawing's units. |
| `DDEDIT` | `ED` | Now also edits a dimension's text: `<>` stands for the measurement (`<> TYP` -> `R5 TYP`), `<>` alone restores it. |
- Everything (text height, arrows, extension lines, centre marks) is multiplied by the overall scale, so one number resizes all dimensions; sizes are in drawing units, so dimensions zoom with the drawing like any other geometry.
- Measurements follow the drawing units (feet-inches, fractions, d-m-s angles).
- Grips: vertex, both points, arc location, text, and (angular) the second ray point. Moving, copying, rotating, scaling, mirroring and stretching keep kind, override and properties.
- DXF: the style is stored in the header (`$DIMTXT`, `$DIMASZ`, `$DIMEXO`, `$DIMEXE`, `$DIMSCALE`). Each dimension is written as plain `LINE` / `ARC` / `SOLID` / `TEXT` entities (so every CAD app shows it) plus a `MINICAD-DIM2` comment that lets MiniCAD re-open it as an editable dimension (kind, points, override, text position, properties). Other CAD apps see ordinary geometry, not `DIMENSION` entities.


## Selection
**While a command asks "Select objects"** (and in `SELECT`), tap, drag a window (left to right = objects fully inside) or a crossing (right to left = anything touched), or use these options (typed, or the chips under the prompt):
| Option | Alias | Does |
|---|---|---|
| All | `ALL` | every visible, unlocked object |
| Previous | `P` | the selection of the last command (objects that no longer exist are skipped) |
| Last | `L` | the most recently created visible, unlocked object |
| Fence | `F` | tap points along a line (yellow, dashed); Enter / Done selects everything the line crosses; Esc cancels only the fence |
| Remove | `R` | taps, windows, fence, All, Previous and Last now take objects OUT of the selection; tap Add (`A`) to switch back |
- **Overlapping objects:** tapping the same spot again steps through them (the message says "2 of 3"); objects you had selected before are never dropped by cycling.
- Hidden, frozen and locked-layer objects are never selected by any of these.

| Command | Alias | Does |
|---|---|---|
| `SELECT` | `SEL` | Build a selection with all of the above; Enter keeps it selected for the NEXT command (pick-first), Esc discards it. |
| `QSELECT` | `QSE` | Filter by object type (All / Line / Circle / Arc / Polyline / Text / Dimension), layer, colour and linetype (colour and linetype as displayed, i.e. after BYLAYER), then Replace / Add to / Remove from the current selection. Enter = Any / keep. |
| `SELECTSIMILAR` | `SSM` | Select an object (or pre-select several), choose Type / Layer / All, Enter. Type = same kind; Layer = + same layer; All = + same colour, linetype, lineweight and linetype scale. The mode is remembered. |
Selections made by `SELECT`, `QSELECT` and `SELECTSIMILAR` stay selected, so the next command (MOVE, ERASE, CHPROP, ...) uses them without asking.


## Polylines with arcs
A polyline segment can be an arc. It is stored AutoCAD-style as a *bulge* per vertex: `tan(sweep / 4)` of the segment that starts there (0 = straight, + = counter-clockwise, - = clockwise, 1 = semicircle).

**`PLINE` (`PL`)** - tap points for straight segments. Type `A` (or tap the Arc chip) for arc mode: the next tapped point ends an arc that is **tangent to the previous segment** (an arc as the very first segment starts heading east). Arc options, typed or as chips:
| Option | Meaning |
|---|---|
| `A`ngle | included angle, then the end point (+ counter-clockwise, - clockwise) |
| `CE`nter | tap the centre, then the end point (counter-clockwise) |
| `D`irection | tangent direction at the start: tap a point or type an angle, then the end point |
| `R`adius | radius, then the end point (negative = the major arc) |
| `S`econd point | tap a second point on the arc, then the end point (3-point arc) |
| `L`ine | back to straight segments |
| `CL`ose | close the polyline with an arc (needs 3+ points); in line mode `C` closes with a line |
| `U`ndo | removes the last segment (inside an option: cancels the option) |
Impossible arcs (end straight ahead along the tangent, collinear points, angle 0, radius 0) give a message and add nothing. Esc / Enter keep what has been drawn. The whole polyline is one undo step.

**`PEDIT` (`PE`)** - tap a polyline (or a line / arc to turn it into one: Yes / No), then `C`lose / `O`pen, `J`oin, `R`everse, `U`ndo, Enter. Identity, layer and properties are kept; the session is one undo step. **Join** takes lines, arcs and open polylines tapped one by one (tap again to deselect), Enter / Done; only objects that touch the ends are joined.

**Everything else works on arc segments:** selection / window / fence / grips (an extra grip at the middle of every arc segment reshapes it), MOVE / COPY / ROTATE / SCALE / MIRROR (mirroring flips the arcs) / STRETCH / ARRAY, EXPLODE (real lines and arcs), TRIM / EXTEND / BREAK / FILLET (the touched segment becomes a real arc), LIST / AREA (length and area include the arcs), and **JOIN** (lines + arcs + polylines become one polyline keeping the arcs; two semicircles become a closed 2-vertex polyline). DXF: bulges are written as group 42 on each vertex (12 decimals) and read from `POLYLINE` / `VERTEX` and `LWPOLYLINE`; they are no longer straightened on import. OFFSET works on arc segments (see OFFSET). CHAMFER only works between straight segments, as in AutoCAD (which chamfers lines, polylines, rays and xlines, and in a polyline only where two straight segments meet); an arc segment is refused with a message.

## Points, rays and construction lines
- **POINT** (`PO`): every tap places a point (shown as a small cross in a circle; snap to it with the **Node** osnap). `U` removes the last one, Enter / Esc finishes.
- **RAY** (`RAY`): a start point, then any number of through points; each makes a ray from the start. `U` steps back.
- **XLINE** (`XL`): a point then through points, or the options **Hor**, **Ver**, **Ang** (type the angle, then tap points) and **Bisect** (vertex, a point on each side; exactly opposite sides are refused). `U` steps back. For a parallel construction line use OFFSET on an existing one.
- They snap and intersect like any other object (a ray's start is its Endpoint; an xline has no endpoint or midpoint). MOVE / COPY / ROTATE / SCALE / MIRROR / ARRAY / STRETCH / ERASE / OFFSET / MATCHPROP / CHPROP / LIST / QSELECT work on them; TRIM and EXTEND use them as cutting edges / boundaries but refuse to trim or extend them; FILLET / CHAMFER / BREAK / JOIN / LENGTHEN do not accept them.
- Unbounded objects are ignored by zoom extents (only the start / base point counts) and are never inside a selection window (a crossing window or a tap selects them). Each has one grip, at its start / base point; change the direction with ROTATE.
- DXF: written and read as `POINT`, `RAY` and `XLINE` (direction as a unit vector, group 11). Drawings with RAY or XLINE are saved as R2000 (see DXF files below).

## Ellipses
- **ELLIPSE** (`EL`): tap the two ends of one axis, then tap a point (its distance from the axis becomes the other radius) or type the distance. Options: **Center** (centre, axis end, other radius) and **Rotation** (type 0 to 89.9 degrees; ratio = cos). A second radius longer than the first axis makes that axis the minor one, as in AutoCAD. `U` steps back.
- Elliptical arcs are made by TRIMming an ellipse (the arc keeps its parameter range, so it can be mirrored, rotated, scaled and saved without drift).
- Snaps: centre, quadrants (the four axis ends), arc ends and midpoint, intersection, nearest. Not offered: perpendicular.
- Grips: centre, major-axis end (changes the major axis, ratio kept), minor-axis end (changes the ratio), and for arcs the two ends.
- MOVE / COPY / ROTATE / SCALE / MIRROR / ARRAY / STRETCH / ERASE / LIST / QSELECT (`EL`) work. TRIM works on ellipses and uses them as cutting edges; EXTEND refuses to extend them (they still work as boundaries); OFFSET refuses (the offset of an ellipse is not an ellipse); FILLET / CHAMFER / BREAK / JOIN / LENGTHEN do not accept them.
- LIST shows centre, radii, ratio, axis angle, ends of an arc, circumference or arc length and (full ellipse) area. Lengths are exact to display precision (numerical integration).
- DXF: written and read as `ELLIPSE` (centre, major-axis end relative to the centre, ratio, start and end parameter). Drawings with an ellipse are saved as R2000 (see DXF files below).

## Hatches
- **HATCH** (`H`): tap inside a closed area. The boundary is found from every line, arc, circle, ellipse and polyline in the drawing (visible layers): they are cut at all crossings, the closed area around the tap is walked, and closed shapes lying wholly inside it become holes (islands). The loop is a polygon approximation (arcs flattened to about 1e-4 of their radius). Overlapping and T-junction lines are handled; a gap in the outline gives "not enclosed".
- **Select** option: tap circles, ellipses and closed polylines (rectangles, polygons, polylines with arcs), then Enter: one hatch from all chosen objects. Circles and polylines keep exact arcs. **Pick** goes back to tapping areas.
- Patterns: **Solid** (drawn semi-transparent so the drawing stays visible), **Lines**, **Cross** (lines plus their perpendicular). **Angle** and **Spacing** (distance between lines, in drawing units) are typed after choosing the option; Pattern, Angle and Spacing stay for the next hatch. Pattern lines are anchored at the origin so neighbouring hatches line up; when the pattern is denser than 3 pixels it is drawn as a tint, and above 20000 lines the hatch is refused with a message. `U` steps back.
- A hatch is **not associative**: it is a copy of the boundary, changing the outline later does not change it. Fill rule is even-odd; only the first nesting level becomes islands (an object inside an island is not hatched again).
- MOVE / COPY / ROTATE / SCALE / MIRROR / ARRAY / ERASE / STRETCH (vertices in the window move) / LIST (pattern, angle, spacing, loops, area, perimeter) / QSELECT (`HA`) work, and the pattern moves rigidly with the boundary. One grip at the centre moves the whole hatch. OFFSET, TRIM and EXTEND refuse. A hatch gives no snaps and is no cutting edge. Selecting by tap: anywhere inside picks the hatch, but an object within the tap tolerance wins (tap again to cycle).
- DXF: written as `HATCH` (polyline boundary paths with bulges, pattern as user-defined type with the angle, spacing and a definition line per family). Read: polyline paths and line / circular-arc edge paths (stored in either direction, clockwise or counter-clockwise arcs, full circles); a hatch with an ellipse or spline edge is skipped with a message. A predefined or custom pattern from another program is reduced to its first line family (CROSS if the second is perpendicular); dash patterns are drawn as continuous lines. Drawings with a hatch are saved as R2000 (see DXF files below).

## Splines
- **SPLINE** (`SPL`): tap points, then Enter. **Fit** (default): a cubic curve that passes exactly through every tapped point (chord-length parametrisation; with 2 points a straight line, with 3 a quadratic). **CV**: the tapped points are the control vertices of a clamped uniform cubic B-spline. `U` removes the last point. Up to 400 fit points.
- A spline is stored as a real B-spline / NURBS (degree, control points, optional weights, knots) so splines from other programs, including rational ones such as exact circles, are kept exact; the curve is evaluated exactly (de Boor), not as a polyline. A fit spline also remembers its fit points.
- Grips: the fit points (or the control points of a CV spline). Dragging a fit point re-interpolates through the new position with MiniCAD's own parametrisation (not AutoCAD's), so a spline imported from AutoCAD may change slightly shape when a fit point is edited.
- Snaps: endpoints, nearest, intersection (with lines, circles, arcs, ellipses and other splines, found on the true curve, not on the flattened display polyline); no midpoint, no perpendicular. A spline is a cutting edge / boundary for TRIM and EXTEND of other objects, and a closed one can bound a hatch. MOVE / COPY / ROTATE / SCALE / MIRROR / ARRAY / STRETCH (points inside the window move) / LIST / QSELECT (`SPL`) work. **TRIM** a spline against other objects (the picked part between two cuts, or from the cut to the end, is removed; the remaining pieces are exact splines made by knot insertion, so they stay exactly on the original curve, rational ones included; a trimmed spline loses its fit points and becomes a control-vertex spline). **BREAK** works the same way. **OFFSET** gives an interpolating spline through points sampled on the exact offset curve (denser at bends), accepted only when it stays within 1e-4 of the offset distance everywhere; it is an approximation, like AutoCAD's. It is refused when the offset would fold over itself (distance larger than the local radius of curvature) or when a bend is too tight to follow with at most 300 points. Closed splines cannot be trimmed, broken or offset yet. EXTEND refuses a spline target (splines still work as boundaries). JOIN, LENGTHEN, FILLET and CHAMFER do not accept splines.
- DXF: written and read as `SPLINE` (degree, knots, weights, control points, fit points). A spline given only by fit points is interpolated on import; broken records (wrong knot count, decreasing knots, bad weights, NaN) are skipped with a message. Drawings with a spline are saved as R2000 (see DXF files below).

## DXF files
- **Two flavours, chosen automatically.** A drawing made only of lines, circles, arcs, polylines, points, single-line text and dimensions is saved as plain **R12** (`AC1009`): the smallest file, readable by practically everything. As soon as it contains something R12 does not have (a ray, xline, ellipse, hatch, spline, or multi-line text) it is saved as **R2000** (`AC1015`): handles on every record, owners, the subclass markers (`AcDbEntity`, `AcDbLine` ...), the nine standard tables, the model / paper space block records, a BLOCKS and an OBJECTS section, and LWPOLYLINE instead of POLYLINE / VERTEX. The file keeps its layers, colours, linetypes, lineweights and header settings in both flavours.
- Reading accepts both, plus files written by other programs (R12 to R2000-style structure); only the ENTITIES and TABLES (layers) contents are used, blocks and objects are ignored.

