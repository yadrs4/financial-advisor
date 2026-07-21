import axiosClient from './axiosClient';
import type { PlaidLinkTokenResponse, PlaidStatusResponse } from '../types';

export const plaidApi = {
  createLinkToken: () =>
    axiosClient.post<PlaidLinkTokenResponse>('/api/plaid/link-token').then((r) => r.data),

  exchangePublicToken: (publicToken: string) =>
    axiosClient
      .post<PlaidStatusResponse>('/api/plaid/exchange-token', { publicToken })
      .then((r) => r.data), 


  disconnect: () => axiosClient.post<PlaidStatusResponse>('/api/plaid/disconnect').then((r) => r.data),

  reactivate: () => axiosClient.post<PlaidStatusResponse>('/api/plaid/reactivate').then((r) => r.data),

  getStatus: () => axiosClient.get<PlaidStatusResponse>('/api/plaid/status').then((r) => r.data),

  createUpdateModeLinkToken: () => axiosClient.post<PlaidLinkTokenResponse>('/api/plaid/update-link-token').then((r) => r.data),

};