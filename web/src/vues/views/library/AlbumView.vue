<script setup lang="ts">
import MdiClose from '~icons/mdi/close'
import MdiDelete from '~icons/mdi/delete'
import MdiDotsHorizontal from '~icons/mdi/dots-horizontal'
import MdiEarth from '~icons/mdi/earth'
import MdiLock from '~icons/mdi/lock'
import MdiPencilOutline from '~icons/mdi/pencil-outline'
import MdiPlus from '~icons/mdi/plus'
import MdiSortCalendarAscending from '~icons/mdi/sort-calendar-ascending'
import MdiSortCalendarDescending from '~icons/mdi/sort-calendar-descending'
import MdiSortClockAscendingOutline from '~icons/mdi/sort-clock-ascending-outline'
import MdiSortClockDescendingOutline from '~icons/mdi/sort-clock-descending-outline'
import { onBeforeRouteLeave, onBeforeRouteUpdate, useRoute, useRouter } from 'vue-router'
import { computed, nextTick, onBeforeUnmount, ref, useTemplateRef, watch } from 'vue'
import { useAlbumStore } from '@/scripts/stores/albumStore.ts'
import type { AlbumSort } from '@/scripts/types/api/album.ts'
import type { SimpleTimelineItem } from '@/scripts/types/generated/common.ts'
import { useSnackbarsStore } from '@/scripts/stores/snackbarStore.ts'
import { useDialogStore } from '@/scripts/stores/dialogStore.ts'
import { useDebounceFn, useTextareaAutosize } from '@vueuse/core'
import { CURRENT_YEAR, MONTHS } from '@/scripts/constants.ts'
import albumService from '@/scripts/services/albumService.ts'
import SimpleTimeline from '@/vues/components/timeline/simple-timeline/SimpleTimeline.vue'
import GlowThumbnail from '@/vues/components/ui/GlowThumbnail.vue'
import { useAuthStore } from '@/scripts/stores/authStore.ts'
import { useRefreshFunction } from '@/scripts/composables/useRefreshFunction.ts'
import { usePageTitle } from '@/scripts/composables/usePageTitle.ts'
import AlbumReorderHeader from '@/vues/components/library/album/AlbumReorderHeader.vue'
import AlbumCollaborators from '@/vues/components/library/album/AlbumCollaborators.vue'
import AlbumEmptyState from '@/vues/components/library/album/AlbumEmptyState.vue'
import EditableTitle from '@/vues/components/library/album/EditableTitle.vue'
import { useResponsive } from '@/scripts/composables/useResponsive.ts'

const route = useRoute()
const router = useRouter()
const simpleTimelineRef = useTemplateRef('simpleTimelineRef')
const albumStore = useAlbumStore()
const snackbars = useSnackbarsStore()
const dialogs = useDialogStore()
const authStore = useAuthStore()
const { isMobile } = useResponsive()

const isInitialLoad = ref(true)
const isManualOrderMode = ref(false)
const localItems = ref<SimpleTimelineItem[]>([])
const pendingSortMode = ref<AlbumSort>('None')

const currentUserCollaborator = computed(() => {
  if (!album.value) return undefined
  return album.value.collaborators.find((c) => c.userId === authStore.user?.id)
})

