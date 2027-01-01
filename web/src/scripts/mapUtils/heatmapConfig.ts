// Tweakable visual configuration for the map representation
export const HEATMAP_CONFIG = {
  // The zoom level where point circles begin to show up
  pointMinZoom: 13,
  heatmapMaxZoom: 16,

  // Heatmap Intensity: global density multiplier by zoom.
  // Kept low so dense clusters don't saturate into flat plateaus; ramped up as points separate.
  intensity: [
    [0, 0.018], // World view – preserves broad density gradients
    [4, 0.028], // Continent scale
    [6, 0.045], // Country scale
    [8, 0.08], // Regional scale
    [10, 0.15], // Metro scale
    [12, 0.28], // City scale
    [14, 0.55], // Local peaks stand out clearly
  ],

  // Heatmap Radius: blending radius in pixels per zoom.
  // Tighter radii keep neighboring cities distinct instead of merging into one plateau.
  radius: [
    [0, 10], // Tight at global level to avoid ocean smearing
    [5, 16], // Distinct regional hotspots
    [8, 20], // Natural separation of towns
    [11, 24], // Natural separation of neighbourhoods
    [16, 20], // Crisp individual hotspots before fading
  ],

  // Heatmap Opacity: seamless crossover from heatmap to point markers.
  opacity: [
    [0, 0.88],
    [12, 0.85],
    [16, 0],
  ],

  // Color Stops: Google Photos-inspired translucent ramp.
  // Front-loaded so sparse points remain softly visible as lavender while dense clusters
  // transition smoothly through cyan, yellow, and coral to soft magenta-pink.
  colorStops: [
    [0, 'rgba(0, 0, 0, 0)'], // fully invisible boundary
    [0.012, 'rgba(135, 98, 240, 0.40)'], // soft translucent lavender for lowest density
    [0.05, 'rgba(102, 132, 248, 0.48)'], // periwinkle blue
    [0.13, 'rgba(80, 200, 236, 0.54)'], // soft sky cyan
    [0.27, 'rgba(158, 234, 128, 0.58)'], // soft mint-lime
    [0.46, 'rgba(255, 224, 78, 0.62)'], // warm yellow
    [0.7, 'rgba(255, 138, 108, 0.68)'], // soft coral orange
    [1, 'rgba(226, 86, 178, 0.72)'], // soft magenta-pink for extreme peaks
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
