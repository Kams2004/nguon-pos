import { useEffect } from "react";
import { clearSession, getOrCreateTerminalId, loadSession, type Session } from "../offline/session";
import { api } from "../api/client";
import { isEdgeMode } from "../platform";

/**
 * A till session ends by itself after this long without anyone touching the
 * till (touch, click, key) — a cashier who walks away, or a till switched
 * off without logging out, never leaves an open account behind.
 */
export const IDLE_LIMIT_MS = 10 * 60_000;
const KEY = "nguon-pos.lastActivity";

export function markActivity(at = Date.now()): void {
  try {
    localStorage.setItem(KEY, String(at));
  } catch {
    /* storage blocked: the in-page timer still applies */
  }
}

function lastActivity(): number | null {
  try {
    const v = Number(localStorage.getItem(KEY));
    return Number.isFinite(v) && v > 0 ? v : null;
  } catch {
    return null;
  }
}

/** The saved session — unless it is a till session left idle (e.g. the computer was switched off). */
export function loadActiveSession(): Session | null {
  const s = loadSession();
  if (s?.assignedGateId) {
    const last = lastActivity();
    if (last === null || Date.now() - last > IDLE_LIMIT_MS) {
      // A browser till tells central the session is over (a desktop till's server does it itself).
      if (!isEdgeMode() && s.bootstrap) api.terminalLogout(s.token, getOrCreateTerminalId()).catch(() => {});
      clearSession();
      return null;
    }
  }
  return s;
}

/** Logs a till session out after IDLE_LIMIT_MS without activity. */
export function useIdleLogout(active: boolean, logout: () => void): void {
  useEffect(() => {
    if (!active) return;
    markActivity();
    let lastMark = Date.now();
    const onActivity = () => {
      const now = Date.now();
      if (now - lastMark > 15_000) {
        lastMark = now;
        markActivity(now);
      }
    };
    const check = () => {
      const last = Math.max(lastMark, lastActivity() ?? 0);
      if (Date.now() - last > IDLE_LIMIT_MS) logout();
    };
    const events = ["pointerdown", "keydown", "touchstart", "wheel"] as const;
    events.forEach((e) => window.addEventListener(e, onActivity, { passive: true }));
    document.addEventListener("visibilitychange", check);
    const timer = window.setInterval(check, 20_000);
    return () => {
      events.forEach((e) => window.removeEventListener(e, onActivity));
      document.removeEventListener("visibilitychange", check);
      window.clearInterval(timer);
    };
  }, [active, logout]);
}