const isOwner = computed(() => authStore.user?.id === album.value?.ownerId)
const id = computed(() => {
  const rawId = route.params.albumId
  if (rawId && !Array.isArray(rawId)) return rawId
  console.warn('WEIRD ALBUM ID IN ROUTE DETECTED')
  return null
})
const albumResponse = computed(() => {
  if (!id.value) return null
  const response = albumStore.albumMedia.get(id.value) ?? null
  console.log('AlbumResponse', response)
  return response
})
const minimalAlbumInfo = computed(() => albumStore.userAlbums.find((a) => a.id === id.value))
const album = computed(() => albumResponse.value?.album ?? null)
const items = computed(() => albumResponse.value?.items ?? [])
const displayedItems = computed(() => (isManualOrderMode.value ? localItems.value : items.value))
const updateAlbumTitleDb = useDebounceFn(updateAlbumTitle, 500)
const updateAlbumDescriptionDb = useDebounceFn(updateAlbumDescription, 500)
const albumTitle = ref<string | null>(null)
const albumDescription = ref<string | null>('')
const titleDirty = ref(false)
const descriptionDirty = ref(false)
const thumbnailId = computed(() => {
  if (album.value !== null) return album.value?.thumbnailId ?? null
  return minimalAlbumInfo.value?.thumbnailId ?? null
})
const sortModeIcon = computed(() => {
  if (!album.value) return null
  const sortMode = album.value.sortMode as AlbumSort
  if (sortMode === 'AddedDesc') {
    return MdiSortClockDescendingOutline
  } else if (sortMode === 'AddedAsc') {
    return MdiSortClockAscendingOutline
  } else if (sortMode === 'DateAsc') {
    return MdiSortCalendarAscending
  } else if (sortMode === 'DateDesc') {
    return MdiSortCalendarDescending
  }
  return null
})
const sortModeText = computed(() => {
  if (!album.value) return null
  const sortMode = album.value.sortMode as AlbumSort
  if (sortMode === 'AddedDesc') {
    return 'Date added (new to old)'
  } else if (sortMode === 'AddedAsc') {
    return 'Date added (old to new)'
  } else if (sortMode === 'DateAsc') {
    return 'Capture date (old to new)'
  } else if (sortMode === 'DateDesc') {
    return 'Capture date (new to old)'
  }
  return null
})
const formattedDates = computed(() => {
  const firstDate = album.value?.firstDate ?? null
  const lastDate = album.value?.lastDate ?? null
  if (firstDate === null || lastDate === null) return null
  const start = new Date(firstDate)
  const end = new Date(lastDate)

  const startYear = start.getFullYear()
  const endYear = end.getFullYear()
  const startMonthIdx = start.getMonth()
  const endMonthIdx = end.getMonth()
  const startDay = start.getDate()
  const endDay = end.getDate()
  const getShortMonth = (idx: number) => MONTHS[idx]?.slice(0, 3)
  if (startYear !== endYear)
    return `${getShortMonth(startMonthIdx)} ${startDay}, ${startYear} – ${getShortMonth(endMonthIdx)} ${endDay}, ${endYear}`
  const yearSuffix = startYear === CURRENT_YEAR ? '' : `, ${startYear}`
  if (startMonthIdx !== endMonthIdx)
    return `${getShortMonth(startMonthIdx)} ${startDay} – ${getShortMonth(endMonthIdx)} ${endDay}${yearSuffix}`
  if (startDay === endDay) return `${MONTHS[startMonthIdx]} ${startDay}${yearSuffix}`
  return `${getShortMonth(startMonthIdx)} ${startDay} – ${endDay}${yearSuffix}`
})
const textAreaDescription = computed(() => albumDescription.value ?? '')
const { textarea, triggerResize } = useTextareaAutosize({ input: textAreaDescription })
const descTextAreaFocus = ref(false)

function updateAlbumTitle(name: string) {
  if (album.value === null || id.value === null) return
  if (album.value.name === name) return
  const create = route.query?.create
  if (create === '1') {
    const newQuery = { ...route.query }
    delete newQuery.create
    router.replace({ query: newQuery })
  }
  album.value.name = name
  albumStore.updateAlbumDetails(id.value, { name })
}

function updateAlbumDescription(albumId: string, description: string) {
  if (id.value && albumId === id.value && album.value && album.value.description !== description) {
    console.log(album.value.description, description)
    album.value.description = description
    triggerResize()
    albumStore.updateAlbumDetails(id.value, { description })
  }
}

function onTitleInput(name: string) {
  titleDirty.value = true
  albumTitle.value = name
}

function onDescriptionInput(e: Event) {
  descriptionDirty.value = true
  albumDescription.value = (e.target as HTMLTextAreaElement).value
  triggerResize()
}

function setDescription() {
  descriptionDirty.value = true
  albumDescription.value = ''
  nextTick(() => {
    textarea.value?.focus()
  })
}

function focusTextArea() {
  descTextAreaFocus.value = true
}

function blurTextArea() {
  descTextAreaFocus.value = false
}

function removeDescription() {
  if (!id.value) return
  descriptionDirty.value = true
  albumStore.updateAlbumDetails(id.value, { description: null })
  albumDescription.value = null
}

async function deleteAlbum() {
  const albumId = album.value?.id
  if (!albumId) return
  const deleted = await albumStore.deleteAlbum(albumId)
  if (deleted) await router.push({ name: 'albums' })
}

