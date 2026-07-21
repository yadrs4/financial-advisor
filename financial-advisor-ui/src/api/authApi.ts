import axiosClient from './axiosClient';
import type { SessionResponse } from '../types';

export const authApi = {
  login: (email: string, password: string) =>
    axiosClient.post<SessionResponse>('/auth/login', { email, password }).then((r) => r.data),

  logout: () => axiosClient.post<void>('/auth/logout').then((r) => r.data),

  getSession: () => axiosClient.get<SessionResponse>('/auth/session').then((r) => r.data),
};