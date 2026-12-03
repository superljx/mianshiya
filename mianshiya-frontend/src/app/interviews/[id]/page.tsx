"use client";

import { useCallback, useEffect, useRef, useState } from "react";
import Link from "next/link";
import { Alert, App, Avatar, Button, Card, Empty, Input, Popconfirm, Result, Space, Spin, Tag } from "antd";
import { RobotOutlined, UserOutlined } from "@ant-design/icons";
import InterviewAccess from "@/components/InterviewAccess";
import { ApiError } from "@/lib/request";
import { useAppSelector } from "@/store/hooks";
import { interviewApi, interviewStatusLabels as labels, newInterviewKey, type InterviewEvent, type InterviewJob, type InterviewMessage, type InterviewReport, type InterviewSession } from "@/api/interviews";
import styles from "../interviews.module.css";

const reportFieldLabels: Record<string, string> = {
  text: "建议", observation: "回答观察", questionNo: "问题编号", candidateMessageIds: "回答消息编号",
  score: "评分", reason: "说明", comment: "评语", maxScore: "满分", name: "维度", dimension: "维度",
  technicalAccuracy: "技术准确性", depth: "理解深度", communication: "表达与沟通", problemSolving: "问题解决", completeness: "回答完整度",
};
function ReportValue({ value }: { value: unknown }): React.ReactNode {
  if (value == null) return <span>—</span>;
  if (typeof value === "boolean") return <span>{value ? "是" : "否"}</span>;
  if (typeof value !== "object") return <span>{String(value)}</span>;
  if (Array.isArray(value)) return value.length ? <ul>{value.map((item, index) => <li key={index}><ReportValue value={item} /></li>)}</ul> : <span>暂无记录</span>;
  return <dl>{Object.entries(value).map(([key, item]) => <div key={key} style={{ marginBottom: 8 }}><dt style={{ color: "var(--text-secondary)", fontSize: 13 }}>{reportFieldLabels[key] || key}</dt><dd style={{ margin: "4px 0 0" }}><ReportValue value={item} /></dd></div>)}</dl>;
}

