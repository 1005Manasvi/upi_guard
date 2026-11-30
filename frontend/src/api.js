// Thin fetch wrapper: adds the JWT, parses JSON, and turns error responses into ApiError.

const TOKEN_KEY = 'upiguard.token';

export const tokenStore = {
  get: () => sessionStorage.getItem(TOKEN_KEY),
  set: (t) => sessionStorage.setItem(TOKEN_KEY, t),
  clear: () => sessionStorage.removeItem(TOKEN_KEY),
};

export class ApiError extends Error {
  constructor(status, body) {
    super(messageFrom(status, body));
    this.status = status;
    this.body = body;
  }
}

// Spring returns ProblemDetail ({detail, errors?}) for errors; show the most specific text.
function messageFrom(status, body) {
  if (body?.errors) return Object.entries(body.errors).map(([f, m]) => `${f}: ${m}`).join('; ');
  if (body?.detail) return body.detail;
  if (status === 401) return 'Your session has ended. Please log in again.';
  if (status === 403) return 'You are not allowed to do that.';
  return `Request failed (${status})`;
}

let onUnauthorized = () => {};
export const setUnauthorizedHandler = (fn) => { onUnauthorized = fn; };

export async function api(path, { method = 'GET', body, headers = {} } = {}) {
  const token = tokenStore.get();
  const res = await fetch(`/api${path}`, {
    method,
    headers: {
      ...(body !== undefined && { 'Content-Type': 'application/json' }),
      ...(token && { Authorization: `Bearer ${token}` }),
      ...headers,
    },
    body: body === undefined ? undefined : JSON.stringify(body),
  });

  const text = await res.text();
  let data = null;
  try {
    data = text ? JSON.parse(text) : null;
  } catch {
    // Not JSON: a proxy error page (502/504) rather than an answer from the backend.
    if (res.ok) throw new ApiError(res.status, { detail: 'Unexpected response from the server.' });
    data = { detail: `The server is temporarily unavailable (${res.status}). Please try again in a moment.` };
  }

  if (res.status === 401 && token) onUnauthorized();
  if (!res.ok) throw new ApiError(res.status, data);
  return data;
}

/** Reads the JWT payload for display and routing. The server re-checks the signature and role on every call. */
export function decodeToken(token) {
  try {
    const part = token.split('.')[1].replace(/-/g, '+').replace(/_/g, '/');
    const json = decodeURIComponent(
      [...atob(part)].map((c) => '%' + c.charCodeAt(0).toString(16).padStart(2, '0')).join(''),
    );
    const claims = JSON.parse(json);
    if (claims.exp * 1000 <= Date.now()) return null;
    return { email: claims.email, role: claims.scope, exp: claims.exp };
  } catch {
    return null;
  }
}

export const formatTime = (iso) =>
  new Date(iso).toLocaleString('en-IN', { dateStyle: 'medium', timeStyle: 'short' });
