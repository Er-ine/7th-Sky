import { Capacitor } from '@capacitor/core';

export async function api(path, { method = 'GET', body, token } = {}) {
  const baseUrl = String(import.meta.env?.VITE_API_BASE_URL || '').replace(/\/$/, '');
  if (Capacitor.isNativePlatform() && !baseUrl) {
    const error = new Error('The staff app has no API server configured. Set VITE_API_BASE_URL to the restaurant server HTTPS URL and rebuild the app.');
    error.status = 0;
    throw error;
  }
  let response;
  try {
    response = await fetch(`${baseUrl}${path}`, {
      method,
      headers: {
        ...(body ? { 'Content-Type': 'application/json' } : {}),
        ...(token ? { Authorization: `Bearer ${token}` } : {}),
      },
      body: body ? JSON.stringify(body) : undefined,
    });
  } catch {
    const error = new Error('Could not reach the server. Check your connection and try again.');
    error.status = 0;
    throw error;
  }
  let data = null;
  try {
    data = await response.json();
  } catch {
    data = null;
  }
  if (!response.ok) {
    const error = new Error(data?.error || `Server request failed with status ${response.status}.`);
    error.status = response.status;
    throw error;
  }
  if (response.status !== 204 && data === null) {
    const error = new Error('The server returned an invalid response. Check the API URL and try again.');
    error.status = 502;
    throw error;
  }
  return data;
}