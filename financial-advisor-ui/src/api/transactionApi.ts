import axiosClient from './axiosClient';
import type { PagedResponse, TransactionRequest, TransactionResponse ,CsvImportResponse } from '../types';

export const transactionApi = {
  getTransactions: (page = 0, size = 20, startDate?: string, endDate?: string) =>
    axiosClient
      .get<PagedResponse<TransactionResponse>>('/api/transactions', {
        params: { page, size, startDate, endDate },
      })
      .then((r) => r.data),

  createTransaction: (request: TransactionRequest, idempotencyKey: string) =>
    axiosClient
      .post<TransactionResponse>('/api/transactions', request, {
        headers: { 'Idempotency-Key': idempotencyKey },
      })
      .then((r) => r.data),

  updateTransaction: (id: string, request: TransactionRequest) =>
    axiosClient
      .put<TransactionResponse>(`/api/transactions/${id}`, request)
      .then((r) => r.data),

  deleteTransaction: (id: string) =>
    axiosClient.delete<void>(`/api/transactions/${id}`).then((r) => r.data),

  importCsv: async (file: File, idempotencyKey: string): Promise<CsvImportResponse> => {
    const csvContent = await file.text();
    return axiosClient
      .post<CsvImportResponse>('/api/transactions/import', csvContent, {
        headers: { 'Content-Type': 'text/plain' ,'Idempotency-Key': idempotencyKey },
        
      })
      .then((r) => r.data);
  },
};