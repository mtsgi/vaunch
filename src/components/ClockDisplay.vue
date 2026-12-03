<script setup lang="ts" vapor>
import { computed } from "vue";
import { formatClock } from "../launcher/clock";

const { now } = defineProps<{
  now: Date;
}>();

const formatted = computed(() => formatClock(now));
</script>

<template>
  <section aria-label="現在時刻と日付" class="clock-display">
    <time class="clock-time" :datetime="formatted.isoDateTime">{{ formatted.timeText }}</time>
    <p class="clock-date">{{ formatted.dateText }}</p>
  </section>
</template>
