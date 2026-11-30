export interface User {
  id?: string | number;
  userAccount?: string;
  userName?: string;
  userAvatar?: string;
  userRole?: string;
  userProfile?: string;
  phoneNumber?: string | null;
  email?: string | null;
  grade?: string | null;
  workExperience?: string | null;
  expertiseDirection?: string | null;
  createTime?: string;
  updateTime?: string;
}
