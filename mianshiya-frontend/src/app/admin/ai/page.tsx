"use client";

import { useEffect, useRef, useState } from "react";
import { Alert, App, Button, Card, Checkbox, Descriptions, Drawer, Form, Input, InputNumber, Modal, Popconfirm, Select, Space, Table, Tag, Typography } from "antd";
import type { TableColumnsType } from "antd";
import { apiRequest } from "@/lib/request";
import type { AiConfig, AiGenerationForm, AiItem, AiPage, AiPreview, AiTask } from "@/types/ai";
import StatisticsPanel from "./StatisticsPanel";

const base = "/ai/generation";
const statuses = ["QUEUED", "RUNNING", "SUCCEEDED", "PARTIAL_FAILED", "FAILED", "CANCELED"];
const statusLabels: Record<string, string> = { QUEUED: "排队中", RUNNING: "执行中", SUCCEEDED: "成功", PARTIAL_FAILED: "部分失败", FAILED: "失败", CANCELED: "已取消", DEPENDENCY_FAILED: "依赖失败", CONFLICT: "版本冲突" };
const taskTypes = [{ value: "QUESTIONS", label: "生成题目" }, { value: "ANSWERS", label: "生成题解" }, { value: "QUESTIONS_WITH_ANSWERS", label: "题目与题解" }];
const errorText = (error: unknown) => error instanceof Error ? error.message : "请求失败，请重试";
const statusTag = (status: string) => <Tag color={status === "SUCCEEDED" ? "success" : status.includes("FAILED") || status === "CONFLICT" ? "error" : "processing"}>{statusLabels[status] ?? status}</Tag>;

function usePolledData<T>(url: string | undefined, refresh: number) {
  const [data, setData] = useState<T>();
  const [error, setError] = useState("");
  const [loading, setLoading] = useState(false);
  useEffect(() => {
    if (!url) { setData(undefined); return; }
    const controller = new AbortController();
    let timer: ReturnType<typeof setTimeout>;
    setData(undefined);
    async function load() {
      setLoading(true);
      let delay = 5000;
      try {
        const result = await apiRequest<T>({ url, signal: controller.signal, skipAuthRedirect: true });
        if (!controller.signal.aborted) { setData(result); setError(""); }
      } catch (error: unknown) {
        delay = 15000;
        if (!controller.signal.aborted) setError(errorText(error));
      } finally {
        if (!controller.signal.aborted) { setLoading(false); timer = setTimeout(() => void load(), delay); }
      }
    }
    void load();
    return () => { controller.abort(); clearTimeout(timer); };
  }, [url, refresh]);
  return { data, error, loading };
}

