import { useState } from "react";
import { api, setToken, type Me } from "./api";
import { SessionCtx } from "./session";
import Login from "./pages/Login";
import Citizen from "./pages/Citizen";
import Clinician from "./pages/Clinician";
import CommandCenter from "./pages/CommandCenter";
import { Lab, OtherPortal, Registrar, SafetyOffice } from "./pages/Portals";
import { MohRegistrar } from "./pages/Moh";

export default function App() {
  const [me, setMe] = useState<Me | null>(null);
  const [, setTick] = useState(0);

  async function loadMe() {
    setMe(await api<Me>("/me"));
  }

  async function switchPortal(assignmentId: string | null) {
    const r = await api<{ access_token: string }>("/auth/switch", { body: { assignment_id: assignmentId } });
    setToken(r.access_token);
    await loadMe();
  }

  function signOut() {
    setToken(null);
    setMe(null);
  }

  if (!me) return <Login onSignedIn={loadMe} onLang={() => setTick((n) => n + 1)} />;

  const role = me.active_portal.role;
  const screen =
    role === "citizen" ? <Citizen /> :
    role === "doctor" || role === "nurse" ? <Clinician /> :
    role === "planner" ? <CommandCenter /> :
    role === "lab_tech" ? <Lab /> :
    role === "registrar" ? <Registrar /> :
    role === "moh_registrar" ? <MohRegistrar /> :
    role === "safety_officer" ? <SafetyOffice /> :
    <OtherPortal />;

  return (
    <SessionCtx.Provider value={{ me, switchPortal, signOut, refresh: () => setTick((n) => n + 1) }}>
      {screen}
    </SessionCtx.Provider>
  );
}