function manualOrderMode() {
  isManualOrderMode.value = true
  localItems.value = [...items.value]
  pendingSortMode.value = (album.value?.sortMode ?? 'None') as AlbumSort
  snackbars.enqueue({
    message: 'Drag photos to reorder the album',
    icon: MdiPencilOutline,
    timeout: 5000,
  })
}

function cancelReorder() {
  isManualOrderMode.value = false
  localItems.value = []
  pendingSortMode.value = 'None'
}

async function saveReorder() {
  if (!id.value) return
  await albumStore.reorderMedia(
    id.value,
    localItems.value.map((i) => i.id),
    pendingSortMode.value,
  )
  isManualOrderMode.value = false
}

function onReorder(newOrderItems: SimpleTimelineItem[]) {
  localItems.value = newOrderItems
  pendingSortMode.value = 'None'
}

async function fetchSortedPreview(mode: AlbumSort) {
  if (!id.value) return
  if (!isManualOrderMode.value) manualOrderMode()

  const response = await albumService.getSortedMedia(id.value, mode)
  localItems.value = response.items
  pendingSortMode.value = mode
  simpleTimelineRef.value?.setOrder(localItems.value)
}

async function confirmRouteLeave() {
  if (isManualOrderMode.value) {
    const confirmed = await dialogs.confirm({
      title: 'Leave reorder mode?',
      description: 'You have unsaved changes. Are you sure you want to leave?',
      confirmText: 'Leave',
      color: 'warning',
    })
    if (confirmed) {
      isManualOrderMode.value = false
      return true
    } else {
      return false
    }
  } else {
    return true
  }
}

async function publicize() {
  const confirmed = await dialogs.confirm({
    title: 'Make album public?',
    description:
      'Anyone with the link will be able to view this album, including all photos and videos it contains.',
    confirmText: 'Make public',
    icon: MdiEarth,
  })
  if (!confirmed || !album.value) return
  await albumStore.updateAlbumDetails(album.value.id, { isPublic: true })
  snackbars.success('Album is now available to anyone via link')
}

async function privatize() {
  const confirmed = await dialogs.confirm({
    title: 'Make album private?',
    description: 'It will no longer be publicly accessible via the URL.',
    confirmText: 'Make private',
    icon: MdiLock,
  })
  if (!confirmed || !album.value) return
  await albumStore.updateAlbumDetails(album.value.id, { isPublic: false })
  snackbars.success('Album is private')
}

let importPollInterval: number | null = null

function clearImportPoll() {
  if (importPollInterval) {
    clearInterval(importPollInterval)
    importPollInterval = null
  }
}

function startImportPoll() {
  clearImportPoll()
  importPollInterval = setInterval(() => {
    if (id.value) {
      albumStore.fetchAlbumMedia(id.value, false)
      albumStore.fetchUserAlbums()
    }
  }, 5000)
}

onBeforeRouteLeave(confirmRouteLeave)
onBeforeRouteUpdate(confirmRouteLeave)

onBeforeUnmount(() => {
  clearImportPoll()
})

watch(albumResponse, () => {
  if (albumResponse.value !== null) {
    isInitialLoad.value = false
  }
})

watch(
  () => route.query.importing,
  (importing) => {
    if (importing === 'true') {
      startImportPoll()
    } else {
      clearImportPoll()
    }
  },
  { immediate: true },
)

let lastItemsCount = 0
watch(items, () => {
  const importing = route.query.importing === 'true'
  // When items count hasn't changed for 5 seconds, while not being 0 -> stop refreshing
  if (items.value.length !== 0 && items.value.length === lastItemsCount && importing) {
    router.replace({ query: {} })
  }
  lastItemsCount = items.value.length
})

watch(
  id,
  () => {
    isManualOrderMode.value = false
    albumTitle.value = null
    albumDescription.value = null
    titleDirty.value = false
    descriptionDirty.value = false
    console.log('Album ID change', id.value)
    simpleTimelineRef.value?.scrollToTop()
    if (!id.value) return
    albumStore.fetchAlbumMedia(id.value, false)
  },
  { immediate: true },
)

