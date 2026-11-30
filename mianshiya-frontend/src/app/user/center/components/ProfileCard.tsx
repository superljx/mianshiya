"use client";

import { useEffect, useRef, useState } from "react";
import { App, Avatar, Button, Card, Descriptions, Form, Input, Modal, Typography } from "antd";
import { EditOutlined, UserOutlined } from "@ant-design/icons";
import { useAppDispatch, useAppSelector } from "@/store/hooks";
import { setLoginUser } from "@/store/userSlice";
import { apiRequest } from "@/lib/request";
import type { User } from "@/types/user";

type ProfileFields = Pick<User, "phoneNumber" | "email" | "grade" | "workExperience" | "expertiseDirection">;
const fields: { key: keyof ProfileFields; label: string; max: number; multiline?: boolean }[] = [
  { key: "phoneNumber", label: "手机号", max: 20 },
  { key: "email", label: "邮箱", max: 256 },
  { key: "grade", label: "年级", max: 50 },
  { key: "workExperience", label: "工作经验", max: 512, multiline: true },
  { key: "expertiseDirection", label: "擅长方向", max: 512, multiline: true },
];

export default function ProfileCard() {
  const user = useAppSelector((state) => state.user.loginUser);
  const dispatch = useAppDispatch();
  const { message } = App.useApp();
  const [form] = Form.useForm<ProfileFields>();
  const [open, setOpen] = useState(false);
  const [saving, setSaving] = useState(false);
  const busy = useRef(false);
  const currentUserId = useRef(user?.id);
  currentUserId.current = user?.id;
  const mounted = useRef(true);
  useEffect(() => { mounted.current = true; return () => { mounted.current = false; }; }, []);
  if (!user) return null;

  function edit() {
    form.resetFields();
    const values: ProfileFields = {};
    fields.forEach(({ key }) => { values[key] = user?.[key] ?? ""; });
    form.setFieldsValue(values);
    setOpen(true);
  }

  async function save(values: ProfileFields) {
    if (busy.current || !user) return;
    busy.current = true;
    setSaving(true);
    const id = user.id;
    const data: ProfileFields = {};
    fields.forEach(({ key }) => { data[key] = values[key]?.trim() ?? ""; });
    try {
      const success = await apiRequest<boolean>({ url: "/user/update/my", method: "POST", data });
      if (!success) throw new Error("资料未保存，请重试");
      if (!mounted.current || String(currentUserId.current) !== String(id)) return;
      // 用返回后的登录用户刷新服务端资料；刷新失败也保留已确认保存的新字段。
      dispatch(setLoginUser({ ...user, ...data }));
      setOpen(false);
      void message.success("个人资料已保存");
      try {
        const fresh = await apiRequest<User>({ url: "/user/get/login", skipAuthRedirect: true });
        if (mounted.current && String(currentUserId.current) === String(id) && String(fresh.id) === String(id)) dispatch(setLoginUser(fresh));
      } catch {
        void message.warning("保存成功，资料刷新失败；已保留本次修改");
      }
    } catch (cause: unknown) {
      void message.error(cause instanceof Error ? cause.message : "保存失败，请稍后重试");
    } finally { busy.current = false; setSaving(false); }
  }

  return <>
    <Card title="个人信息" extra={<Button type="link" size="small" icon={<EditOutlined />} onClick={edit}>编辑</Button>}>
      <div style={{ textAlign: "center" }}>
        <Avatar size={80} src={user.userAvatar || undefined} icon={<UserOutlined />} />
        <Typography.Title level={4}>{user.userName || "用户"}</Typography.Title>
        <Typography.Paragraph type="secondary" style={{ overflowWrap: "anywhere" }}>{user.userProfile || "这个人很忙，还没有填写个人简介。"}</Typography.Paragraph>
      </div>
      <Descriptions column={1} size="small" layout="vertical" styles={{ content: { overflowWrap: "anywhere", whiteSpace: "pre-wrap" } }} items={fields.map(({ key, label }) => ({ key, label, children: user[key]?.trim() || <Typography.Text type="secondary">未填写</Typography.Text> }))} />
    </Card>
    <Modal title="编辑个人信息" open={open} forceRender confirmLoading={saving} maskClosable={!saving} closable={!saving} cancelButtonProps={{ disabled: saving }} onCancel={() => { if (!busy.current) setOpen(false); }} onOk={() => form.submit()} okText="保存" cancelText="取消">
      <Typography.Paragraph type="secondary">以下信息均为选填，清空后保存可移除原内容。</Typography.Paragraph>
      <Form form={form} layout="vertical" disabled={saving} onFinish={(values) => void save(values)}>
        {fields.map(({ key, label, max, multiline }) => <Form.Item key={key} name={key} label={label} rules={[
          { max, message: `${label}最多${max}个字符`, transform: (value) => typeof value === "string" ? value.trim() : value },
          ...(key === "email" ? [{ type: "email" as const, message: "请输入有效的邮箱地址", transform: (value: unknown) => typeof value === "string" ? value.trim() : value }] : []),
          ...(key === "phoneNumber" ? [{ pattern: /^\+?[0-9]{6,20}$/, message: "请输入6至20位数字手机号，可带加号国际区号，总长不超过20字符", transform: (value: unknown) => typeof value === "string" ? value.trim() : value }] : []),
        ]}>{multiline ? <Input.TextArea rows={3} maxLength={max} showCount /> : <Input maxLength={max} allowClear autoComplete={key === "email" ? "email" : key === "phoneNumber" ? "tel" : "off"} />}</Form.Item>)}
      </Form>
    </Modal>
  </>;
}
