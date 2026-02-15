<script lang="ts" setup>
import { darkTheme, dateZhCN, useOsTheme, zhCN } from 'naive-ui';

import { useSettingStore } from '@/stores';

import SakuraWorkspaceX from '@/pages/workspace/SakuraWorkspaceX.vue';
import GptWorkspaceX from '@/pages/workspace/GptWorkspaceX.vue';
import Toolbox from '@/pages/workspace/Toolbox.vue';
import Interactive from '@/pages/workspace/Interactive.vue';

const settingStore = useSettingStore();
const { setting } = storeToRefs(settingStore);

const osThemeRef = useOsTheme();

const isDark = computed(() => {
  const theme = setting.value.theme;
  if (theme === 'light') return false;
  if (theme === 'dark') return true;
  return osThemeRef.value === 'dark';
});

const activeTab = ref('sakura');
</script>

<template>
  <n-config-provider
    :theme="isDark ? darkTheme : null"
    :locale="zhCN"
    :date-locale="dateZhCN"
    inline-theme-disabled
    :theme-overrides="{
      Drawer: { bodyPadding: '0px' },
      List: { color: '#0000' },
    }"
  >
    <n-global-style />
    <n-message-provider container-style="white-space: pre-wrap">
      <n-loading-bar-provider>
        <n-layout style="height: 100vh">
          <n-layout-header bordered style="padding: 12px 24px">
            <n-space align="center" justify="space-between">
              <n-space align="center" :size="12">
                <robot-icon size="32" />
                <n-text strong style="font-size: 18px">
                  轻小说机翻机器人 - 离线版
                </n-text>
              </n-space>
              <n-space align="center">
                <n-text depth="3" style="font-size: 13px">主题</n-text>
                <n-select
                  :value="setting.theme"
                  :options="[
                    { label: '浅色', value: 'light' },
                    { label: '深色', value: 'dark' },
                    { label: '跟随系统', value: 'system' },
                  ]"
                  size="small"
                  style="width: 120px"
                  @update:value="(v: any) => (setting.theme = v)"
                />
              </n-space>
            </n-space>
          </n-layout-header>

          <n-layout-content :native-scrollbar="false">
            <n-tabs
              v-model:value="activeTab"
              type="line"
              animated
              style="padding: 0 30px"
            >
              <n-tab-pane
                name="sakura"
                tab="Sakura工作区"
                display-directive="show:lazy"
              >
                <SakuraWorkspaceX />
              </n-tab-pane>
              <n-tab-pane
                name="gpt"
                tab="GPT工作区"
                display-directive="show:lazy"
              >
                <GptWorkspaceX />
              </n-tab-pane>
              <n-tab-pane
                name="toolbox"
                tab="小说工具箱"
                display-directive="show:lazy"
              >
                <Toolbox />
              </n-tab-pane>
              <n-tab-pane
                name="interactive"
                tab="交互翻译"
                display-directive="show:lazy"
              >
                <Interactive />
              </n-tab-pane>
            </n-tabs>
          </n-layout-content>
        </n-layout>
      </n-loading-bar-provider>
    </n-message-provider>
  </n-config-provider>
</template>

<style>
a {
  text-decoration: none;
}
p,
li {
  overflow-wrap: break-word;
  word-break: break-word;
}
.n-h:first-child {
  margin: var(--n-margin);
}
.float {
  position: fixed;
  right: 40px;
  bottom: 20px;
  box-shadow: rgb(0 0 0 / 40%) 2px 2px 8px 0px;
}
.n-drawer-header__main {
  flex: 1;
}
.sortable-ghost {
  opacity: 0.7;
}

/* Match original MainLayout width constraints */
.layout-content {
  max-width: 1000px;
  margin: 0 auto;
  padding-left: 30px;
  padding-right: 30px;
}
@media only screen and (max-width: 600px) {
  .layout-content {
    padding-left: 12px;
    padding-right: 12px;
  }
}
</style>