watch(
  minimalAlbumInfo,
  () => {
    // Do on nextTick, otherwise albumTitle may still be set from previous album page
    // it's unset in the `id` watcher
    nextTick(() => {
      if (!id.value) return
      if (!minimalAlbumInfo.value) return
      if (albumTitle.value === null && !titleDirty.value)
        albumTitle.value = minimalAlbumInfo.value.name
      if (albumDescription.value === null && !descriptionDirty.value)
        albumDescription.value = minimalAlbumInfo.value.description
    })
  },
  { immediate: true },
)

watch(albumDescription, (newVal, oldVal) => {
  if (newVal !== oldVal && id.value && newVal !== null) {
    triggerResize()
    updateAlbumDescriptionDb(id.value, newVal ?? '')
  }
})

watch(albumTitle, (newVal, oldVal) => {
  if (newVal && newVal !== oldVal) updateAlbumTitleDb(newVal)
})

watch(
  () => album.value?.name,
  () => {
    const name = album.value?.name ?? null
    if (name === null || titleDirty.value) return
    albumTitle.value = name
  },
)

usePageTitle(albumTitle, { fallback: 'Album' })
useRefreshFunction(() => {
  if (id.value) albumStore.fetchAlbumMedia(id.value, false)
})
</script>

<template>
  <div class="album-container">
    <album-reorder-header
      v-if="isManualOrderMode"
      :album="album"
      @preview-sort="fetchSortedPreview"
      @cancel="cancelReorder"
      @save="saveReorder"
    />
    <simple-timeline
      ref="simpleTimelineRef"
      :timeline-items="displayedItems"
      :view-link="`/album/${id}/view/`"
      v-if="id"
      :context="{ album: album ?? undefined }"
      :is-manual-order-mode="isManualOrderMode"
      @reorder="onReorder"
    >
      <div class="album-header">
        <div class="album-header-left">
          <glow-thumbnail
            v-if="thumbnailId"
            :media-item-id="thumbnailId"
            :border-radius="isMobile ? '28px' : '44px'"
            :height="222"
            :max-width="(222 * 16) / 9"
          />
        </div>
        <div class="album-header-right">
          <div class="album-header-first-row">
            <editable-title
              class="editable-header"
              v-if="albumTitle !== null && isOwner"
              name="album title"
              :autofocus="route.query?.create === '1'"
              :model-value="albumTitle"
              @update:model-value="onTitleInput"
            />
            <h1
              class="non-owner-title"
              v-else-if="albumTitle !== null && !isOwner && authStore.isAuthenticated"
            >
              {{ albumTitle }}
            </h1>
            <h1 class="non-owner-title" v-else-if="!authStore.isAuthenticated">
              {{ album?.name }}
            </h1>
            <v-menu location="bottom end" v-if="!isManualOrderMode && isOwner">
              <template v-slot:activator="{ props }">
                <v-btn
                  v-bind="props"
                  class="album-options-btn"
                  :icon="MdiDotsHorizontal"
                  variant="tonal"
                  density="comfortable"
                  color="primary"
                  @click.stop.prevent
                />
              </template>
              <v-list density="compact" bg-color="surface-container-high">
                <v-list-item @click="deleteAlbum" :prepend-icon="MdiDelete">
                  <v-list-item-title>Delete album</v-list-item-title>
                </v-list-item>
                <v-list-item @click="manualOrderMode" :prepend-icon="MdiPencilOutline">
                  <v-list-item-title>Edit order</v-list-item-title>
                </v-list-item>
              </v-list>
            </v-menu>
          </div>
          <p class="album-dates">
            <template v-if="sortModeIcon">
              <v-btn
                density="compact"
                v-if="authStore.isAuthenticated"
                icon
                variant="text"
                @click="manualOrderMode()"
                v-tooltip="{
                  location: 'top',
                  text: sortModeText,
                }"
              >
                <v-icon size="20" :icon="sortModeIcon" />
              </v-btn>
              <v-icon
                v-else
                size="20"
                class="mt-1 mb-1"
                :icon="sortModeIcon"
                v-tooltip="{
                  location: 'top',
                  text: sortModeText,
                }"
              />
              <span>•</span>
            </template>
            <template v-if="authStore.isAuthenticated">
              <v-btn
                density="compact"
                icon
                variant="text"
                @click="album?.isPublic ? privatize() : publicize()"
                v-tooltip="{
                  location: 'top',
                  text: album?.isPublic ? 'Publicly available' : 'Private',
                }"
              >
                <v-icon size="20" :icon="album?.isPublic ? MdiEarth : MdiLock" />
              </v-btn>
              <span>•</span>
            </template>
            <span v-if="formattedDates">
              {{ formattedDates }}
            </span>
          </p>
          <div class="description-area" v-if="album">
            <v-btn
              v-if="albumDescription === null && isOwner"
              class="description-add-button"
              :prepend-icon="MdiPlus"
              density="compact"
              variant="plain"
              rounded
              @click="setDescription"
            >
              Add description
            </v-btn>
            <div v-else-if="albumDescription !== null" class="description-with-remove">
              <textarea
                class="album-description"
                ref="textarea"
                :style="{
                  boxShadow:
                    albumDescription?.length > 0
                      ? ''
                      : `inset 0 0 0 1px rgba(var(--v-theme-on-background), 0.3)`,
                }"
                :value="albumDescription ?? ''"
                @input="onDescriptionInput"
                @focus="focusTextArea"
                @blur="blurTextArea"
                v-if="isOwner"
              ></textarea>
              <p v-else>{{ albumDescription }}</p>
              <v-btn
                v-if="isOwner"
                @click="removeDescription"
                v-tooltip:top="'Remove description'"
                :icon="MdiClose"
                density="compact"
                variant="plain"
                :style="{
                  opacity: descTextAreaFocus ? 'inherit' : 0,
                }"
              />
            </div>
          </div>
          <album-collaborators
            v-if="album"
            :album="album"
            :is-owner="isOwner"
            :current-user-collaborator="currentUserCollaborator"
            @publicize="publicize"
            @privatize="privatize"
          />
        </div>
      </div>
      <album-empty-state
        v-if="displayedItems.length === 0 && !isInitialLoad"
        :is-importing="route.query.importing === 'true'"
      />
    </simple-timeline>
  </div>
