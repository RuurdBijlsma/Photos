// Tweakable visual configuration for the map representation
export const HEATMAP_CONFIG = {
  // The zoom level where point circles begin to show up
  pointMinZoom: 13,
  heatmapMaxZoom: 16,

  // Heatmap Intensity: global density multiplier by zoom.
  // Decoupled from Android (MapModels.kt) because MapLibre GL JS accumulates lower density
  // than MapLibre Native at identical stops on desktop DPR / WebGL2 framebuffers.
  intensity: [
    [0, 0.022], // World view – preserves broad density gradients
    [4, 0.038], // Continent scale (halved with front-loaded stops for 2× top-end headroom)
    [6, 0.06], // Country scale
    [8, 0.09], // Regional scale
    [10, 0.15], // Metro scale
    [12, 0.25], // City scale
    [14, 0.45], // Local peaks stand out clearly
  ],

  // Heatmap Radius: blending radius in pixels per zoom.
  // Larger than Android (MapModels.kt) so desktop viewports get the same soft, connected falloff
  // relative to the wider continent framing.
  radius: [
    [0, 18], // Soft global glow
    [4, 24], // Long falloff across regions
    [6, 28], // Smooth country-level corridors
    [8, 30], // Soft town blending
    [11, 28], // Neighbourhood clusters
    [16, 22], // Crisp individual hotspots before fading
  ],

  // Heatmap Opacity: seamless crossover from heatmap to point markers.
  opacity: [
    [0, 0.95],
    [12, 0.92],
    [16, 0],
  ],

  // Color Stops: Google Photos-inspired pastel ramp with a wide, soft violet outer falloff.
  // Low/mid stops are shifted down proportionally with the lower intensity so sparse areas keep
  // the exact same color while the top end stretches out for 2× less flat pink blotchiness.
  colorStops: [
    [0, 'rgba(0, 0, 0, 0)'], // fully invisible boundary
    [0.008, 'rgba(145, 102, 242, 0.46)'], // wide, soft violet outer falloff
    [0.03, 'rgba(104, 138, 248, 0.54)'], // soft periwinkle
    [0.08, 'rgba(88, 202, 232, 0.58)'], // sky teal
    [0.17, 'rgba(242, 224, 96, 0.62)'], // warm yellow
    [0.32, 'rgba(246, 150, 128, 0.66)'], // soft peach/coral
    [0.62, 'rgba(222, 108, 182, 0.70)'], // stretched dusty rose
    [1, 'rgba(196, 94, 178, 0.74)'], // muted mauve-pink peak (2× denser threshold)
  ],

  // Point markers – subtle circles at high zoom to show exact location.
  point: {
    color: 'rgb(80, 30, 120)', // deep purple, visible on most maps
    strokeColor: '#ffffff',
    strokeWidth: 1.8,
    radius: [
      [13, 4],
      [17, 11],
    ],
    opacity: [
      [13, 0],
      [15.5, 0.8],
      [16, 1],
    ],
  },
}
