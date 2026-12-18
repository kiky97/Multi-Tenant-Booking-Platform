import axios from 'axios';

const api = axios.create({ baseURL: import.meta.env.VITE_API_URL ?? '/api/v1' });

api.interceptors.request.use((config) => {
  const token = localStorage.getItem('accessToken');
  const organizationId = localStorage.getItem('organizationId');
  if (token) config.headers.Authorization = `Bearer ${token}`;
  if (organizationId) config.headers['X-Organization-Id'] = organizationId;
  return config;
});

export default api;

// An expired or revoked console token: drop the session and go back to the login page,
// instead of leaving every console page failing with errors.
api.interceptors.response.use(undefined, (error) => {
  const sentToken = Boolean(error?.config?.headers?.Authorization);
  if (error?.response?.status === 401 && sentToken && window.location.pathname.startsWith('/console')) {
    localStorage.removeItem('accessToken');
    localStorage.removeItem('role');
    localStorage.removeItem('organizationId');
    window.location.assign('/console/login');
  }
  return Promise.reject(error);
});
