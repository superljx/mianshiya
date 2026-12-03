"use client";

import { useEffect } from "react";
import { usePathname, useRouter } from "next/navigation";
import { Button, Result, Spin } from "antd";
import { useAppSelector } from "@/store/hooks";

export default function InterviewAccess({ children }: { children: React.ReactNode }) {
  const { status } = useAppSelector((state) => state.user);
  const pathname = usePathname();
  const router = useRouter();
  useEffect(() => {
    if (status === "anonymous") router.replace(`/user/login?returnUrl=${encodeURIComponent(pathname)}`);
  }, [status, pathname, router]);
  if (status === "error") return <Result status="warning" title="无法确认登录状态" subTitle="请检查网络或后端服务后重试。" extra={<Button onClick={() => window.location.reload()}>重新加载</Button>} />;
  if (status !== "authenticated") return <Spin tip="正在确认登录状态"><div style={{ padding: 64 }} /></Spin>;
  return <>{children}</>;
}
