import { PiniaColada } from '@pinia/colada';
import { createPinia, setActivePinia } from 'pinia';
import { createApp, defineComponent, h } from 'vue';
import { createRouter, createWebHashHistory } from 'vue-router';

import App from './App.vue';

const Noop = defineComponent({ render: () => h('div') });

const router = createRouter({
  history: createWebHashHistory(),
  routes: [{ path: '/:pathMatch(.*)*', name: 'catchAll', component: Noop }],
});

const app = createApp(App);

const pinia = createPinia();
setActivePinia(pinia);
app.use(pinia);
app.use(PiniaColada, {
  queryOptions: {
    gcTime: 3600_000,
    refetchOnMount: false,
    refetchOnWindowFocus: false,
    refetchOnReconnect: false,
  },
});

app.use(router);
app.mount('#app');
