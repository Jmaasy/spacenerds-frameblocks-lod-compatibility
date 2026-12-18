# FramedBlocks LOD Compat

Makes [Distant Horizons](https://modrinth.com/mod/distanthorizons) draw FramedBlocks blocks, and blocks from
FramedBlocks addons such as the SpaceNerds addon, in the camo they wear instead of the bare wooden frame.

- Minecraft 1.20.1, Forge 47.4+
- FramedBlocks 9.4.x
- Distant Horizons 3.3.x (uses `DhApiChunkProcessingEvent`, which exists since DH 2.3.5)

## How it works

DH builds its far terrain from block states only. To DH, a framed block is just `framedblocks:framed_*`, and its
plain texture is the wooden frame. The camo lives in the block entity, which DH never reads.

The mod listens to DH's chunk processing event. For each framed block, it replaces the block DH stores with the
camo block, so the LOD gets the camo's color and opacity. For two-camo blocks it uses the first camo, or the second
if the first is empty.

Block entities can only be read on the game thread. The first framed block DH meets in a chunk triggers one
snapshot of every framed camo in that chunk, taken on the game thread. The rest of the chunk is answered from that
snapshot, which is also kept as a fallback for when DH processes a chunk that is unloading.

## Lattice towers

DH draws every block as a full cube, so a lattice tower from the SpaceNerds addon would turn into a solid column.
The client makes the tower's terrain cubes fully transparent and draws each tower with DH's custom box API instead:

- four corner posts, in the post camo's colour
- a beam on each side at the bottom of every bay, in the brace camo's colour
- the X braces as staircases of small boxes, since DH boxes can't be rotated

Sizes follow the tower's real geometry, so 2×2 and 3×3 towers get thicker posts. Within the vanilla render distance
the frames are switched off, because the real blocks are drawn there.

**On macOS** DH doesn't draw custom boxes at all (it disables its "generic rendering" there, clouds and beacon beams
included). There each tower block is stored in DH's terrain as the stained glass closest in colour to its camo (the
post camo on corner columns, the brace camo elsewhere), which DH draws see-through. This is decided while DH
processes a chunk, the only DH hook that gets real block positions. This needs DH's `transparency` option on
`COMPLETE` (the default).

Far-away chunks aren't loaded, so the client remembers every tower block it has seen, with its camo colours. That
list is updated when a chunk loads or unloads and saved in `<game dir>/fblodcompat/<world or server>/<dimension>/`.
A tower you've never been near only gets its camo colours after you have seen it once.

## Slabs and panels

DH's terrain only knows whole blocks, so slabs and panels would be full cubes. Where DH can draw extra objects
(Windows/Linux), these blocks are left out of DH's terrain and the client draws their real shape (the block's outline,
in every orientation) as boxes in their colour (a framed block's camo):

- vanilla half slabs
- every framed block (FramedBlocks and addons) whose shape isn't a full cube: slabs and panels with all their
  variants (centered, checkered, divided, sliced, edge, corner), slopes (as FramedBlocks' stepped shape), boards,
  stairs and so on. Double variants are full cubes and keep being drawn by DH as their camo.

Boxes that continue along x with the same shape and colour are merged per row. Like the towers, they are remembered
per chunk and saved next to the tower list, and switched off where the real blocks are drawn. On macOS DH can't draw
extra objects, so these blocks stay as DH draws them there (full blocks).

## Limits

- Only chunks that were loaded since the mod was installed get camo colors. Far terrain DH already saved keeps the
  frame look until those chunks are loaded again.
- Install it everywhere DH builds LODs. That means the client, and also the server if the server runs DH and
  sends LODs to players. The mod adds no blocks, so clients and servers don't have to match.

## Building

```bash
JAVA_HOME=$HOME/.sdkman/candidates/java/17.0.20-tem ./gradlew build
```

The jar ends up in `build/libs/`. There's no dev run: DH, like much of the modpack, doesn't run in the dev
environment. Test it in the CurseForge test profile.

## License

MIT, see [LICENSE](LICENSE).
