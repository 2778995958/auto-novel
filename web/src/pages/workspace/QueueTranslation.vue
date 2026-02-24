<script lang="ts" setup>
import { formatError, TranslateQueueApi } from '@/api';
import type { QueueStatusDto, QueueJobDto, NovelSummaryDto } from '@/api';
import { useWhoamiStore } from '@/stores';

const message = useMessage();

const whoamiStore = useWhoamiStore();
const { whoami } = storeToRefs(whoamiStore);

const activeTab = ref<string>('active');
const pageSize = 20;

// 活躍分頁
const activePage = ref(1);
const activeStatus = ref<QueueStatusDto | null>(null);
const activeLoading = ref(false);

const fetchActive = async () => {
  activeLoading.value = true;
  try {
    activeStatus.value = await TranslateQueueApi.getStatus({
      page: activePage.value - 1,
      pageSize,
      filter: 'active',
    });
  } catch (e) {
    message.error('获取队列状态失败:' + (await formatError(e)));
  } finally {
    activeLoading.value = false;
  }
};

// 已完成分頁
const finishedPage = ref(1);
const finishedStatus = ref<QueueStatusDto | null>(null);
const finishedLoading = ref(false);

const fetchFinished = async () => {
  finishedLoading.value = true;
  try {
    finishedStatus.value = await TranslateQueueApi.getStatus({
      page: finishedPage.value - 1,
      pageSize,
      filter: 'completed',
    });
  } catch (e) {
    message.error('获取队列状态失败:' + (await formatError(e)));
  } finally {
    finishedLoading.value = false;
  }
};

// 失敗分頁
const failedPage = ref(1);
const failedStatus = ref<QueueStatusDto | null>(null);
const failedLoading = ref(false);

const fetchFailed = async () => {
  failedLoading.value = true;
  try {
    failedStatus.value = await TranslateQueueApi.getStatus({
      page: failedPage.value - 1,
      pageSize,
      filter: 'failed',
    });
  } catch (e) {
    message.error('获取队列状态失败:' + (await formatError(e)));
  } finally {
    failedLoading.value = false;
  }
};

const fetchCurrent = () => {
  if (activeTab.value === 'active') {
    fetchActive();
  } else if (activeTab.value === 'failed') {
    fetchFailed();
  } else {
    fetchFinished();
  }
};

// 自動輪詢
let pollTimer: ReturnType<typeof setInterval> | null = null;

onMounted(() => {
  fetchActive();
  pollTimer = setInterval(fetchCurrent, 10_000);
});

onUnmounted(() => {
  if (pollTimer) clearInterval(pollTimer);
});

const onTabChange = (tab: string) => {
  activeTab.value = tab;
  if (tab === 'active' && !activeStatus.value) fetchActive();
  if (tab === 'failed' && !failedStatus.value) fetchFailed();
  if (tab === 'finished' && !finishedStatus.value) fetchFinished();
};

const cancelJob = async (job: QueueJobDto) => {
  try {
    await TranslateQueueApi.cancel({
      type: job.type,
      providerId: job.providerId,
      novelId: job.novelId,
      volumeId: job.volumeId,
    });
    message.info('取消成功');
    fetchActive();
  } catch (e) {
    message.error('取消失败:' + (await formatError(e)));
  }
};

const voteKick = async (job: QueueJobDto) => {
  try {
    await TranslateQueueApi.voteKick({ jobId: job.id });
    message.info('投票成功');
    fetchActive();
  } catch (e) {
    message.error('投票失败:' + (await formatError(e)));
  }
};

const statusLabel = (s: string) => {
  switch (s) {
    case 'pending':
      return '等待中';
    case 'processing':
      return '翻译中';
    case 'completed':
      return '已完成';
    case 'failed':
      return '失败';
    default:
      return s;
  }
};

const statusTagType = (s: string) => {
  switch (s) {
    case 'processing':
      return 'warning';
    case 'completed':
      return 'success';
    case 'failed':
      return 'error';
    default:
      return 'default';
  }
};

