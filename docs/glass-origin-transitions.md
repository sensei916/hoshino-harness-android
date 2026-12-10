# Origin-preserving transitions

Initial native sample: Glass theme → Settings → Appearance → Motion.
Tap any of the three preview cards. The pane grows from the measured bounds of
that particular card, then closes toward those same bounds. The Original theme
retains its previous options and previews.

This is a draw-only morph in one Compose parent (no activity transition,
screenshot, full-frame shader pass, host-window capture, or layout scaling).
Pointer, Back and screen-reader control remain native. Both directions use
the same geometry function. One closed-form spring preserves position and
velocity when the goal changes while the pane is moving. Reduced Motion uses
the same targets without geometry animation. Tests use exact start/end bounds,
mid-flight Back, close, and reopen.

Design references:
- [Apple Human Interface Guidelines: Motion](https://developer.apple.com/design/human-interface-guidelines/motion)
- [Apple: Enhancing Your App with Fluid Transitions](https://developer.apple.com/documentation/uikit/enhancing-your-app-with-fluid-transitions)

Not yet part of this sample: route-level shared elements, sheet drag-to-close,
and actual popup-window bounds. Popup exit must release focus and pointer
capture before any decorative return begins. Don't infer handset smoothness
or Apple parity from hosted screenshot animation.

## Sidebar sort/filter: native window + no-hit return shell
Both ends are measured in screen coordinates. The popup owns focus and menu
items; they are guarded until the pane is visible. On dismissal, the popup
is removed before the return draws, so the foreground is immediately usable.
Only the fixed sorting options' already measured glyph layouts can be retained
for the first part of the return. They are drawn in the app, with no semantics
or input layer and no session/chat data. An unavailable source falls back to the
prior native transition, and Original and reduced motion bypass the host.

## Plugins: install entry in the actual toolbar
The plus button also uses the measured native popup route, with an explicit
opt-in for its three fixed install labels. The document picker and dialog
actions are unchanged. Hosted native light/dark cases inspect opening and
return coordinates, window-level outside dismissal and repeated use of the
same toolbar button. No plugin name, path, screen pixels or settings are
retained for the closing shell. This is a motion change, not a claim of global
optical refraction.

## Plugin market: index source and installed row
The source chip and each installed row have separate measured origins. Closing
releases the native popup; switching sources or choosing configuration still
uses the existing callbacks. Private index names and host text are drawn only
inside the live popup, never retained to render its return. The installed row
can retain only its app-owned static action labels; no rows, names or screen
capture are carried. Original still uses the stock, native popup.

## Pinned upstream Grow and light direction

The measured menu host now follows the one-body GlassMenu Grow route from
Liquid Glass, pinned at `54339a38f2c8df4fd52243ece1e813cc4eeeaa86` (MIT;
complete notice in `licenses/liquid-glass-LICENSE`). This is not the upstream
two-body Stretch neck. The native app preserves the reference's directional
lead/follow, independent open/close spring parameters, overshoot, ink clip,
short fade and return to measured coordinates. The live popup owns all
semantics and hit testing; only fixed action names ever remain on the return
surface. The attachment menu in the real Composer uses this route.

The native lens uses the same studio highlight, internal bands and cool
bounce in the shared and real-content shaders. A passive field observes
touch in the activity and popup windows, with a separate drawable hotspot
route in legacy native views. Light direction is bounded, and the frame
clock stops after its fade; Original or motion-off is steady. The glass
effect does not request any screen pixels. A flat black or white surface
can receive a shaped reflection but can't reflect non-existent content.
Software/older Android can use the static material fallback; native render
fixtures are not hardware frame-rate or update-install evidence.
