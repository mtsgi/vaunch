<script setup lang="ts" vapor>
import { computed, ref, watch } from "vue";
import type { IconDisplayRef } from "../launcher/iconLoader";
import { getAppFallbackMonogram } from "../launcher/logic";
import type { LauncherApp } from "../plugins/launcher";

export interface AppIconEventPayload {
  componentName: string;
  url: string;
  token: number;
}

interface ActiveImageRequest {
  key: string;
  componentName: string;
  url: string;
  token: number;
}

const {
  app,
  icon = null,
  size = "drawer",
} = defineProps<{
  app: LauncherApp;
  icon?: IconDisplayRef | null;
  size?: "home" | "drawer" | "sheet";
}>();

const emit = defineEmits<{
  iconLoad: [payload: AppIconEventPayload];
  iconError: [payload: AppIconEventPayload];
}>();

const monogram = computed(() => getAppFallbackMonogram(app));

const activeRequest = computed<ActiveImageRequest | null>(() => {
  const url = icon?.url ?? app.icon;
  if (!url) {
    return null;
  }
  const token = icon?.token ?? 0;
  return {
    key: `${app.componentName}#${token}#${url}`,
    componentName: app.componentName,
    url,
    token,
  };
});

const loadedKey = ref<string | null>(null);
const failedKey = ref<string | null>(null);

watch(
  () => activeRequest.value?.key ?? null,
  (nextKey) => {
    // リクエストキーが変わったら前回リクエストの loaded / failed 状態を必ずリセットし、
    // 強制再生成やキャッシュ削除後の再取得を妨げないようにする。
    if (loadedKey.value !== nextKey) {
      loadedKey.value = null;
    }
    if (failedKey.value !== nextKey) {
      failedKey.value = null;
    }
  },
);

// リクエストキーごとに独立した <img> 要素をマウントすることで、
// 古いリクエストの非同期 load / error イベントが現在のリクエスト状態を上書きしないようにする。
const renderedRequests = computed<ActiveImageRequest[]>(() => {
  const req = activeRequest.value;
  if (!req || failedKey.value === req.key) {
    return [];
  }
  return [req];
});

const isLoaded = computed(
  () => activeRequest.value !== null && loadedKey.value === activeRequest.value.key,
);

const containerClasses = computed(() => ({
  "app-icon": true,
  [`app-icon--${size}`]: true,
  "app-icon--loaded": isLoaded.value,
}));

function handleImgLoad(req: ActiveImageRequest): void {
  if (activeRequest.value?.key !== req.key) {
    return;
  }
  failedKey.value = null;
  loadedKey.value = req.key;
  emit("iconLoad", {
    componentName: req.componentName,
    url: req.url,
    token: req.token,
  });
}

function handleImgError(req: ActiveImageRequest): void {
  if (activeRequest.value?.key !== req.key) {
    return;
  }
  loadedKey.value = null;
  failedKey.value = req.key;
  emit("iconError", {
    componentName: req.componentName,
    url: req.url,
    token: req.token,
  });
}
</script>

<template>
  <span :class="containerClasses" aria-hidden="true">
    <span v-if="!isLoaded" class="app-icon-fallback">{{ monogram }}</span>
    <img
      v-for="req in renderedRequests"
      :key="req.key"
      :src="req.url"
      :data-icon-token="req.token"
      alt=""
      class="app-icon-img"
      :class="{ 'is-loaded': loadedKey === req.key }"
      decoding="async"
      @load="handleImgLoad(req)"
      @error="handleImgError(req)"
    />
  </span>
</template>