export default function AdminAiPage() {
  const { message } = App.useApp();
  const [form] = Form.useForm<AiGenerationForm>();
  const mode = Form.useWatch("mode", form) ?? "questions";
  const [config, setConfig] = useState<AiConfig>();
  const [configError, setConfigError] = useState("");
  const [configRefresh, setConfigRefresh] = useState(0);
  const [bankSearch, setBankSearch] = useState("");
  const [banks, setBanks] = useState<{ value: string; label: string }[]>([]);
  const [bankLoading, setBankLoading] = useState(false);
  const [bankError, setBankError] = useState("");
  const [submitting, setSubmitting] = useState(false);
  const submitLock = useRef(false);
  const submission = useRef<{ fingerprint: string; key: string }>();
  const [refresh, setRefresh] = useState(0);
  const [pagination, setPagination] = useState({ current: 1, pageSize: 10 });
  const [filter, setFilter] = useState<{ status?: string; taskType?: string }>({});
  const [selectedTask, setSelectedTask] = useState<string>();
  const [itemPagination, setItemPagination] = useState({ current: 1, pageSize: 10 });
  const [busy, setBusy] = useState(false);
  const actionLock = useRef(false);
  const [preview, setPreview] = useState<{ item: AiItem; data: AiPreview }>();
  const [previewLoading, setPreviewLoading] = useState(false);
  const previewRequest = useRef<AbortController>();
  const [comment, setComment] = useState("");
  const [overwrite, setOverwrite] = useState(false);
  const maxCount = Math.max(1, Math.min(config?.maxCount ?? 50, 50));
  const query = new URLSearchParams({ current: String(pagination.current), pageSize: String(pagination.pageSize), ...(filter.status ? { status: filter.status } : {}), ...(filter.taskType ? { taskType: filter.taskType } : {}) });
  const tasks = usePolledData<AiPage<AiTask>>(`${base}/tasks?${query}`, refresh);
  const task = usePolledData<AiTask>(selectedTask ? `${base}/tasks/${encodeURIComponent(selectedTask)}` : undefined, refresh);
  const items = usePolledData<AiPage<AiItem>>(selectedTask ? `${base}/tasks/${encodeURIComponent(selectedTask)}/items?current=${itemPagination.current}&pageSize=${itemPagination.pageSize}` : undefined, refresh);

  useEffect(() => {
    const controller = new AbortController();
    setConfig(undefined);
    setConfigError("");
    void apiRequest<AiConfig>({ url: `${base}/config`, signal: controller.signal, skipAuthRedirect: true }).then((value) => {
      if (!controller.signal.aborted) setConfig(value);
    }).catch((error: unknown) => { if (!controller.signal.aborted) setConfigError(errorText(error)); });
    return () => controller.abort();
  }, [configRefresh]);

  useEffect(() => {
    const controller = new AbortController();
    const timer = setTimeout(() => {
      setBankLoading(true);
      void apiRequest<AiPage<{ id: string; title: string }>>({ url: "/questionBank/list/page", method: "POST", data: { title: bankSearch.trim() || undefined, current: 1, pageSize: 20 }, signal: controller.signal, skipAuthRedirect: true }).then((page) => {
        if (!controller.signal.aborted) { setBanks((page.records ?? []).map((bank) => ({ value: String(bank.id), label: bank.title }))); setBankError(""); }
      }).catch((error: unknown) => { if (!controller.signal.aborted) { setBanks([]); setBankError(errorText(error)); } }).finally(() => { if (!controller.signal.aborted) setBankLoading(false); });
    }, 300);
    return () => { controller.abort(); clearTimeout(timer); };
  }, [bankSearch]);
  useEffect(() => () => previewRequest.current?.abort(), []);

  async function submit(values: AiGenerationForm) {
    if (submitLock.current || !config?.enabled) return;
    const questionIds = Array.from(new Set((values.questionIds ?? "").split(/[,，\s]+/).filter(Boolean)));
    if (values.mode === "answers" && (!questionIds.length || questionIds.length > maxCount || questionIds.some((id) => !/^[1-9]\d*$/.test(id)))) {
      void message.error(`请输入 1～${maxCount} 个有效题目 ID，以逗号分隔`); return;
    }
    const endpoint = values.mode === "answers" ? "answers" : "questions";
    const payload = values.mode === "answers" ? { questionIds, notes: values.notes?.trim() || "", overwriteExisting: !!values.overwriteExisting } : { directionCode: values.directionCode, description: values.description.trim(), count: values.count, questionBankId: values.questionBankId, generateAnswers: values.mode === "combined" || !!values.generateAnswers, notes: values.notes?.trim() || "" };
    const fingerprint = JSON.stringify({ endpoint, payload });
    if (submission.current?.fingerprint !== fingerprint) submission.current = { fingerprint, key: crypto.randomUUID() };
    submitLock.current = true;
    setSubmitting(true);
    try {
      const result = await apiRequest<{ taskId: string; status: string }>({ url: `${base}/${endpoint}`, method: "POST", data: payload, headers: { "Idempotency-Key": submission.current.key }, skipAuthRedirect: true });
      if (config.workerEnabled === false) {
        void message.warning("任务已入队，但当前后端实例的 AI Worker 已停用；需启用执行服务后才会生成");
      } else {
        void message.success("任务已提交，生成内容审核通过后才会公开");
      }
      setSelectedTask(String(result.taskId));
      setItemPagination({ current: 1, pageSize: 10 });
      setRefresh((value) => value + 1);
    } catch (error: unknown) { void message.error(errorText(error)); }
    finally { submitLock.current = false; setSubmitting(false); }
  }

  async function taskAction(action: "retry" | "cancel", id: string) {
    if (actionLock.current) return;
    actionLock.current = true; setBusy(true);
    try {
      await apiRequest({ url: `${base}/tasks/${encodeURIComponent(id)}/${action}`, method: "POST", skipAuthRedirect: true });
      void message.success(action === "retry" ? "已提交失败项重试" : "已申请取消，已保存的结果会保留");
      setRefresh((value) => value + 1);
    } catch (error: unknown) { void message.error(errorText(error)); }
    finally { actionLock.current = false; setBusy(false); }
  }

  async function openPreview(item: AiItem) {
    const id = item.itemType === "ANSWER" ? item.answerVersionId : item.questionId;
    if (!id) return;
    previewRequest.current?.abort();
    const controller = new AbortController();
    previewRequest.current = controller;
    setPreview(undefined); setPreviewLoading(true); setComment(""); setOverwrite(false);
    try {
      const data = await apiRequest<AiPreview>({ url: `${base}/${item.itemType === "ANSWER" ? "answers" : "questions"}/${encodeURIComponent(id)}`, signal: controller.signal, skipAuthRedirect: true });
      if (!controller.signal.aborted) setPreview({ item, data });
    } catch (error: unknown) { if (!controller.signal.aborted) void message.error(errorText(error)); }
    finally { if (!controller.signal.aborted) setPreviewLoading(false); }
  }

  async function review(approved: boolean) {
    if (!preview || actionLock.current) return;
    const { item, data } = preview;
    const expectedVersion = item.itemType === "ANSWER" ? data.questionVersion : data.contentVersion;
    if (expectedVersion === undefined) { void message.error("缺少内容版本，请重新加载预览"); return; }
    const id = item.itemType === "ANSWER" ? item.answerVersionId : item.questionId;
    if (!id) return;
    actionLock.current = true; setBusy(true);
    try {
      await apiRequest({ url: `${base}/${item.itemType === "ANSWER" ? "answers" : "questions"}/${encodeURIComponent(id)}/review`, method: "POST", data: { approved, expectedVersion, comment: comment.trim(), overwriteExisting: overwrite }, skipAuthRedirect: true });
      void message.success(approved ? "审核通过" : "已拒绝该内容"); setPreview(undefined); setRefresh((value) => value + 1);
    } catch (error: unknown) { void message.error(errorText(error)); }
    finally { actionLock.current = false; setBusy(false); }
  }

  const taskColumns: TableColumnsType<AiTask> = [
    { title: "任务 ID", dataIndex: "id", width: 190 },
    { title: "类型", dataIndex: "taskType", render: (value: string) => taskTypes.find((type) => type.value === value)?.label ?? value },
    { title: "状态", dataIndex: "status", render: statusTag },
    { title: "目标", render: (_, row) => row.taskType === "QUESTIONS_WITH_ANSWERS" ? `${row.targetCount} 道题 / ${row.targetCount * 2} 执行项` : `${row.targetCount} 执行项` },
    { title: "成功 / 失败", render: (_, row) => `${row.succeededCount} / ${row.failedCount}` },
    { title: "预估费用", dataIndex: "estimatedCost", render: (value: number | null | undefined) => value == null ? "未知" : value },
    { title: "创建时间", dataIndex: "createTime", width: 190 },
    { title: "操作", render: (_, row) => <Button type="link" onClick={() => { setSelectedTask(String(row.id)); setItemPagination({ current: 1, pageSize: 10 }); }}>查看详情</Button> },
  ];
  const itemColumns: TableColumnsType<AiItem> = [
    { title: "序号", dataIndex: "sequenceNo", width: 65 },
    { title: "类型", dataIndex: "itemType", render: (value: string) => value === "ANSWER" ? "题解" : "题目" },
    { title: "状态", dataIndex: "status", render: statusTag },
    { title: "题目 ID", dataIndex: "questionId", width: 180 },
    { title: "失败原因", render: (_, row) => [row.errorCode, row.errorMessage].filter(Boolean).join("：") || "—" },
    { title: "操作", render: (_, row) => <Button type="link" loading={previewLoading} disabled={!(row.itemType === "ANSWER" ? row.answerVersionId : row.questionId)} onClick={() => void openPreview(row)}>预览 / 审核</Button> },
  ];

  return <Space direction="vertical" size="large" style={{ width: "100%" }}>
    <Typography.Title level={2} style={{ margin: 0 }}>AI 生成管理</Typography.Title>
    <Alert type="info" showIcon message="生成结果不会自动公开；题目和候选题解均需审核。取消任务不会删除已保存内容。" />
    {configError && <Alert type="error" message={configError} action={<Button onClick={() => setConfigRefresh((value) => value + 1)}>重试配置</Button>} />}
    {config && !config.enabled && <Alert type="warning" showIcon message="AI 服务未配置或已停用，暂不能提交新任务，仍可查看和审核已有结果。" />}
    {config?.enabled && config.workerEnabled === false && <Alert type="warning" showIcon message="当前后端实例的 AI Worker 已停用：提交只会入队，不会在本实例调用模型。" description="单实例部署需显式设置 ai.worker-enabled=true 并重启后端；启用后会处理已有积压任务并可能产生费用。多实例部署请确认有独立 Worker 在线。" action={<Button onClick={() => setConfigRefresh((value) => value + 1)}>刷新配置</Button>} />}
    {config?.enabled && config.outboxEnabled === false && <Alert type="info" showIcon message="当前实例未开启 AI Outbox 同步，审核后的搜索索引同步需由其他实例或现有同步流程完成。" />}
    <Card title="提交生成任务" loading={!config && !configError}>
      <Form form={form} layout="vertical" initialValues={{ mode: "questions", directionCode: "JAVA", count: 20, generateAnswers: false, overwriteExisting: false }} onFinish={submit} onValuesChange={() => { submission.current = undefined; }} disabled={submitting || !config?.enabled}>
        <Form.Item label="生成模式" name="mode"><Select options={[{ value: "questions", label: "生成题目" }, { value: "answers", label: "生成题解" }, { value: "combined", label: "题目与题解一起生成" }]} /></Form.Item>
        {mode !== "answers" ? <>
          <Form.Item label="方向" name="directionCode" rules={[{ required: true, message: "请选择方向" }]}><Select options={(config?.directions ?? []).map((direction) => ({ value: direction.code, label: direction.label }))} /></Form.Item>
          <Form.Item label="需求描述" name="description" rules={[{ required: true, whitespace: true, message: "请输入需求描述" }, { max: 2000 }]}><Input.TextArea rows={3} maxLength={2000} showCount /></Form.Item>
          <Form.Item label={`题目数量（1～${maxCount}）`} name="count" rules={[{ required: true }, { type: "integer", min: 1, max: maxCount, message: `数量必须为 1～${maxCount} 的整数` }]}><InputNumber min={1} max={maxCount} precision={0} /></Form.Item>
          <Form.Item label="目标题库" name="questionBankId" validateStatus={bankError ? "error" : undefined} help={bankError || undefined} rules={[{ required: true, message: "请选择题库" }]}><Select showSearch filterOption={false} onSearch={setBankSearch} loading={bankLoading} options={banks} placeholder="输入题库标题远程搜索" notFoundContent={bankLoading ? "搜索中…" : "未找到题库"} /></Form.Item>
          {mode === "questions" && <Form.Item name="generateAnswers" valuePropName="checked"><Checkbox>同时生成候选题解</Checkbox></Form.Item>}
        </> : <>
          <Form.Item label="题目 ID" name="questionIds" rules={[{ required: true, whitespace: true, message: "请输入题目 ID" }]} extra={`使用逗号分隔，最多 ${maxCount} 个，不会把长 ID 转为数字`}><Input.TextArea rows={3} placeholder="例如：1234567890123456789,1234567890123456790" /></Form.Item>
          <Form.Item name="overwriteExisting" valuePropName="checked"><Checkbox>允许覆盖已有答案（仍需审核确认，不会直接覆盖）</Checkbox></Form.Item>
        </>}
        <Form.Item label="补充说明（可选）" name="notes" rules={[{ max: 2000 }]}><Input.TextArea rows={2} maxLength={2000} showCount /></Form.Item>
        <Button type="primary" htmlType="submit" loading={submitting}>提交生成任务</Button>
        <Typography.Paragraph type="secondary" style={{ marginTop: 12, marginBottom: 0 }}>请求失败后直接再次提交会复用幂等键；修改表单会创建新的请求。成功后再次提交未修改的表单仅返回原任务。</Typography.Paragraph>
      </Form>
    </Card>
    <Card title="生成任务" extra={<Button onClick={() => setRefresh((value) => value + 1)} loading={tasks.loading}>刷新</Button>}>
      <Space wrap style={{ marginBottom: 16 }}>
        <Select allowClear placeholder="全部状态" style={{ width: 160 }} options={statuses.map((status) => ({ value: status, label: statusLabels[status] }))} onChange={(status: string | undefined) => { setFilter((value) => ({ ...value, status })); setPagination((value) => ({ ...value, current: 1 })); }} />
        <Select allowClear placeholder="全部类型" style={{ width: 180 }} options={taskTypes} onChange={(taskType: string | undefined) => { setFilter((value) => ({ ...value, taskType })); setPagination((value) => ({ ...value, current: 1 })); }} />
        <Typography.Text type="secondary">每 5 秒刷新；请求失败后退避至 15 秒</Typography.Text>
      </Space>
      {tasks.error && <Alert type="error" message={tasks.error} style={{ marginBottom: 16 }} />}
      <Table<AiTask> rowKey="id" columns={taskColumns} dataSource={tasks.data?.records ?? []} loading={tasks.loading && !tasks.data} scroll={{ x: 1200 }} pagination={{ ...pagination, total: Number(tasks.data?.total ?? 0), showSizeChanger: true, pageSizeOptions: [10, 20, 50], onChange: (current, pageSize) => setPagination({ current, pageSize }) }} />
    </Card>
    <StatisticsPanel />
    <Drawer title="任务详情与逐项结果" open={!!selectedTask} width={1100} onClose={() => setSelectedTask(undefined)}>
      {task.error && <Alert type="error" message={task.error} />}
      {task.data && <>
        <Descriptions bordered size="small" column={2} items={[
          { key: "id", label: "任务 ID", children: task.data.id }, { key: "status", label: "状态", children: statusTag(task.data.status) },
          { key: "target", label: "目标数量", children: task.data.taskType === "QUESTIONS_WITH_ANSWERS" ? `${task.data.targetCount} 道题 / ${task.data.targetCount * 2} 执行项` : `${task.data.targetCount} 执行项` }, { key: "success", label: "成功 / 失败", children: `${task.data.succeededCount} / ${task.data.failedCount}` },
          { key: "questions", label: "题目成功数", children: task.data.questionSucceededCount ?? (task.data.stageCounts ? task.data.stageCounts.filter((stage) => stage.itemType === "QUESTION" && stage.status === "SUCCEEDED").reduce((sum, stage) => sum + Number(stage.count), 0) : "—") }, { key: "answers", label: "题解成功数", children: task.data.answerSucceededCount ?? (task.data.stageCounts ? task.data.stageCounts.filter((stage) => stage.itemType === "ANSWER" && stage.status === "SUCCEEDED").reduce((sum, stage) => sum + Number(stage.count), 0) : "—") },
          { key: "cost", label: "预估费用", children: task.data.estimatedCost ?? "未知" },
        ]} />
        <Space style={{ margin: "16px 0" }}>
          <Button onClick={() => setRefresh((value) => value + 1)}>刷新详情</Button>
          <Popconfirm title="仅重试失败项？" description="已成功的结果不会重新生成，重试仍受预算限制。" onConfirm={() => taskAction("retry", task.data!.id)}><Button loading={busy} disabled={!["FAILED", "PARTIAL_FAILED"].includes(task.data.status)}>重试失败项</Button></Popconfirm>
          <Popconfirm title="确定取消任务？" description="已发出的请求可能继续完成，已保存结果将保留。" onConfirm={() => taskAction("cancel", task.data!.id)}><Button danger loading={busy} disabled={!["QUEUED", "RUNNING"].includes(task.data.status)}>取消任务</Button></Popconfirm>
        </Space>
      </>}
      {items.error && <Alert type="error" message={items.error} />}
      <Table<AiItem> rowKey="id" columns={itemColumns} dataSource={items.data?.records ?? []} loading={items.loading && !items.data} scroll={{ x: 900 }} pagination={{ ...itemPagination, total: Number(items.data?.total ?? 0), showSizeChanger: true, pageSizeOptions: [10, 20, 50], onChange: (current, pageSize) => setItemPagination({ current, pageSize }) }} />
    </Drawer>
    <Modal title={preview?.item.itemType === "ANSWER" ? "候选题解预览与审核" : "题目预览与审核"} open={!!preview} width={850} onCancel={() => { if (!busy) setPreview(undefined); }} maskClosable={!busy} closable={!busy} footer={<Space><Button disabled={busy} onClick={() => setPreview(undefined)}>关闭</Button><Popconfirm title="确定拒绝该内容？" onConfirm={() => review(false)}><Button danger loading={busy} disabled={preview?.data.reviewStatus !== "PENDING"}>拒绝</Button></Popconfirm><Popconfirm title="确定审核通过并发布？" description={preview?.item.itemType === "ANSWER" && overwrite ? "已勾选允许覆盖现有答案，请确认候选内容。" : "后端将校验内容版本及已有答案保护。"} onConfirm={() => review(true)}><Button type="primary" loading={busy} disabled={preview?.data.reviewStatus !== "PENDING"}>审核通过</Button></Popconfirm></Space>}>
      {preview && <Space direction="vertical" style={{ width: "100%" }}>
        <Typography.Text>审核状态：{preview.data.reviewStatus}；版本：{preview.item.itemType === "ANSWER" ? preview.data.questionVersion : preview.data.contentVersion}</Typography.Text>
        {preview.data.title && <Typography.Title level={4}>{preview.data.title}</Typography.Title>}
        <Alert type="info" message="以下以安全纯文本展示内容 / Markdown 原文，不执行 HTML 或外部脚本。" />
        <pre style={{ whiteSpace: "pre-wrap", overflowWrap: "anywhere", maxHeight: "50vh", overflow: "auto", background: "#f5f5f5", padding: 16, width: "100%" }}>{preview.data.markdown ?? preview.data.content ?? "无内容"}</pre>
        <Input.TextArea value={comment} onChange={(event) => setComment(event.target.value)} maxLength={2000} rows={2} placeholder="审核意见（可选）" disabled={busy} />
        {preview.item.itemType === "ANSWER" && <Checkbox checked={overwrite} disabled={busy} onChange={(event) => setOverwrite(event.target.checked)}>明确允许审核通过后覆盖已有答案</Checkbox>}
      </Space>}
    </Modal>
  </Space>;
}
