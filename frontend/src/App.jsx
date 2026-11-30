import { Link, Navigate, Route, Routes } from 'react-router-dom';
import { useAuth } from './auth';
import Login from './pages/Login';
import Home from './pages/Home';
import AdminQueue from './pages/AdminQueue';
import AdminCase from './pages/AdminCase';

// Route guards are for navigation only; the backend enforces auth and the ADMIN role on every request.
function RequireRole({ role, children }) {
  const { user } = useAuth();
  if (!user) return <Navigate to="/login" replace />;
  if (role && user.role !== role) return <Navigate to="/" replace />;
  return children;
}

export default function App() {
  const { user, logout } = useAuth();
  const home = user?.role === 'ADMIN' ? '/admin' : '/';

  return (
    <>
      <header className="topbar">
        <Link to={home} className="brand">UPI Guard</Link>
        {user && (
          <span className="who">
            {user.email}
            {user.role === 'ADMIN' && <span className="tag">admin</span>}
            <button className="link" onClick={logout}>Log out</button>
          </span>
        )}
      </header>
      <main>
        <Routes>
          <Route path="/login" element={user ? <Navigate to={home} replace /> : <Login />} />
          <Route path="/" element={<RequireRole role="USER"><Home /></RequireRole>} />
          <Route path="/admin" element={<RequireRole role="ADMIN"><AdminQueue /></RequireRole>} />
          <Route path="/admin/cases/:id" element={<RequireRole role="ADMIN"><AdminCase /></RequireRole>} />
          <Route path="*" element={<Navigate to={user ? home : '/login'} replace />} />
        </Routes>
      </main>
    </>
  );
}
