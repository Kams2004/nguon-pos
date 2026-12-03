import { useState } from "react";
import { KeyRound, Loader2, Printer } from "lucide-react";
import { useI18n } from "../i18n";
import { EdgeError } from "../lib/till/edgeClient";
import { Modal } from "./ui";

const KNOWN = ["WRONG_REPRINT_CODE", "TOO_MANY_ATTEMPTS", "REPRINT_CODE_REQUIRED"] as const;
type Refusal = (typeof KNOWN)[number] | "OTHER";

/**
 * Asked before printing a ticket again: the gate's code of the day, which only
 * a supervisor has (the back office gives it out, per gate; it changes every
 * day at midnight). The till checks it, then the reprint is counted under the
 * cashier's name, marked on the paper and reported to the back office.
 */
export function ReprintCodeDialog({
  count,
  onCancel,
  onSubmit,
}: {
  /** Tickets that will be printed again. */
  count: number;
  onCancel: () => void;
  /** Checks the code and records the reprint; throws when refused. */
  onSubmit: (code: string) => Promise<void>;
}) {
  const { t } = useI18n();
  const [code, setCode] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<Refusal | null>(null);
  const ready = code.length === 6 && !busy;

  return (
    <Modal title={t("gate.reprint.title", { count })} onClose={busy ? () => {} : onCancel}>
      <form
        onSubmit={(e) => {
          e.preventDefault();
          if (!ready) return;
          setBusy(true);
          setError(null);
          onSubmit(code)
            .catch((err: unknown) => {
              const c = err instanceof EdgeError ? err.code : err instanceof Error ? err.message : "";
              setError((KNOWN as readonly string[]).includes(c) ? (c as Refusal) : "OTHER");
              setCode("");
            })
            .finally(() => setBusy(false));
        }}
        className="space-y-4"
      >
        <p className="flex items-start gap-2 rounded-xl bg-amber-50 px-3 py-2.5 text-sm text-amber-900 ring-1 ring-amber-200">
          <KeyRound className="mt-0.5 h-4 w-4 flex-shrink-0" /> {t("gate.reprint.askSupervisor")}
        </p>
        <label className="block">
          <span className="field-label">{t("gate.reprint.codeLabel")}</span>
          <input
            autoFocus
            inputMode="numeric"
            autoComplete="off"
            pattern="[0-9]{6}"
            maxLength={6}
            value={code}
            onChange={(e) => {
              setCode(e.target.value.replace(/\D/g, "").slice(0, 6));
              setError(null);
            }}
            aria-invalid={error !== null}
            aria-describedby={error ? "reprint-code-error" : undefined}
            placeholder="••••••"
            className={`field text-center font-mono text-3xl font-bold tracking-[0.5em] ${error ? "ring-2 ring-destructive" : ""}`}
          />
        </label>
        {error && (
          <p id="reprint-code-error" role="alert" className="text-sm font-semibold text-destructive">
            {t(`gate.reprint.error.${error}`)}
          </p>
        )}
        <p className="text-xs text-muted-foreground">{t("gate.reprint.counted")}</p>
        <div className="flex gap-3">
          <button type="button" onClick={onCancel} disabled={busy} className="btn-outline flex-1">
            {t("common.cancel")}
          </button>
          <button type="submit" disabled={!ready} className="btn-blue flex-1 disabled:opacity-50">
            {busy ? <Loader2 className="h-4 w-4 animate-spin" /> : <Printer className="h-4 w-4" />} {t("gate.reprint.confirm")}
          </button>
        </div>
      </form>
    </Modal>
  );
}
