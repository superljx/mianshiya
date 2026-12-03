"use client";

import { useCallback, useEffect, useState } from "react";
import Link from "next/link";
import { Alert, Button, Card, Empty, Select, Space, Table, Tag } from "antd";
import InterviewAccess from "@/components/InterviewAccess";
import { interviewApi, interviewStatusLabels as labels, type InterviewConfig, type InterviewPage } from "@/api/interviews";

function InterviewHistory() {
  const [data, setData] = useState<InterviewPage>({ records: [], total: 0 });
  const [config, setConfig] = useState<InterviewConfig>();
  const [current, setCurrent] = useState(1);
  const [status, setStatus] = useState<string>();
  const [direction, setDirection] = useState<string>();
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState("");
  const load = useCallback(async () => {
    setLoading(true);
    try { const page = await interviewApi.list({ current, pageSize: 10, status, directionCode: direction }); setData(page); setError(""); }
    catch (e) { setError(e instanceof Error ? e.message : "历史记录加载失败"); }
    finally { setLoading(false); }
  }, [current, status, direction]);
  useEffect(() => { void load(); }, [load]);
  useEffect(() => { interviewApi.config().then(setConfig).catch(() => undefined); }, []);
  return <main className="page-container"><Space style={{ display: "flex", justifyContent: "space-between", marginBottom: 20 }}><h1 className="page-title">我的面试历史</h1><Link href="/interviews"><Button type="primary">新建面试</Button></Link></Space><Card>
    <Space wrap style={{ marginBottom: 20 }}>
      <Select allowClear placeholder="全部状态" style={{ width: 140 }} value={status} options={["CREATED", "IN_PROGRESS", "ENDING", "ENDED"].map((value) => ({ value, label: labels[value] }))} onChange={(value) => { setStatus(value); setCurrent(1); }} />
      <Select allowClear placeholder="全部方向" style={{ width: 160 }} value={direction} options={config?.directions.map((item) => ({ value: item.code, label: item.label }))} onChange={(value) => { setDirection(value); setCurrent(1); }} />
      <Button onClick={() => void load()} loading={loading}>刷新</Button>
    </Space>
    {error && <Alert type="warning" showIcon message={error} style={{ marginBottom: 16 }} />}
    <Table rowKey="id" loading={loading} dataSource={data.records} scroll={{ x: 720 }} locale={{ emptyText: <Empty description={error ? "暂时无法加载记录" : "暂无面试记录"} /> }} pagination={{ current, total: data.total, pageSize: 10, showSizeChanger: false, onChange: setCurrent }} columns={[
      { title: "技术方向 / 岗位", render: (_, row) => <div>{row.directionCode}<div className="page-description">{row.jobCode}</div></div> },
      { title: "状态", dataIndex: "status", render: (value: string) => <Tag>{labels[value] || value}</Tag> },
      { title: "主问题", render: (_, row) => `${row.questionCount} / ${row.maxQuestions}` },
      { title: "复盘", dataIndex: "reportStatus", render: (value: string) => labels[value] || value },
      { title: "创建时间", dataIndex: "createdAt", render: (value?: string) => value ? value.replace("T", " ") : "—" },
      { title: "操作", render: (_, row) => <Link href={`/interviews/${encodeURIComponent(row.id)}`}><Button type="link">{row.status === "ENDED" ? "查看面试 / 复盘" : "继续面试"}</Button></Link> },
    ]} />
  </Card></main>;
}
export default function InterviewHistoryPage() { return <InterviewAccess><InterviewHistory /></InterviewAccess>; }
