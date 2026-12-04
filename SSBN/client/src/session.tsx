import { createContext, useContext } from "react";
import type { Me } from "./api";

export interface Session {
  me: Me;
  switchPortal: (assignmentId: string | null) => Promise<void>;
  signOut: () => void;
  refresh: () => void; // re-render after a language change
}
export const SessionCtx = createContext<Session>(null as unknown as Session);
export const useSession = () => useContext(SessionCtx);