const novelLabel = (job: QueueJobDto) => {
  const name = job.titleZh ?? job.titleJp ?? job.novelId;
  if (job.type === 'web') {
    return `[Web] ${name}`;
  } else {
    return `[文库] ${name} / ${job.volumeId}`;
  }
};

const novelUrl = (type: string, providerId?: string, novelId?: string) => {
  if (type === 'web' && providerId) {
    return `/novel/${providerId}/${novelId}`;
  } else {
    return `/wenku/${novelId}`;
  }
};

const novelSummaryLabel = (novel: NovelSummaryDto) => {
  const name = novel.titleZh ?? novel.titleJp ?? novel.novelId;
  if (novel.type === 'web') {
    return `[Web] ${name}`;
  } else {
    return `[文库] ${name}`;
  }
};

const novelTotal = (novel: NovelSummaryDto) =>
  novel.pending + novel.processing + novel.completed + novel.failed;

const translatingNovels = computed(
  () => activeStatus.value?.novels.filter((n) => n.processing > 0) ?? [],
);
const queuedNovels = computed(
  () =>
    activeStatus.value?.novels.filter(
      (n) => n.processing === 0 && n.pending > 0,
    ) ?? [],
);

const cancelNovel = async (novel: NovelSummaryDto) => {
  try {
    await TranslateQueueApi.forceCancel({
      type: novel.type,
      providerId: novel.providerId,
      novelId: novel.novelId,
    });
    message.info('取消成功');
    fetchActive();
  } catch (e) {
    message.error('取消失败:' + (await formatError(e)));
  }
};

const toggleNovel = async (novel: NovelSummaryDto) => {
  try {
    const params = {
      type: novel.type,
      providerId: novel.providerId,
      novelId: novel.novelId,
    };
    if (novel.paused) {
      await TranslateQueueApi.resumeNovel(params);
      message.info('已恢复');
    } else {
      await TranslateQueueApi.pauseNovel(params);
      message.info('已暂停');
    }
    fetchActive();
  } catch (e) {
    message.error('操作失败:' + (await formatError(e)));
  }
};

const onActivePageChange = (page: number) => {
  activePage.value = page;
  fetchActive();
};

const onFinishedPageChange = (page: number) => {
  finishedPage.value = page;
  fetchFinished();
};

const onFailedPageChange = (page: number) => {
  failedPage.value = page;
  fetchFailed();
};

const retryFailed = async () => {
  try {
    await TranslateQueueApi.retryFailed();
    message.info('已重新排队');
    fetchFailed();
    fetchActive();
  } catch (e) {
    message.error('操作失败:' + (await formatError(e)));
  }
};

const deleteFinished = async () => {
  try {
    await TranslateQueueApi.deleteFinished();
    message.info('已清空');
    fetchFinished();
  } catch (e) {
    message.error('操作失败:' + (await formatError(e)));
  }
};

const toggleWorker = async () => {
  try {
    if (activeStatus.value?.workerRunning) {
      await TranslateQueueApi.stopWorker();
      message.info('已停止');
    } else {
      await TranslateQueueApi.startWorker();
      message.info('已启动');
    }
    fetchActive();
  } catch (e) {
    message.error('操作失败:' + (await formatError(e)));
  }
};
</script>

