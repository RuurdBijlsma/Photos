<script setup lang="ts">
import { computed, onBeforeUnmount, ref, useTemplateRef, watch } from 'vue'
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
const isDragging = ref(false)
const visible = ref(false)
let hideTimer: number | null = null

const thumbTop = computed(() => `calc(${props.fraction} * (100% - ${THUMB_SIZE}px))`)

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

function seekFromEvent(e: PointerEvent) {
  const el = trackEl.value
  if (!el) return
  const rect = el.getBoundingClientRect()
  const fraction = Math.min(Math.max((e.clientY - rect.top) / rect.height, 0), 1)
  emit('seek', fraction)
}

function onPointerDown(e: PointerEvent) {
  e.preventDefault()
  isDragging.value = true
  emit('dragStart')
  trackEl.value?.setPointerCapture(e.pointerId)
  seekFromEvent(e)
}

function onPointerMove(e: PointerEvent) {
  if (!isDragging.value) return
  seekFromEvent(e)
}

function endDrag(e: PointerEvent) {
  if (!isDragging.value) return
  isDragging.value = false
  emit('dragEnd')
  trackEl.value?.releasePointerCapture(e.pointerId)
}

onBeforeUnmount(() => {
  if (hideTimer !== null) clearTimeout(hideTimer)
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
    <div class="scrubber-thumb" :style="{ top: thumbTop }">
      <div class="thumb-icon">
        <mdi-chevron-up />
        <mdi-chevron-down />
      </div>
    </div>
    <div v-if="isDragging && label" class="scrubber-pill" :style="{ top: thumbTop }">
      {{ label }}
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

.scrubber-thumb {
  position: absolute;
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
