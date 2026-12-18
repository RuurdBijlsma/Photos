<script setup lang="ts">
import { computed, onBeforeUnmount, ref, useTemplateRef, watch } from 'vue'
import { useResizeObserver } from '@vueuse/core'
import MdiChevronUp from '~icons/mdi/chevron-up'
import MdiChevronDown from '~icons/mdi/chevron-down'

const props = defineProps<{
  /** Current scroll position as a fraction (0 = top, 1 = bottom) */
  fraction: number
  /** Label pill text shown while dragging (e.g. "December 2026"), null hides the pill */
  label: string | null
}>()

const emit = defineEmits<{
  seek: [fraction: number]
  dragStart: []
  dragEnd: []
}>()

const THUMB_SIZE = 44
// Matches Android's SCRUBBER_HIDE_DELAY_MS
const HIDE_DELAY_MS = 1500

const trackEl = useTemplateRef<HTMLElement>('trackEl')
const trackHeight = ref(0)
const isDragging = ref(false)
const visible = ref(false)
let hideTimer: number | null = null
let cachedTrackTop = 0
let cachedTrackHeight = 0
let pendingFraction: number | null = null
let seekRafId: number | null = null

useResizeObserver(trackEl, (entries) => {
  if (entries[0]) trackHeight.value = entries[0].contentRect.height
})

const thumbTransform = computed(() => {
  const travel = Math.max(trackHeight.value - THUMB_SIZE, 0)
  return `translate3d(0, ${props.fraction * travel}px, 0)`
})

function show() {
  if (hideTimer !== null) {
    clearTimeout(hideTimer)
    hideTimer = null
  }
  visible.value = true
}

function scheduleHide() {
  if (hideTimer !== null) clearTimeout(hideTimer)
  hideTimer = window.setTimeout(() => {
    visible.value = false
  }, HIDE_DELAY_MS)
}

// The timeline scrolls by changing `fraction`; show while it moves, hide when idle
watch(
  () => props.fraction,
  () => {
    if (isDragging.value) return
    show()
    scheduleHide()
  },
)

watch(isDragging, (dragging) => {
  if (dragging) show()
  else scheduleHide()
})

function fractionFromClientY(clientY: number): number | null {
  if (cachedTrackHeight <= 0) return null
  return Math.min(Math.max((clientY - cachedTrackTop) / cachedTrackHeight, 0), 1)
}

function flushSeek() {
  if (seekRafId !== null) {
    cancelAnimationFrame(seekRafId)
    seekRafId = null
  }
  if (pendingFraction !== null) {
    const fraction = pendingFraction
    pendingFraction = null
    emit('seek', fraction)
  }
}

function onPointerDown(e: PointerEvent) {
  e.preventDefault()
  const el = trackEl.value
  if (!el) return
  const rect = el.getBoundingClientRect()
  cachedTrackTop = rect.top
  cachedTrackHeight = rect.height
  trackHeight.value = rect.height
  isDragging.value = true
  emit('dragStart')
  el.setPointerCapture(e.pointerId)
  const fraction = fractionFromClientY(e.clientY)
  if (fraction !== null) emit('seek', fraction)
}

function onPointerMove(e: PointerEvent) {
  if (!isDragging.value) return
  const fraction = fractionFromClientY(e.clientY)
  if (fraction === null) return
  pendingFraction = fraction
  if (seekRafId === null) {
    seekRafId = requestAnimationFrame(() => {
      seekRafId = null
      if (pendingFraction !== null) {
        const next = pendingFraction
        pendingFraction = null
        emit('seek', next)
      }
    })
  }
}

function endDrag(e: PointerEvent) {
  if (!isDragging.value) return
  flushSeek()
  isDragging.value = false
  emit('dragEnd')
  trackEl.value?.releasePointerCapture(e.pointerId)
}

onBeforeUnmount(() => {
  if (hideTimer !== null) clearTimeout(hideTimer)
  if (seekRafId !== null) {
    cancelAnimationFrame(seekRafId)
    seekRafId = null
  }
  pendingFraction = null
  if (isDragging.value) {
    isDragging.value = false
    emit('dragEnd')
  }
})
</script>

<template>
  <div
    ref="trackEl"
    class="timeline-scrubber"
    :class="{ visible }"
    @pointerdown="onPointerDown"
    @pointermove="onPointerMove"
    @pointerup="endDrag"
    @pointercancel="endDrag"
  >
    <div class="scrubber-pos" :style="{ transform: thumbTransform }">
      <div class="scrubber-thumb">
        <div class="thumb-icon">
          <mdi-chevron-up />
          <mdi-chevron-down />
        </div>
      </div>
      <div v-if="isDragging && label" class="scrubber-pill">
        {{ label }}
      </div>
    </div>
  </div>
</template>

<style scoped>
.timeline-scrubber {
  position: absolute;
  top: 0;
  right: 0;
  height: 100%;
  width: 56px;
  z-index: 4;
  /* the strip owns vertical drags so the page does not scroll underneath */
  touch-action: none;
}

.scrubber-pos {
  position: absolute;
  top: 0;
  right: 0;
  pointer-events: none;
  will-change: transform;
}

.scrubber-thumb {
  position: absolute;
  top: 0;
  /* slightly clipped off the right edge, like the Android scrubber */
  right: -13px;
  width: 44px;
  height: 44px;
  border-radius: 50%;
  display: flex;
  align-items: center;
  justify-content: center;
  background: rgba(var(--v-theme-surface-container-high), 0.95);
  border: 1px solid rgba(var(--v-border-color), var(--v-border-opacity));
  box-shadow:
    0 4px 8px 0 rgba(0, 0, 0, 0.2),
    0 6px 20px 0 rgba(0, 0, 0, 0.19);
  color: rgba(var(--v-theme-on-surface), 1);
  transform: translateX(130%);
  opacity: 0;
  transition:
    transform 0.24s ease-out,
    opacity 0.24s ease-out;
}

.visible .scrubber-thumb {
  transform: translateX(0);
  opacity: 1;
}

.thumb-icon {
  display: flex;
  flex-direction: column;
  align-items: center;
  color: inherit;
}

.thumb-icon svg {
  width: 18px;
  height: 14px;
}

.scrubber-pill {
  position: absolute;
  top: 0;
  right: 37px;
  /* nudge down half the thumb/pill height difference so it lines up with the thumb */
  margin-top: 4px;
  padding: 6px 14px;
  border-radius: 16px 4px 4px 16px;
  background: rgba(var(--v-theme-primary), 0.95);
  color: rgba(var(--v-theme-on-primary), 1);
  font-weight: 600;
  font-size: 14px;
  white-space: nowrap;
  box-shadow:
    0 4px 8px 0 rgba(0, 0, 0, 0.2),
    0 6px 20px 0 rgba(0, 0, 0, 0.19);
}
</style>
