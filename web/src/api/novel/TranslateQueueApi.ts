import { client } from './client';

export interface NovelSummaryDto {
  type: string;
  providerId?: string;
  novelId: string;
  titleJp?: string;
  titleZh?: string;
  pending: number;
  processing: number;
  completed: number;
  failed: number;
  paused: boolean;
  segmentTotal: number;
  segmentDone: number;
}

export interface QueueStatusDto {
  pendingCount: number;
  processingCount: number;
  completedCount: number;
  failedCount: number;
  workerRunning: boolean;
  novels: NovelSummaryDto[];
  jobs: QueueJobDto[];
  totalPages: number;
}

export interface QueueJobDto {
  id: string;
  type: string;
  providerId?: string;
  novelId: string;
  volumeId?: string;
  chapterId: string;
  titleJp?: string;
  titleZh?: string;
  status: string;
  retryCount: number;
  requeued: boolean;
  priority: number;
  errorMessage?: string;
  submittedBy?: string;
  kickVotes: string[];
  createdAt: number;
  updatedAt: number;
  heartbeatAt?: number;
}

const enqueue = (json: {
  type: string;
  providerId?: string;
  novelId: string;
  volumeId?: string;
  total?: number;
}) =>
  client
    .post('translate-queue/enqueue', { json })
    .json<{ enqueuedCount: number; skippedCount: number }>();

const getStatus = (params: {
  page: number;
  pageSize: number;
  filter?: string;
}) =>
  client
    .get('translate-queue/status', { searchParams: params })
    .json<QueueStatusDto>();

const cancel = (json: {
  type: string;
  providerId?: string;
  novelId: string;
  volumeId?: string;
}) => client.post('translate-queue/cancel', { json });

const voteKick = (json: { jobId: string }) =>
  client.post('translate-queue/vote-kick', { json });

const forceCancel = (json: {
  type: string;
  providerId?: string;
  novelId: string;
  volumeId?: string;
}) => client.post('translate-queue/force-cancel', { json });

const startWorker = () => client.post('translate-queue/start');

const stopWorker = () => client.post('translate-queue/stop');

const pauseNovel = (json: {
  type: string;
  providerId?: string;
  novelId: string;
}) => client.post('translate-queue/pause-novel', { json });

const resumeNovel = (json: {
  type: string;
  providerId?: string;
  novelId: string;
}) => client.post('translate-queue/resume-novel', { json });

const deleteFinished = () => client.post('translate-queue/delete-finished');

const retryFailed = () => client.post('translate-queue/retry-failed');

export const TranslateQueueApi = {
  enqueue,
  getStatus,
  cancel,
  forceCancel,
  voteKick,
  startWorker,
  stopWorker,
  pauseNovel,
  resumeNovel,
  deleteFinished,
  retryFailed,
};
