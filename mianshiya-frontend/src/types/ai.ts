export type AiDirection = "JAVA" | "PYTHON" | "JAVASCRIPT" | "DATABASE" | "ALGORITHM";
export type AiTaskStatus = "QUEUED" | "RUNNING" | "SUCCEEDED" | "PARTIAL_FAILED" | "FAILED" | "CANCELED";
export interface AiConfig {
  enabled: boolean;
  /** 当前后端实例的执行开关，多实例时不代表整个集群状态。 */
  workerEnabled?: boolean;
  outboxEnabled?: boolean;
  directions: { code: AiDirection; label: string }[];
  maxCount: number;
}
export interface AiPage<T> { records: T[]; total: number; current: number; size: number }
export interface AiTask {
  id: string;
  taskType: string;
  status: AiTaskStatus;
  targetCount: number;
  succeededCount: number;
  failedCount: number;
  stageCounts?: { itemType: "QUESTION" | "ANSWER"; status: string; count: number }[];
  questionSucceededCount?: number;
  answerSucceededCount?: number;
  estimatedCost?: number | null;
  createTime: string;
}
export interface AiItem {
  id: string;
  itemType: "QUESTION" | "ANSWER";
  sequenceNo: number;
  questionId?: string;
  answerVersionId?: string;
  status: string;
  errorCode?: string;
  errorMessage?: string;
  questionVersion?: number;
}
export interface AiPreview {
  id?: string;
  title?: string;
  content?: string;
  markdown?: string;
  questionId?: string;
  contentVersion?: number;
  questionVersion?: number;
  reviewStatus: string;
}
export interface AiStatistics {
  days: number;
  backlog: number;
  outboxPending: number;
  p95LatencyMs: number | null;
  calls: { provider: string; model: string; promptVersion: string; status: string; callCount: number; averageLatencyMs: number | null; inputTokens: number | null; outputTokens: number | null; estimatedCost: number | null; cacheHits: number }[];
  quality: { directionCode: string; promptVersion: string; itemType: string; status: string; itemCount: number }[];
  answerReviews: { reviewStatus: string; count: number }[];
}
export interface AiGenerationForm {
  mode: "questions" | "answers" | "combined";
  directionCode: AiDirection;
  description: string;
  count: number;
  questionBankId: string;
  questionIds: string;
  generateAnswers: boolean;
  notes?: string;
  overwriteExisting: boolean;
}
