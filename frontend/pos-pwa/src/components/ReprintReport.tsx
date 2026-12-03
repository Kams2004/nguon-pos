import { Download, Printer } from "lucide-react";
import type { Reprint } from "../lib/api/types";
import { formatDateTime } from "../lib/format";
import { useI18n } from "../i18n";
import { CardHeader } from "./ui";
import { Pagination, usePaged } from "./Pagination";

/**
 * "Billets réimprimés": every ticket printed again over the period — who,
 * which ticket and sale, where, which copy, and why. A reprint is not a sale:
 * many of them by one cashier is the sign to look closer.
 */
export function ReprintReport({
  rows,
  gateName,
  onExport,
}: {
  rows: Reprint[];
  gateName: (id: string) => string;
  onExport: () => void;
}) {
  const { t } = useI18n();
  const paged = usePaged(rows, 25, rows.length);
  return (
    <div id="reprints" className="card scroll-mt-24 overflow-hidden">
      <CardHeader
        title={`${t("reports.reprints.title")} (${rows.length})`}
        action={
          rows.length > 0 && (
            <button onClick={onExport} className="btn-outline px-3 py-1.5 text-xs">
              <Download className="h-3.5 w-3.5" /> {t("common.exportCsv")}
            </button>
          )
        }
      />
      <p className="max-w-[80ch] px-5 pb-3 text-sm text-muted-foreground">{t("reports.reprints.intro")}</p>
      {rows.length === 0 ? (
        <div className="flex flex-col items-center gap-2 border-t border-border p-8 text-center">
          <Printer className="h-9 w-9 text-royal/25" strokeWidth={1.5} />
          <p className="text-sm text-muted-foreground">{t("reports.reprints.empty")}</p>
        </div>
      ) : (
        <div className="overflow-x-auto">
          <table className="w-full text-sm">
            <thead className="border-y border-border bg-muted/40">
              <tr>
                <th className="th">{t("reports.col.date")}</th>
                <th className="th">{t("reports.reprints.ticket")}</th>
                <th className="th">{t("reports.col.reference")}</th>
                <th className="th">{t("reports.col.cashier")}</th>
                <th className="th">{t("reports.col.gate")}</th>
                <th className="th">{t("reports.sessions.till")}</th>
                <th className="th text-right">{t("reports.reprints.copy")}</th>
                <th className="th">{t("reports.reprints.reason")}</th>
              </tr>
            </thead>
            <tbody>
              {paged.pageItems.map((r) => (
                <tr key={`${r.printId}-${r.ticketId}`} className="border-b border-border/60 last:border-0">
                  <td className="td tabular-nums text-muted-foreground">{formatDateTime(r.printedAt)}</td>
                  <td className="td font-mono text-xs font-semibold text-foreground">{r.ticketNumber ?? "—"}</td>
                  <td className="td font-mono text-xs">{r.reference ?? "—"}</td>
                  <td className="td font-semibold text-foreground">{r.userName ?? "—"}</td>
                  <td className="td">{gateName(r.gateId)}</td>
                  <td className="td">{r.deviceLabel ?? "—"}</td>
                  <td className="td text-right">
                    <span className="rounded-md bg-amber-50 px-2 py-0.5 text-xs font-bold text-amber-800 ring-1 ring-amber-200">
                      n° {r.printNo}
                    </span>
                  </td>
                  <td className="td max-w-[22rem] whitespace-normal text-muted-foreground">{r.reason === "CODE" ? t("reports.reprints.byCode") : (r.reason ?? "—")}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      <Pagination
        page={paged.page}
        pages={paged.pages}
        total={paged.total}
        size={paged.size}
        onPage={paged.setPage}
        onSize={paged.setSize}
        unit={t("reports.reprints.unit")}
      />
    </div>
  );
}
