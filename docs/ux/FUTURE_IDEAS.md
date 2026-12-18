# Future ideas

## 3D book opening and closing

Deferred for a separate design and performance study. Use the actual cover, a page
block with thickness, and light and shadows. Open the book from the shelf and fan
through the pages to the saved passage. Reverse the sequence on close. Keep the
transition skippable and independent of position persistence. This is separate
from the interactive fold used while manually turning a text page.

[Offline study](../../tools/book-3d/index.html) with a [sample animated GLB](../../tools/book-3d/BookMT.glb).
Run `npm ci` and `npm run build` in `tools/book-3d` before opening the HTML locally.
The preview uses sample text and 16 flexible groups for 320 pages. Export captures
the selected spread and cover with Open and Close clips. The shelf and camera
belong to the preview. Rebuild the binding with
`sculta eval --strict --scene --out binding.glb binding.sculta` (0.4.6).
