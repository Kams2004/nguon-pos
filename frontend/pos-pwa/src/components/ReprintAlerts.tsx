import { useCallback, useEffect, useState } from "react";
import { Link } from "react-router-dom";
import { Bell, Printer, X } from "lucide-react";
import { useLiveEvents, useSession } from "../context/SessionContext";
import { api } from "../lib/api/client";
import { formatTime } from "../lib/format";
import { useI18n } from "../i18n";

const SEEN_KEY = "nguon-pos.reprintsSeenAt";
const REPORT = "/admin/reports#reprints";

type Alert = { id: string; tickets: string[]; printNo: number; userName: string | null; deviceLabel: string | null; reason: string | null; at: string };

function seenAt(): string {
  try {
    const v = localStorage.getItem(SEEN_KEY);
    if (v) return v;
  } catch {
    /* fall through */
  }
  const d = new Date();
  d.setHours(0, 0, 0, 0);
  return d.toISOString();
}

/**
 * The back office hears about every reprint as it happens: a notice in the
 * corner (who, which ticket, where, why) and a count on the bell until
 * someone opens the list in Rapports.
 */
export function useReprintAlerts() {
  const { session } = useSession();
  const [unseen, setUnseen] = useState(0);
  const [alerts, setAlerts] = useState<Alert[]>([]);

  const recount = useCallback(() => {
    if (!session) return;
    api
      .reprints(session.token, seenAt(), new Date(Date.now() + 60_000).toISOString())
      .then((list) => setUnseen(list.length))
      .catch(() => {});
  }, [session]);

  useEffect(recount, [recount]);

  useLiveEvents(["TICKET_REPRINTED"], (e) => {
    const d = e.data as { transactionId: string; tickets: string[]; printNo: number; userName: string | null; deviceLabel: string | null; reason: string | null; printedAt: string };
    setUnseen((n) => n + d.tickets.length);
    setAlerts((list) =>
      [{ id: `${d.transactionId}-${d.printedAt}`, tickets: d.tickets, printNo: d.printNo, userName: d.userName, deviceLabel: d.deviceLabel, reason: d.reason, at: d.printedAt }, ...list].slice(0, 3),
    );
  });

  const markSeen = () => {
    try {
      localStorage.setItem(SEEN_KEY, new Date().toISOString());
    } catch {
      /* the count comes back on reload */
    }
    setUnseen(0);
    setAlerts([]);
  };

  return { unseen, alerts, dismiss: (id: string) => setAlerts((l) => l.filter((a) => a.id !== id)), markSeen };
}

/** The bell: to the journal, or to the reprints when some are new (with their count). */
export function ReprintBell({ unseen, onOpen }: { unseen: number; onOpen: () => void }) {
  const { t } = useI18n();
  return (
    <Link
      to={unseen > 0 ? REPORT : "/admin/logs"}
      onClick={() => unseen > 0 && onOpen()}
      className="relative rounded-full p-2 text-muted-foreground hover:bg-muted"
      aria-label={unseen > 0 ? t("reports.reprints.bell", { count: unseen }) : t("shell.nav.logs")}
      title={unseen > 0 ? t("reports.reprints.bell", { count: unseen }) : undefined}
    >
      <Bell className="h-5 w-5" />
      {unseen > 0 && (
        <span className="absolute -right-0.5 -top-0.5 flex h-[18px] min-w-[18px] items-center justify-center rounded-full bg-destructive px-1 text-[10px] font-bold text-white ring-2 ring-card">
          {unseen > 99 ? "99+" : unseen}
        </span>
      )}
    </Link>
  );
}

/** The notices in the corner, newest on top. */
export function ReprintToasts({ alerts, onDismiss, onOpen }: { alerts: Alert[]; onDismiss: (id: string) => void; onOpen: () => void }) {
  const { t } = useI18n();
  if (alerts.length === 0) return null;
  return (
    <div className="no-print fixed bottom-4 right-4 z-40 flex w-[min(24rem,calc(100vw-2rem))] flex-col gap-2" role="status" aria-live="polite">
      {alerts.map((a) => (
        <div key={a.id} className="card flex gap-3 p-3.5 shadow-xl ring-1 ring-amber-200 animate-in fade-in slide-in-from-bottom-2">
          <div className="flex h-9 w-9 flex-shrink-0 items-center justify-center rounded-full bg-amber-50 text-amber-700">
            <Printer className="h-4 w-4" />
          </div>
          <div className="min-w-0 flex-1 text-sm">
            <p className="font-bold text-foreground">{t("reports.reprints.toastTitle", { count: a.tickets.length })}</p>
            <p className="text-muted-foreground">
              {t("reports.reprints.toastBody", {
                who: a.userName ?? "?",
                where: a.deviceLabel ?? "?",
                n: a.printNo,
                time: formatTime(a.at),
              })}
            </p>
            {a.reason && (
              <p className="mt-0.5 truncate text-xs text-muted-foreground">
                {a.reason === "CODE" ? t("reports.reprints.byCode") : `« ${a.reason} »`}
              </p>
            )}
            <Link to={REPORT} onClick={onOpen} className="mt-1 inline-block text-xs font-semibold text-secondary hover:underline">
              {t("reports.reprints.see")}
            </Link>
          </div>
          <button onClick={() => onDismiss(a.id)} className="self-start rounded-md p-1 text-muted-foreground hover:bg-muted" aria-label={t("common.close")}>
            <X className="h-4 w-4" />
          </button>
        </div>
      ))}
    </div>
  );
}