function InterviewRoom({ id }: { id: string }) {
  const { loginUser } = useAppSelector((state) => state.user);
  const [session, setSession] = useState<InterviewSession>();
  const [messages, setMessages] = useState<InterviewMessage[]>([]);
  const [job, setJob] = useState<InterviewJob>();
  const [report, setReport] = useState<InterviewReport>();
  const [error, setError] = useState("");
  const [text, setText] = useState("");
  const [sending, setSending] = useState(false);
  const [pending, setPending] = useState<InterviewEvent>();
  const [recovering, setRecovering] = useState(false);
  const scroll = useRef<HTMLDivElement>(null);
  const sessionRef = useRef<InterviewSession>();
  const cursor = useRef(0);
  const alive = useRef(true);
  const inFlight = useRef(false);
  const retryAttempt = useRef<{ jobId: string; key: string }>();
  const { message } = App.useApp();
  const storageKey = `interview-pending:${loginUser?.id}:${id}`;
  const refresh = useCallback(async () => {
    if (inFlight.current) return;
    inFlight.current = true;
    try {
      const detail = await interviewApi.detail(id);
      let page = await interviewApi.messages(id, cursor.current);
      const incoming = [...page.messages];
      while (page.hasMore) {
        page = await interviewApi.messages(id, page.nextSeq);
        incoming.push(...page.messages);
      }
      const jobId = detail.activeJobId || detail.reportJobId;
      const nextJob = jobId ? await interviewApi.job(id, jobId) : undefined;
      let nextReport: InterviewReport | undefined;
      let reportError = "";
      if (detail.status === "ENDED" && detail.reportStatus !== "NOT_APPLICABLE") {
        try { nextReport = await interviewApi.report(id); }
        catch (e) { reportError = e instanceof Error ? `复盘加载失败：${e.message}` : "复盘加载失败，请重试"; }
      }
      if (!alive.current) return;
      cursor.current = page.nextSeq;
      sessionRef.current = detail;
      setSession(detail);
      setMessages((old) => { const map = new Map(old.map((item) => [item.id, item])); incoming.filter((item) => item.role === "USER" || item.role === "ASSISTANT").forEach((item) => map.set(item.id, item)); return Array.from(map.values()); });
      setJob(nextJob);
      if (nextReport) setReport(nextReport);
      setError(reportError);
    } catch (e) { if (alive.current) setError(e instanceof Error ? e.message : "连接中断，正在尝试恢复"); }
    finally { inFlight.current = false; }
  }, [id]);
  useEffect(() => {
    alive.current = true;
    try { const saved = sessionStorage.getItem(storageKey); if (saved) { const event = JSON.parse(saved) as InterviewEvent; setPending(event); if (event.type === "MESSAGE" && event.content) setText(event.content); } } catch { /* 浏览器存储不可用时仍可查询房间状态。 */ }
    void refresh();
    const poll = window.setInterval(() => { if (document.visibilityState === "visible") void refresh(); }, 2500);
    const heartbeat = async () => {
      if (document.visibilityState !== "visible" || !["CREATED", "IN_PROGRESS"].includes(sessionRef.current?.status || "")) return;
      try { await interviewApi.heartbeat(id); } catch (e) { if (alive.current) setError(e instanceof Error ? e.message : "心跳失败"); }
    };
    const heart = window.setInterval(() => { void heartbeat(); }, 20000);
    const reconnect = () => { void refresh(); void heartbeat(); };
    window.addEventListener("online", reconnect);
    document.addEventListener("visibilitychange", reconnect);
    return () => { alive.current = false; window.clearInterval(poll); window.clearInterval(heart); window.removeEventListener("online", reconnect); document.removeEventListener("visibilitychange", reconnect); };
  }, [id, refresh, storageKey]);
  useEffect(() => { scroll.current?.scrollTo({ top: scroll.current.scrollHeight, behavior: "smooth" }); }, [messages.length]);
  async function submit(type: InterviewEvent["type"], retry?: InterviewEvent) {
    if (!session || sending) return;
    const event: InterviewEvent = retry || { clientEventId: newInterviewKey(), type, expectedVersion: session.version, ...(type === "MESSAGE" ? { content: text.trim() } : {}) };
    if (type === "MESSAGE" && !event.content) return;
    setSending(true);
    setPending(event);
    try { sessionStorage.setItem(storageKey, JSON.stringify(event)); } catch { /* 不依赖本地存储提交命令。 */ }
    try {
      await interviewApi.event(id, event);
      setPending(undefined);
      try { sessionStorage.removeItem(storageKey); } catch { /* 忽略存储不可用。 */ }
      if (type === "MESSAGE") setText("");
      await refresh();
    } catch (e) {
      if (e instanceof ApiError && e.code >= 40000 && e.code < 50000) {
        setPending(undefined);
        try { sessionStorage.removeItem(storageKey); } catch { /* 忽略存储不可用。 */ }
      }
      message.error(e instanceof Error ? e.message : "操作未确认，请恢复原请求，勿重复发送");
      await refresh();
    }
    finally { setSending(false); }
  }
  async function retryJob() {
    if (!job || recovering) return;
    if (retryAttempt.current?.jobId !== job.id) retryAttempt.current = { jobId: job.id, key: newInterviewKey() };
    setRecovering(true);
    try { await interviewApi.retry(id, job.id, retryAttempt.current!.key, job.status === "UNKNOWN"); retryAttempt.current = undefined; await refresh(); }
    catch (e) { message.error(e instanceof Error ? e.message : "重试失败"); }
    finally { setRecovering(false); }
  }
  if (!session && error) return <Result status="warning" title="房间加载失败" subTitle={error} extra={<Button onClick={() => void refresh()}>重试连接</Button>} />;
  if (!session) return <Spin tip="正在恢复面试房间"><div style={{ padding: 64 }} /></Spin>;
  const ended = session.status === "ENDING" || session.status === "ENDED";
  const busy = Boolean(job && ["QUEUED", "RUNNING", "RETRY_WAIT"].includes(job.status));
  const canSend = session.status === "IN_PROGRESS" && !session.activeJobId && !busy && !pending && !error && messages.some((item) => item.role === "ASSISTANT");
  const reportSections = report ? ([['分维度评分', report.scoreDetails], ['优势', report.strengths], ['薄弱点', report.weaknesses], ['回答证据', report.evidence], ['学习建议', report.improvementPlan]] as const).filter(([, value]) => value != null) : [];
  return <main>
    <section className={styles.room}>
      <header className={styles.roomHeader}><h1>{loginUser?.userName || "我"}的模拟面试</h1><div className={styles.meta}><Tag color={ended ? "default" : "blue"}>{labels[session.status] || session.status}</Tag><span>{session.directionCode} · {session.jobCode}</span><span>主问题 {session.questionCount} / {session.maxQuestions}</span><Link href="/user/interviews">面试历史</Link></div></header>
      {error && <div className={styles.alert}><Alert type="warning" showIcon message={`连接异常：${error}`} description="系统会轮询恢复，不会自动重复提交回答。" action={<Button size="small" onClick={() => void refresh()}>重连</Button>} /></div>}
      {pending && <div className={styles.alert}><Alert type="warning" showIcon message="上一操作尚未确认" description="请使用原幂等键恢复请求；服务端会返回已受理的结果，不会重复创建消息。" action={<Button size="small" loading={sending} onClick={() => void submit(pending.type, pending)}>恢复原请求</Button>} /></div>}
      <div className={styles.messages} ref={scroll} aria-live="polite" aria-label="面试对话">
        {!messages.length && <Empty description={session.status === "CREATED" ? "准备好了？点击底部“开始面试”生成第一问。" : "暂无对话记录"} />}
        {messages.map((item) => { const user = item.role === "USER"; return <div className={`${styles.message} ${user ? styles.userMessage : ""}`} key={item.id}><Avatar style={{ flexShrink: 0, background: user ? "#1677ff" : "#13a8a8" }} src={user ? loginUser?.userAvatar || undefined : undefined} icon={user ? <UserOutlined /> : <RobotOutlined />} /><div className={styles.messageBody}><div className={styles.speaker}>{user ? "我" : "面试官"}</div><div className={styles.bubble}>{item.content}</div></div></div>; })}
        {busy && <Space><Spin size="small" /><span>{labels[job!.status]}，请稍候；你仍可结束面试。</span></Space>}
        {job && ["FAILED", "UNKNOWN"].includes(job.status) && <Alert type="error" showIcon message={job.errorMessage || "生成未完成"} description={`${job.outputState === "SAVED" ? "输出已保存，重试只恢复入库，不再调用模型。" : job.status === "UNKNOWN" ? "供应商调用结果不确定，重试可能产生额外费用。" : "可重试此作业，不会重新提交回答；再次调用模型会计费。"} 已尝试 ${job.attemptCount ?? 0}/${job.maxAttempts ?? 0} 次。${job.retryable === false ? "已达尝试上限，可结束面试保留记录。" : ""} 错误码：${job.errorCode || "未知"}`} action={job.retryable !== false && <Popconfirm title={job.status === "UNKNOWN" ? "确认可能重复计费后重试？" : "重新执行失败作业？"} onConfirm={retryJob}><Button loading={recovering}>重试生成</Button></Popconfirm>} />}
      </div>
      <footer className={styles.composer}>
        <div className={styles.controls}><Button type="primary" shape="round" loading={sending && pending?.type === "START"} disabled={session.status !== "CREATED" || sending || !!pending || !!error} onClick={() => void submit("START")}>开始面试</Button><Popconfirm title="确认结束本场面试？" description="结束后不能继续回答，复盘将异步生成。" onConfirm={() => submit("END")} disabled={ended || sending}><Button danger shape="round" disabled={ended || sending}>结束面试</Button></Popconfirm>{ended && <><Tag>{labels[session.reportStatus] || session.reportStatus}</Tag><Button onClick={() => document.getElementById("interview-report")?.scrollIntoView({ behavior: "smooth", block: "start" })}>查看复盘</Button></>}</div>
        <div className={styles.inputRow}><Input.TextArea value={text} onChange={(e) => setText(e.target.value)} placeholder={ended ? "本场面试已结束" : "输入你的回答…"} autoSize={{ minRows: 2, maxRows: 5 }} maxLength={4000} disabled={ended} onKeyDown={(e) => { if (e.key === "Enter" && !e.shiftKey && !e.nativeEvent.isComposing) { e.preventDefault(); if (canSend && !sending) void submit("MESSAGE"); } }} /><Button type="primary" size="large" loading={sending && pending?.type === "MESSAGE"} disabled={!canSend || sending || !text.trim()} onClick={() => void submit("MESSAGE")}>发送</Button></div>
        <div className={styles.hint}>Enter 发送 · Shift + Enter 换行 · 请勿输入敏感信息；关闭页面不等于结束面试。</div>
      </footer>
    </section>
    {!ended && <Alert type="info" showIcon message="复盘在结束面试后生成，显示在本页下方。" description="点击“结束面试”或完成全部主问题；不足三道有效回答也会生成样本不足说明，但不提供总分。" style={{ marginTop: 16 }} />}
    {ended && <Card id="interview-report" className={styles.report} title="面试复盘" extra={<Tag>{labels[session.reportStatus] || session.reportStatus}</Tag>}><Alert type="info" showIcon message="AI 反馈仅供学习参考，不构成招聘结论。" style={{ marginBottom: 16 }} />{report?.overallScore != null && <h2>综合评分：{report.overallScore}</h2>}{report?.sampleSufficient === false && <p>回答样本不足，评分不代表完整能力。</p>}{report?.markdown || report?.content ? <div className={styles.reportText}>{report.markdown || report.content}</div> : report?.summary || reportSections.length ? <div className={styles.reportText}>{report?.summary && <p>{report.summary}</p>}{reportSections.map(([title, value]) => <section key={title}><h3>{title}</h3><ReportValue value={value} /></section>)}</div> : <Empty description={session.reportStatus === "NOT_APPLICABLE" ? "尚未开始，无需生成复盘。" : session.reportStatus === "FAILED" ? "复盘生成或入库失败，请使用对话区的“重试生成”。" : session.reportStatus === "READY" ? "报告已就绪但未读取到内容，请重试刷新。" : "复盘正在排队或生成，系统会自动刷新。"} />}</Card>}
  </main>;
}
export default function InterviewRoomPage({ params }: { params: { id: string } }) { return <InterviewAccess><InterviewRoom key={params.id} id={params.id} /></InterviewAccess>; }
