import path from 'node:path';
import vue from '@vitejs/plugin-vue';
import AutoImport from 'unplugin-auto-import/vite';
import { NaiveUiResolver } from 'unplugin-vue-components/resolvers';
import Components from 'unplugin-vue-components/vite';
import type { Plugin } from 'vite';
import { defineConfig } from 'vite';
import { viteSingleFile } from 'vite-plugin-singlefile';
import tsconfigPaths from 'vite-tsconfig-paths';

const cacheStub = path.resolve(__dirname, 'src/cache-stub.ts');

/**
 * Replace `@/repos/cache` (which calls useQueryCache() at module level)
 * with a lazy stub so it only runs after Pinia + PiniaColada are installed.
 */
function stubReposCache(): Plugin {
  const target = path.resolve(__dirname, '../src/repos/cache.ts');
  return {
    name: 'stub-repos-cache',
    enforce: 'pre',
    resolveId(source, importer) {
      if (!importer) return null;
      if (source === './cache' && importer.includes('repos')) {
        return cacheStub;
      }
      return null;
    },
  };
}

export default defineConfig({
  root: __dirname,
  build: {
    target: ['es2015'],
    outDir: 'dist',
    cssCodeSplit: false,
    assetsInlineLimit: Infinity,
    minify: false,
  },
  plugins: [
    stubReposCache(),
    vue(),
    tsconfigPaths({ root: '..', loose: true }),
    AutoImport({
      dts: 'src/auto-imports.d.ts',
      imports: [
        'vue',
        'vue-router',
        'pinia',
        {
          'naive-ui': [
            'useDialog',
            'useMessage',
            'useNotification',
            'useLoadingBar',
            'useThemeVars',
          ],
        },
      ],
    }),
    Components({
      dts: 'src/components.d.ts',
      dirs: ['../src/**/components/**'],
      resolvers: [NaiveUiResolver()],
    }),
    viteSingleFile(),
  ],
  resolve: {
    alias: {
      '@auto-novel/crawler': `${__dirname}/src/crawler-stub.ts`,
    },
  },
});
