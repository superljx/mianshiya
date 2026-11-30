"use client";

import { useEffect } from "react";
import { useRouter } from "next/navigation";
import { Button, Card, Col, Result, Row, Spin } from "antd";
import ProfileCard from "./components/ProfileCard";
import { useAppSelector } from "@/store/hooks";
import CalendarChart from "./components/CalendarChart";

export default function UserCenterPage() {
  const { loginUser, status } = useAppSelector((state) => state.user);
  const router = useRouter();
  useEffect(() => {
    if (status === "anonymous") router.replace("/user/login?returnUrl=%2Fuser%2Fcenter");
  }, [status, router]);

  if (status === "error") return <Result status="warning" title="暂时无法确认登录状态" extra={<Button onClick={() => window.location.reload()}>重新加载</Button>} />;
  if (status !== "authenticated" || !loginUser) return <div className="loading-state"><Spin tip="正在确认登录状态"><div style={{ padding: 48 }} /></Spin></div>;

  return <main className="page-container">
    <h1 className="page-title">个人中心</h1>
    <Row gutter={[24, 24]} align="top">
      <Col xs={24} md={6}>
        <ProfileCard key={String(loginUser.id)} />
      </Col>
      <Col xs={24} md={18} style={{ minWidth: 0 }}>
        <Card tabList={[{ key: "record", label: "刷题记录" }]} activeTabKey="record">
          <CalendarChart key={String(loginUser.id)} userId={String(loginUser.id)} />
        </Card>
      </Col>
    </Row>
  </main>;
}
