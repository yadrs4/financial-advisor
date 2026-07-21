import axiosClient from './axiosClient';
import type { AlertPreferenceRequest, AlertPreferenceResponse, AlertResponse } from '../types';

export const alertApi = {
  getAlerts: (month?: string) =>
    axiosClient
      .get<AlertResponse[]>('/api/alerts', { params: month ? { month } : {} })
      .then((r) => r.data),

  getPreferences: () =>
    axiosClient.get<AlertPreferenceResponse>('/api/alerts/preferences').then((r) => r.data),

  updatePreferences: (request: AlertPreferenceRequest) =>
    axiosClient
      .put<AlertPreferenceResponse>('/api/alerts/preferences', request)
      .then((r) => r.data),
};