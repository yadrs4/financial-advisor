import axiosClient from './axiosClient';
import type { InsightResult } from '../types';

export const insightApi = {
  getInsights: () => axiosClient.get<InsightResult>('/api/insights').then((r) => r.data),

  refresh: () => axiosClient.post<InsightResult>('/api/insights/refresh').then((r) => r.data),
};