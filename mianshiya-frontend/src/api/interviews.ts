import { apiRequest } from "@/lib/request";

export interface InterviewOption { code: string; label: string }
export interface InterviewConfig {
  enabled: boolean;
  workerEnabled: boolean;
  paidCallsEnabled?: boolean;
  unavailableReason?: string;
  directions: (InterviewOption & { jobs: InterviewOption[] })[];
  experienceTypes: string[];
  difficulties: string[];
  styles: string[];
  maxQuestions: number;
  maxContentLength: number;
}
export interface InterviewCreate {
  directionCode: string;
  jobCode: string;
  experienceType: string;
  experienceYears?: number;
  difficulty: string;
  interviewerStyle: string;
  maxQuestions: number;
}
export interface InterviewSession extends InterviewCreate {
  id: string;
  status: "CREATED" | "IN_PROGRESS" | "ENDING" | "ENDED";
  version: number;
  questionCount: number;
  activeJobId?: string;
  reportJobId?: string;
  reportStatus: string;
  endReason?: string;
  createdAt?: string;
}
export interface InterviewMessage { id: string; seq: number; role: string; content: string; createdAt?: string }
export interface InterviewJob { id: string; status: string; jobType: string; errorMessage?: string; errorCode?: string; retryable?: boolean; attemptCount?: number; maxAttempts?: number; remainingAttempts?: number; outputState?: string }
export interface InterviewReport { status: string; reportVersion?: number; overallScore?: number | null; markdown?: string; content?: string; summary?: string; sampleSufficient?: boolean; scoreDetails?: unknown; strengths?: unknown; weaknesses?: unknown; evidence?: unknown; improvementPlan?: unknown }
export interface InterviewPage { records: InterviewSession[]; total: number }
export interface MessagePage { messages: InterviewMessage[]; nextSeq: number; hasMore: boolean }
export interface InterviewEvent { clientEventId: string; type: "START" | "MESSAGE" | "END"; expectedVersion: number; content?: string }
export const newInterviewKey = () => crypto.randomUUID();
const root = "/ai/interviews";
const room = (id: string) => `${root}/${encodeURIComponent(id)}`;
export const interviewApi = {
  config: () => apiRequest<InterviewConfig>({ url: `${root}/config` }),
  create: (data: InterviewCreate, key: string) => apiRequest<InterviewSession>({ url: root, method: "POST", data, headers: { "Idempotency-Key": key } }),
  list: (params: Record<string, string | number | undefined>) => apiRequest<InterviewPage>({ url: root, params }),
  detail: (id: string) => apiRequest<InterviewSession>({ url: room(id) }),
  messages: (id: string, afterSeq = 0) => apiRequest<MessagePage>({ url: `${room(id)}/messages`, params: { afterSeq, limit: 50 } }),
  event: (id: string, data: InterviewEvent) => apiRequest<unknown>({ url: `${room(id)}/events`, method: "POST", data }),
  heartbeat: (id: string) => apiRequest<unknown>({ url: `${room(id)}/heartbeat`, method: "POST", data: { visible: true } }),
  job: (id: string, jobId: string) => apiRequest<InterviewJob>({ url: `${room(id)}/jobs/${encodeURIComponent(jobId)}` }),
  retry: (id: string, jobId: string, key: string, confirmUnknownCost: boolean) => apiRequest<unknown>({ url: `${room(id)}/jobs/${encodeURIComponent(jobId)}/retry`, method: "POST", data: { confirmUnknownCost }, headers: { "Idempotency-Key": key } }),
  report: async (id: string) => {
    const result = await apiRequest<{ reportStatus: string; report: Omit<InterviewReport, "status"> | null }>({ url: `${room(id)}/report` });
    return { ...result.report, status: result.reportStatus } as InterviewReport;
  },
};
export const interviewStatusLabels: Record<string, string> = { CREATED: "待开始", IN_PROGRESS: "面试中", ENDING: "正在结束", ENDED: "已结束", NOT_REQUESTED: "未生成", PENDING: "等待复盘", GENERATING: "生成复盘中", READY: "复盘已就绪", FAILED: "生成失败", NOT_APPLICABLE: "无需复盘", QUEUED: "排队中", RUNNING: "生成中", RETRY_WAIT: "等待重试", UNKNOWN: "调用结果不确定", SUCCEEDED: "已完成", CANCELED: "已取消" };
