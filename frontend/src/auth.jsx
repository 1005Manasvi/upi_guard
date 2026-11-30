import { createContext, useCallback, useContext, useEffect, useState } from 'react';
import { api, decodeToken, setUnauthorizedHandler, tokenStore } from './api';

const AuthContext = createContext(null);

function initialUser() {
  const token = tokenStore.get();
  const user = token && decodeToken(token);
  if (!user) tokenStore.clear();
  return user || null;
}

export function AuthProvider({ children }) {
  const [user, setUser] = useState(initialUser);

  const logout = useCallback(() => {
    tokenStore.clear();
    setUser(null);
  }, []);

  const acceptToken = (res) => {
    tokenStore.set(res.accessToken);
    const u = decodeToken(res.accessToken);
    setUser(u);
    return u;
  };

  const login = async (email, password) =>
    acceptToken(await api('/auth/login', { method: 'POST', body: { email, password } }));

  const register = async (fullName, email, password) =>
    acceptToken(await api('/auth/register', { method: 'POST', body: { fullName, email, password } }));

  // Any 401 on an authenticated call (expired or revoked token) logs out.
  useEffect(() => setUnauthorizedHandler(logout), [logout]);

  // Log out exactly when the token expires instead of waiting for a failing request.
  useEffect(() => {
    if (!user) return;
    const t = setTimeout(logout, user.exp * 1000 - Date.now());
    return () => clearTimeout(t);
  }, [user, logout]);

  return (
    <AuthContext.Provider value={{ user, login, register, logout }}>{children}</AuthContext.Provider>
  );
}

export const useAuth = () => useContext(AuthContext);
