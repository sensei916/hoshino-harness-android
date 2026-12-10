# Liquid Glass: range slider and switch

The existing theme still uses the Material slider and switch. The glass theme
uses separate native implementations for the two controls; changing the theme
does not change setting values or what their callbacks can do.

- **Slider**: the content is painted as a continuous active / inactive pill
  track. The native slider continues to own value changes, discrete steps,
  focus, keyboard input, and accessibility. Its optical thumb grows from
  132 × 68 to 245 × 120 design units, with spring follow (30, critically
  damped) and a press spring (16, damping ratio 0.6).
- **Switch**: tracks are 137 × 60 and the knobs 81 × 51 source units, scaled to
  a 28 dp track with an 80 × 52 dp touch region. Tap and horizontal gesture
  share a single checked value. A released gesture settles by velocity or
  midpoint, while a canceled gesture never changes the setting. Position uses
  the source's separate drag and release springs. Right-to-left changes the
  direction but not the meaning of checked.
- **Optics**: API 33+ hardware passes actual app-owned track geometry, colors
  and fill into the same local lens renderer as segmented labels. The shader
  evaluates the same rounded track at each bent sample; no screenshot, frame
  bitmap, or app-tree capture is needed during a drag. Software and pre-33
  use the bounded procedural material. Motion Off does not animate or swell
  the lens. Focus remains visible on the control.

Source: the pinned upstream `Switch.tsx`, `RangeSlider.tsx`,
`glass/physics.ts`, and `glass/draw.ts` under the accompanying Liquid Glass
MIT notice. Android adapts the event and accessibility layers to Compose and
uses the app's accent and page tones, not a WebView. True handset frame pacing
and driver behavior require a physical Android device.
