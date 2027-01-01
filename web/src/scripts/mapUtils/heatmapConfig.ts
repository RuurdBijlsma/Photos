// Tweakable visual configuration for the map representation
export const HEATMAP_CONFIG = {
  // The zoom level where point circles begin to show up
  pointMinZoom: 13,
  heatmapMaxZoom: 16,

  // Heatmap Intensity: global density multiplier by zoom.
  // Decoupled from Android (MapModels.kt) because MapLibre GL JS accumulates lower density
  // than MapLibre Native at identical stops on desktop DPR / WebGL2 framebuffers.
  intensity: [
    [0, 0.028], // World view – preserves broad density gradients
    [4, 0.045], // Continent scale
    [6, 0.08], // Country scale
    [8, 0.14], // Regional scale
    [10, 0.26], // Metro scale
    [12, 0.48], // City scale
    [14, 0.9], // Local peaks stand out clearly
  ],

  // Heatmap Radius: blending radius in pixels per zoom.
  // Wide, soft radii create Google Photos' long translucent falloff.
  radius: [
    [0, 12], // Soft global glow
    [4, 16], // Long falloff across regions
    [6, 19], // Smooth country-level corridors
    [8, 22], // Soft town blending
    [11, 24], // Neighbourhood clusters
    [16, 20], // Crisp individual hotspots before fading
  ],

  // Heatmap Opacity: seamless crossover from heatmap to point markers.
  opacity: [
    [0, 0.95],
    [12, 0.92],
    [16, 0],
  ],

  // Color Stops: Google Photos-inspired pastel ramp with wide violet outer falloff and smooth
  // translucent transitions through periwinkle, sky teal, warm yellow, peach, and dusty rose.
  colorStops: [
    [0, 'rgba(0, 0, 0, 0)'], // fully invisible boundary
    [0.015, 'rgba(145, 102, 242, 0.46)'], // wide, soft violet outer falloff
    [0.06, 'rgba(104, 138, 248, 0.54)'], // soft periwinkle
    [0.16, 'rgba(88, 202, 232, 0.58)'], // sky teal
    [0.34, 'rgba(242, 224, 96, 0.62)'], // warm yellow
    [0.58, 'rgba(246, 150, 128, 0.66)'], // soft peach/coral
    [0.82, 'rgba(222, 108, 182, 0.70)'], // soft dusty rose
    [1, 'rgba(196, 94, 178, 0.74)'], // muted mauve-pink peak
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
