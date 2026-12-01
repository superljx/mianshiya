"use client";

import { useEffect, useState } from "react";
import { Alert, Button, Collapse, Descriptions, Space, Table, Typography } from "antd";
import { apiRequest } from "@/lib/request";
import type { AiStatistics } from "@/types/ai";

const metric = (value: unknown) => value == null ? "未知" : String(value);

export default function StatisticsPanel() {
  const [open, setOpen] = useState(false);
  const [refresh, setRefresh] = useState(0);
  const [data, setData] = useState<AiStatistics>();
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState("");

  useEffect(() => {
    if (!open) return;
    const controller = new AbortController();
    setLoading(true);
    setError("");
    void apiRequest<AiStatistics>({ url: "/ai/generation/statistics", params: { days: 7 }, signal: controller.signal, skipAuthRedirect: true }).then((result) => {
      if (!controller.signal.aborted) setData(result);
    }).catch((error: unknown) => {
      if (!controller.signal.aborted) setError(error instanceof Error ? error.message : "统计加载失败");
    }).finally(() => { if (!controller.signal.aborted) setLoading(false); });
    return () => controller.abort();
  }, [open, refresh]);

  return <Collapse onChange={(keys) => setOpen(keys.includes("statistics"))} items={[{
    key: "statistics", label: "AI 聚合指标（最近 7 天，按需刷新）", children: <Space direction="vertical" size="middle" style={{ width: "100%" }}>
      <Button loading={loading} onClick={() => setRefresh((value) => value + 1)}>刷新统计</Button>
      {error && <Alert type="error" showIcon message={error} />}
      {data && <>
        <Descriptions bordered size="small" column={3} items={[
          { key: "backlog", label: "任务积压", children: metric(data.backlog) },
          { key: "outbox", label: "待处理 Outbox", children: metric(data.outboxPending) },
          { key: "latency", label: "调用 P95 延迟（毫秒）", children: metric(data.p95LatencyMs) },
        ]} />
        <Typography.Text strong>调用统计</Typography.Text>
        <Table<AiStatistics["calls"][number]> size="small" dataSource={data.calls ?? []} rowKey={(row) => JSON.stringify([row.provider, row.model, row.promptVersion, row.status])} scroll={{ x: 1300 }} pagination={{ pageSize: 10 }} columns={[
          { title: "提供商", dataIndex: "provider" }, { title: "模型", dataIndex: "model" }, { title: "Prompt 版本", dataIndex: "promptVersion" },
          { title: "状态", dataIndex: "status" }, { title: "调用数", dataIndex: "callCount", render: metric },
          { title: "平均延迟（毫秒）", dataIndex: "averageLatencyMs", render: metric },
          { title: "输入 Tokens", dataIndex: "inputTokens", render: metric }, { title: "输出 Tokens", dataIndex: "outputTokens", render: metric },
          { title: "预估费用", dataIndex: "estimatedCost", render: metric }, { title: "缓存命中", dataIndex: "cacheHits", render: metric },
        ]} />
        <Typography.Text strong>生成质量分布</Typography.Text>
        <Table<AiStatistics["quality"][number]> size="small" dataSource={data.quality ?? []} rowKey={(row) => JSON.stringify([row.directionCode, row.promptVersion, row.itemType, row.status])} scroll={{ x: 650 }} pagination={{ pageSize: 10 }} columns={[
          { title: "方向", dataIndex: "directionCode" }, { title: "Prompt 版本", dataIndex: "promptVersion" }, { title: "类型", dataIndex: "itemType" },
          { title: "状态", dataIndex: "status" }, { title: "执行项数", dataIndex: "itemCount", render: metric },
        ]} />
        <Typography.Text strong>题解审核分布</Typography.Text>
        <Table<AiStatistics["answerReviews"][number]> size="small" dataSource={data.answerReviews ?? []} rowKey="reviewStatus" pagination={false} columns={[
          { title: "审核状态", dataIndex: "reviewStatus" }, { title: "数量", dataIndex: "count", render: metric },
        ]} />
      </>}
    </Space>,
  }]} />;
}
