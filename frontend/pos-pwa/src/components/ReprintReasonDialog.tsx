import { useState } from "react";
import { Printer, ShieldAlert } from "lucide-react";
import { useI18n } from "../i18n";
import { Modal } from "./ui";

const REASONS = ["printer", "damaged", "lost", "other"] as const;
type Reason = (typeof REASONS)[number];

/**
 * Asked before printing a ticket again: why. The reprint is then recorded
 * under the cashier's name, marked on the paper, and reported to the back
 * office — a reprint without a new sale is how money can go unrecorded.
 */
export function ReprintReasonDialog({
  count,
  onCancel,
  onConfirm,
}: {
  /** Tickets that will be printed again. */
  count: number;
  onCancel: () => void;
  onConfirm: (reason: string) => void;
}) {
  const { t } = useI18n();
  const [choice, setChoice] = useState<Reason | null>(null);
  const [details, setDetails] = useState("");
  const text = choice === "other" ? details.trim() : choice ? t(`gate.reprint.reason.${choice}`) : "";
  const ready = choice !== null && (choice !== "other" || details.trim().length >= 3);

  return (
    <Modal title={t("gate.reprint.title", { count })} onClose={onCancel}>
      <form
        onSubmit={(e) => {
          e.preventDefault();
          if (ready) onConfirm(text);
        }}
        className="space-y-4"
      >
        <p className="flex items-start gap-2 rounded-xl bg-amber-50 px-3 py-2.5 text-sm text-amber-900 ring-1 ring-amber-200">
          <ShieldAlert className="mt-0.5 h-4 w-4 flex-shrink-0" /> {t("gate.reprint.warning")}
        </p>
        <fieldset className="space-y-2">
          <legend className="field-label">{t("gate.reprint.why")}</legend>
          {REASONS.map((r) => (
            <label
              key={r}
              className={`flex cursor-pointer items-center gap-3 rounded-xl px-3 py-2.5 text-sm font-semibold ring-1 transition-colors ${
                choice === r ? "bg-blue-50 text-royal ring-secondary" : "ring-border hover:bg-muted/50"
              }`}
            >
              <input
                type="radio"
                name="reprint-reason"
                checked={choice === r}
                onChange={() => setChoice(r)}
                className="h-4 w-4 accent-[hsl(var(--secondary))]"
              />
              {t(`gate.reprint.reason.${r}`)}
            </label>
          ))}
        </fieldset>
        {choice === "other" && (
          <textarea
            autoFocus
            required
            maxLength={250}
            value={details}
            onChange={(e) => setDetails(e.target.value)}
            placeholder={t("gate.reprint.detailsPlaceholder")}
            className="field min-h-[4.5rem]"
          />
        )}
        <div className="flex gap-3">
          <button type="button" onClick={onCancel} className="btn-outline flex-1">
            {t("common.cancel")}
          </button>
          <button type="submit" disabled={!ready} className="btn-blue flex-1 disabled:opacity-50">
            <Printer className="h-4 w-4" /> {t("gate.reprint.confirm")}
          </button>
        </div>
      </form>
    </Modal>
  );
}
