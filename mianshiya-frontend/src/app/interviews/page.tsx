"use client";

import { useEffect, useRef, useState } from "react";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { Alert, App, Button, Card, Col, Form, InputNumber, Result, Row, Select, Spin } from "antd";
import InterviewAccess from "@/components/InterviewAccess";
import { interviewApi, newInterviewKey, type InterviewConfig, type InterviewCreate, type InterviewOption } from "@/api/interviews";
import styles from "./interviews.module.css";

function InterviewSetup() {
  const [config, setConfig] = useState<InterviewConfig>();
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  const createAttempt = useRef<{ payload: string; key: string }>();
  const router = useRouter();
  const { message } = App.useApp();
  const [form] = Form.useForm<InterviewCreate>();
  const experience = Form.useWatch("experienceType", form);
  const direction = Form.useWatch("directionCode", form);
  const optionLabels: Record<string, string> = { GRADUATE: "应届毕业生", YEARS: "有工作经验", EASY: "基础", MEDIUM: "中等", HARD: "进阶", FRIENDLY: "友好引导", PROFESSIONAL: "专业严谨", STRICT: "严格追问" };
  const codeOptions = (values: string[]) => values.map((value) => ({ value, label: optionLabels[value] || value }));
  useEffect(() => { interviewApi.config().then(setConfig).catch((e: Error) => setError(e.message)); }, []);
  async function submit(values: InterviewCreate) {
    if (busy) return;
    values = { ...values, experienceYears: values.experienceType === "GRADUATE" ? undefined : values.experienceYears };
    const payload = JSON.stringify(values);
    if (createAttempt.current?.payload !== payload) createAttempt.current = { payload, key: newInterviewKey() };
    setBusy(true);
    try {
      const session = await interviewApi.create(values, createAttempt.current!.key);
      router.push(`/interviews/${encodeURIComponent(session.id)}`);
    } catch (e) { message.error(e instanceof Error ? e.message : "创建失败，请重试"); setBusy(false); }
  }
  if (error) return <Result status="warning" title="面试配置加载失败" subTitle={error} extra={<Button onClick={() => window.location.reload()}>重新加载</Button>} />;
  if (!config) return <Spin tip="加载可用面试配置"><div style={{ padding: 64 }} /></Spin>;
  const options = (values: InterviewOption[] = []) => values.map((value) => ({ value: value.code, label: value.label }));
  return <main className={styles.setup}>
    <div className={styles.heading}><div><h1 className="page-title">AI 模拟面试</h1><div className="page-description">按你的目标岗位练习，在真实对话后获得复盘建议。</div></div><Link href="/user/interviews"><Button>面试历史</Button></Link></div>
    <Card title="配置本次面试">
      {!config.enabled && <Alert showIcon type="warning" message="模拟面试暂未开放" style={{ marginBottom: 20 }} />}
      {config.enabled && (!config.workerEnabled || config.paidCallsEnabled === false) && <Alert showIcon type="warning" message="生成服务尚未开放，创建房间不会自动调用模型。" style={{ marginBottom: 20 }} />}
      <Form form={form} layout="vertical" onFinish={submit} initialValues={{ maxQuestions: Math.min(10, config.maxQuestions), experienceYears: 1 }} disabled={busy || !config.enabled}>
        <Row gutter={20}>
          <Col xs={24} sm={12}><Form.Item name="directionCode" label="技术方向" rules={[{ required: true, message: "请选择技术方向" }]}><Select options={options(config.directions)} placeholder="选择技术方向" onChange={() => form.setFieldValue("jobCode", undefined)} /></Form.Item></Col>
          <Col xs={24} sm={12}><Form.Item name="jobCode" label="目标岗位" rules={[{ required: true, message: "请选择岗位" }]}><Select options={options(config.directions.find((item) => item.code === direction)?.jobs)} placeholder="选择目标岗位" /></Form.Item></Col>
          <Col xs={24} sm={12}><Form.Item name="experienceType" label="经验阶段" rules={[{ required: true, message: "请选择经验阶段" }]}><Select options={codeOptions(config.experienceTypes)} placeholder="选择经验阶段" /></Form.Item></Col>
          <Col xs={24} sm={12}><Form.Item name="experienceYears" label="工作年限" rules={[{ required: experience === "YEARS", message: "请输入工作年限" }]}><InputNumber min={1} max={30} disabled={busy || !config.enabled || experience !== "YEARS"} style={{ width: "100%" }} /></Form.Item></Col>
          <Col xs={24} sm={12}><Form.Item name="difficulty" label="面试难度" rules={[{ required: true, message: "请选择难度" }]}><Select options={codeOptions(config.difficulties)} placeholder="选择难度" /></Form.Item></Col>
          <Col xs={24} sm={12}><Form.Item name="interviewerStyle" label="面试官风格" rules={[{ required: true, message: "请选择风格" }]}><Select options={codeOptions(config.styles)} placeholder="选择风格" /></Form.Item></Col>
          <Col span={24}><Form.Item name="maxQuestions" label="主问题数量" rules={[{ required: true, message: "请输入问题数量" }]}><InputNumber min={1} max={config.maxQuestions} /></Form.Item></Col>
        </Row>
        <Alert type="info" showIcon message="隐私与使用提示" description="对话将保存于你的个人面试记录中。请勿输入密码、联系方式、商业机密等敏感信息。AI 反馈仅用于学习，不是招聘或录用结论。创建后需点击“开始面试”才发起生成。" style={{ marginBottom: 24 }} />
        <Button type="primary" htmlType="submit" loading={busy}>创建面试房间</Button>
      </Form>
    </Card>
  </main>;
}
export default function InterviewsPage() { return <InterviewAccess><InterviewSetup /></InterviewAccess>; }
