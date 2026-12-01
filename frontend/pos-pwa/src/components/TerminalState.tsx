import type { TerminalStatus } from "../lib/api/types";
import { useI18n } from "../i18n";
import { Pill } from "./ui";

/** Reachability + who is logged in — two separate facts, shown side by side. */
export function TerminalState({ t: terminal }: { t: TerminalStatus }) {
  const { t } = useI18n();
  return (
    <div className="flex flex-wrap items-center gap-1.5">
      {terminal.online ? (
        <Pill tone="success" dot>
          {t("common.online")}
        </Pill>
      ) : (
        <Pill tone="danger" dot>
          {t("common.offline")}
        </Pill>
      )}
      {terminal.loggedIn && terminal.currentUserName && terminal.online ? (
        // A long name is cut with "…" (full name on hover), never past the card's edge.
        <Pill tone="info" className="min-w-0 max-w-full">
          <span className="truncate" title={terminal.currentUserName}>
            {t("reports.terminal.connected", { name: terminal.currentUserName })}
          </span>
        </Pill>
      ) : terminal.loggedIn && terminal.currentUserName ? (
        // Went offline without logging out (tab closed, network lost): the
        // session is still open on that device, but nobody is "connected" now.
        <>
          <Pill tone="warning">{t("reports.terminal.sessionOpen")}</Pill>
          <span className="min-w-0 max-w-full truncate text-xs text-muted-foreground" title={terminal.currentUserName}>
            {t("reports.terminal.lastUserName", { name: terminal.currentUserName })}
          </span>
        </>
      ) : (
        <Pill tone="neutral">{t("reports.terminal.noUser")}</Pill>
      )}
    </div>
  );
}
