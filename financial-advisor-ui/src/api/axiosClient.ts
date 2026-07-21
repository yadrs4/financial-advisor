import axios from 'axios';
import type { AxiosError } from 'axios';
import { store } from '../store/store';
import { clearAuthState } from '../store/slices/authSlice';

const axiosClient = axios.create({
  baseURL: import.meta.env.VITE_API_BASE_URL || 'http://localhost:8080',
  withCredentials: true,
});

axiosClient.interceptors.request.use((config) => {
  const csrfToken = store.getState().auth.csrfToken;
  if (csrfToken && config.method !== 'get') {
    config.headers['X-XSRF-TOKEN'] = csrfToken;
  }
  return config;
});

axiosClient.interceptors.response.use(
  (response) => response,
  (error: AxiosError) => {
    if (error.response?.status === 401) {
      // Local state clear only — no real API call. A 401 means the
      // session is already gone server-side; nothing to log out of.
      store.dispatch(clearAuthState());
    }
    return Promise.reject(error);
  }
);

export default axiosClient;