</template>

<style scoped>
.album-container {
  display: flex;
  flex-direction: column;
  width: 100%;
}

.album-header {
  display: flex;
  width: 100%;
}

.is-mobile .album-header {
  flex-direction: column;
}

.album-header-left {
  padding: 10px;
}

.is-mobile .album-header-left {
  padding: 20px 20px 0 20px;
  display: flex;
  justify-content: center;
}

.album-header-right {
  padding: 20px;
  flex-grow: 1;
  min-width: 0;
}

.is-mobile .album-header-right {
  padding: 10px 20px 20px 20px;
}

.album-header-first-row {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  max-width: 100%;
}

.is-mobile .album-header-first-row {
  align-items: center;
}

.album-options-btn {
  margin: 4px;
  flex-shrink: 0;
}

.editable-header {
  margin-left: -19px;
  width: calc(100% + 19px);
  min-width: 0;
}

.is-mobile .editable-header {
  margin-left: -10px;
  width: calc(100% + 10px);
}

.non-owner-title {
  margin: 0;
  font-weight: 500;
  font-size: 50px;
  line-height: 1.2;
  color: rgb(var(--v-theme-on-background));
  padding: 5px 3px;
  word-wrap: break-word;
  overflow-wrap: break-word;
  min-width: 0;
  flex-grow: 1;
}

.is-mobile .non-owner-title {
  font-size: 32px;
}

.album-dates {
  gap: 5px;
  font-weight: 400;
  font-size: 15px;
  opacity: 0.7;
  margin: 0;
  display: flex;
  align-items: center;
  flex-wrap: wrap;
}

.description-add-button {
  margin-left: -15px;
  font-style: italic;
  text-transform: capitalize;
  font-weight: 400;
  opacity: 0.5;
  margin-top: 4px;
  margin-bottom: 5px;
}

.description-with-remove {
  display: flex;
  align-items: center;
  gap: 10px;
}

.album-description {
  font-weight: 400;
  font-size: 14px;
  opacity: 0.8;
  margin-top: 3px;
  resize: none;
  border-radius: 10px;
  padding: 5px;
  margin-left: -5px;
  width: calc(100% + 5px);
  font-family: Roboto, sans-serif;
  margin-bottom: 3px;
  position: relative;
  background-color: transparent;
  border: 0 solid transparent;
}

.album-description:focus {
  outline: 1px solid rgb(var(--v-theme-primary));
}
</style>
