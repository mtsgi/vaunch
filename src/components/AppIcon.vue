<script setup lang="ts" vapor>
import { computed } from "vue";
import { getAppFallbackMonogram } from "../launcher/logic";
import type { LauncherApp } from "../plugins/launcher";

const { app, size = "drawer" } = defineProps<{
  app: LauncherApp;
  size?: "home" | "drawer" | "sheet";
}>();

const monogram = computed(() => getAppFallbackMonogram(app));
const sizeClass = computed(() => `app-icon--${size}`);
</script>

<template>
  <span class="app-icon" :class="sizeClass" aria-hidden="true">
    <img
      v-if="app.icon"
      :src="app.icon"
      alt=""
      class="app-icon-img"
      decoding="async"
      loading="lazy"
    />
    <span v-else class="app-icon-fallback">{{ monogram }}</span>
  </span>
</template>