<template>
  <div class="layout-content">
    <n-h1>队列翻译</n-h1>

    <!-- 全局統計 -->
    <n-flex
      v-if="activeStatus"
      :size="16"
      align="center"
      style="margin-bottom: 16px"
    >
      <n-tag type="info">等待: {{ activeStatus.pendingCount }}</n-tag>
      <n-tag type="warning">翻译中: {{ activeStatus.processingCount }}</n-tag>
      <n-tag type="success">已完成: {{ activeStatus.completedCount }}</n-tag>
      <n-tag type="error">失败: {{ activeStatus.failedCount }}</n-tag>
      <n-tag :type="activeStatus.workerRunning ? 'success' : 'default'">
        Worker: {{ activeStatus.workerRunning ? '运行中' : '已停止' }}
      </n-tag>
      <c-button
        v-if="whoami.isAdmin"
        :label="activeStatus.workerRunning ? '停止全部' : '启动全部'"
        size="small"
        :type="activeStatus.workerRunning ? 'error' : 'primary'"
        secondary
        @action="toggleWorker"
      />
    </n-flex>

    <n-tabs :value="activeTab" type="line" @update:value="onTabChange">
      <!-- 活躍 tab -->
      <n-tab-pane name="active" tab="活躍">
        <n-spin :show="activeLoading && !activeStatus">
          <template v-if="activeStatus">
            <n-list
              v-if="translatingNovels.length > 0"
              bordered
              style="margin-bottom: 16px"
            >
              <template #header>翻译中</template>
              <n-list-item
                v-for="novel in translatingNovels"
                :key="`${novel.type}:${novel.providerId}:${novel.novelId}`"
              >
                <n-thing>
                  <template #header>
                    <c-a
                      :to="
                        novelUrl(novel.type, novel.providerId, novel.novelId)
                      "
                    >
                      {{ novelSummaryLabel(novel) }}
                    </c-a>
                  </template>
                  <template #header-extra>
                    <n-flex :size="8">
                      <c-button
                        v-if="whoami.isAdmin"
                        :label="novel.paused ? '启动' : '停止'"
                        size="tiny"
                        secondary
                        :type="novel.paused ? 'primary' : 'warning'"
                        @action="toggleNovel(novel)"
                      />
                      <c-button
                        label="取消整本"
                        size="tiny"
                        secondary
                        type="error"
                        @action="cancelNovel(novel)"
                      />
                    </n-flex>
                  </template>
                  <template #description>
                    <n-flex vertical :size="8">
                      <n-text depth="3">
                        总共 {{ novelTotal(novel) }} / 已完成
                        {{ novel.completed }} / 翻译中 {{ novel.processing }} /
                        失败 {{ novel.failed }}
                      </n-text>
                      <div
                        :style="{
                          display: 'grid',
                          gridTemplateColumns: 'repeat(50, 14px)',
                          gap: '2px',
                          overflow: 'hidden',
                        }"
                      >
                        <!-- 已完成章節 -->
                        <div
                          v-for="i in novel.completed"
                          :key="'c' + i"
                          class="block"
                          style="background-color: #18a058"
                        />
                        <!-- 翻譯中章節：展開為分段 -->
                        <template
                          v-if="novel.processing > 0 && novel.segmentTotal > 0"
                        >
                          <div
                            v-for="i in novel.segmentDone"
                            :key="'sd' + i"
                            class="block"
                            style="background-color: #2080f0"
                          />
                          <div
                            v-for="i in novel.segmentTotal - novel.segmentDone"
                            :key="'sr' + i"
                            class="block"
                            style="background-color: #70b8ff"
                          />
                        </template>
                        <template v-else-if="novel.processing > 0">
                          <div
                            class="block"
                            style="background-color: #2080f0"
                          />
                        </template>
                        <!-- 失敗章節 -->
                        <div
                          v-for="i in novel.failed"
                          :key="'f' + i"
                          class="block"
                          style="background-color: #d03050"
                        />
                        <!-- 等待章節 -->
                        <div
                          v-for="i in novel.pending"
                          :key="'w' + i"
                          class="block"
                          style="background-color: #e0e0e6"
                        />
                      </div>
                    </n-flex>
                  </template>
                </n-thing>
              </n-list-item>
            </n-list>

            <n-list v-if="queuedNovels.length > 0" bordered>
              <template #header>排队中</template>
              <n-list-item
                v-for="novel in queuedNovels"
                :key="`${novel.type}:${novel.providerId}:${novel.novelId}`"
              >
                <n-thing>
                  <template #header>
                    <c-a
                      :to="
                        novelUrl(novel.type, novel.providerId, novel.novelId)
                      "
                    >
                      {{ novelSummaryLabel(novel) }}
                    </c-a>
                  </template>
                  <template #header-extra>
                    <n-flex :size="8">
                      <c-button
                        v-if="whoami.isAdmin"
                        :label="novel.paused ? '启动' : '停止'"
                        size="tiny"
                        secondary
                        :type="novel.paused ? 'primary' : 'warning'"
                        @action="toggleNovel(novel)"
                      />
                      <c-button
                        label="取消整本"
                        size="tiny"
                        secondary
                        type="error"
                        @action="cancelNovel(novel)"
                      />
                    </n-flex>
                  </template>
                  <template #description>
                    <n-text depth="3">等待 {{ novel.pending }} 章</n-text>
                  </template>
                </n-thing>
              </n-list-item>
            </n-list>

            <n-empty
              v-if="translatingNovels.length === 0 && queuedNovels.length === 0"
              description="队列为空"
            />
          </template>
        </n-spin>
      </n-tab-pane>

      <!-- 失敗 tab -->
      <n-tab-pane name="failed" tab="失敗">
        <n-spin :show="failedLoading && !failedStatus">
          <template v-if="failedStatus">
            <n-flex justify="end" style="margin-bottom: 12px" :size="8">
              <c-button
                v-if="whoami.isAdmin && failedStatus.jobs.length > 0"
                label="全部重试"
                size="small"
                secondary
                type="primary"
                @action="retryFailed"
              />
              <c-button
                v-if="whoami.isAdmin && failedStatus.jobs.length > 0"
                label="清空记录"
                size="small"
                secondary
                type="error"
                @action="deleteFinished"
              />
            </n-flex>

            <n-list bordered>
              <n-list-item v-for="job in failedStatus.jobs" :key="job.id">
                <n-flex vertical :size="4">
                  <n-flex align="center" :size="8">
                    <n-tag type="error" size="small">失败</n-tag>
                    <c-a :to="novelUrl(job.type, job.providerId, job.novelId)">
                      {{ novelLabel(job) }}
                    </c-a>
                  </n-flex>
                  <n-text depth="3" style="font-size: 12px">
                    章节: {{ job.chapterId }}
                    <template v-if="job.errorMessage">
                      · 错误: {{ job.errorMessage }}
                    </template>
                  </n-text>
                </n-flex>
              </n-list-item>

              <n-list-item v-if="failedStatus.jobs.length === 0">
                <n-empty description="暂无记录" />
              </n-list-item>
            </n-list>

            <n-flex justify="center" style="margin-top: 16px">
              <n-pagination
                v-if="failedStatus.totalPages > 1"
                :page="failedPage"
                :page-count="Number(failedStatus.totalPages)"
                @update:page="onFailedPageChange"
              />
            </n-flex>
          </template>
        </n-spin>
      </n-tab-pane>

      <!-- 已完成 tab -->
      <n-tab-pane name="finished" tab="已完成">
        <n-spin :show="finishedLoading && !finishedStatus">
          <template v-if="finishedStatus">
            <n-flex justify="end" style="margin-bottom: 12px">
              <c-button
                v-if="whoami.isAdmin && finishedStatus.jobs.length > 0"
                label="清空记录"
                size="small"
                secondary
                type="error"
                @action="deleteFinished"
              />
            </n-flex>

            <n-list bordered>
              <n-list-item v-for="job in finishedStatus.jobs" :key="job.id">
                <n-flex vertical :size="4">
                  <n-flex align="center" :size="8">
                    <n-tag type="success" size="small">已完成</n-tag>
                    <c-a :to="novelUrl(job.type, job.providerId, job.novelId)">
                      {{ novelLabel(job) }}
                    </c-a>
                  </n-flex>
                  <n-text depth="3" style="font-size: 12px">
                    章节: {{ job.chapterId }}
                  </n-text>
                </n-flex>
              </n-list-item>

              <n-list-item v-if="finishedStatus.jobs.length === 0">
                <n-empty description="暂无记录" />
              </n-list-item>
            </n-list>

            <n-flex justify="center" style="margin-top: 16px">
              <n-pagination
                v-if="finishedStatus.totalPages > 1"
                :page="finishedPage"
                :page-count="Number(finishedStatus.totalPages)"
                @update:page="onFinishedPageChange"
              />
            </n-flex>
          </template>
        </n-spin>
      </n-tab-pane>
    </n-tabs>
  </div>
</template>

<style scoped>
.block {
  width: 14px;
  height: 14px;
  border-radius: 2px;
}
</style>
