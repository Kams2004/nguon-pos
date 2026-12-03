import { useState } from "react";
import { ArrowLeft, Check, Eye, EyeOff, KeyRound, Loader2 } from "lucide-react";
import { useI18n } from "../i18n";
import { errorMessage } from "../lib/api/client";

/** Same rule as the server (AuthController.strong): 10+ characters, a letter and a digit, not the username. */
export function passwordChecks(pw: string, username: string) {
  return {
    length: pw.length >= 10,
    mix: /\p{L}/u.test(pw) && /\d/.test(pw),
    notUsername: pw.length > 0 && pw.toLowerCase() !== username.toLowerCase(),
  };
}

const KNOWN = ["PASSWORD_TOO_WEAK", "SAME_PASSWORD"] as const;

/**
 * First sign-in with a password someone else gave: a new one is chosen —
 * typed twice — before anything else opens.
 */
export function ChoosePassword({
  fullName,
  username,
  onSubmit,
  onCancel,
}: {
  fullName: string;
  username: string;
  /** Sets the password and finishes the login; throws when refused. */
  onSubmit: (newPassword: string) => Promise<void>;
  onCancel: () => void;
}) {
  const { t } = useI18n();
  const [pw, setPw] = useState("");
  const [again, setAgain] = useState("");
  const [show, setShow] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const checks = passwordChecks(pw, username);
  const matches = again.length > 0 && pw === again;
  const ready = checks.length && checks.mix && checks.notUsername && matches && !busy;

  const submit = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!ready) return;
    setBusy(true);
    setError(null);
    try {
      await onSubmit(pw);
    } catch (err) {
      const code = errorMessage(err, "");
      const known = KNOWN.find((k) => k === code);
      const expired = err instanceof Error && "status" in err && (err as { status: number }).status === 401;
      setError(known ? t(`shell.password.error.${known}`) : expired ? t("shell.password.error.expired") : t("shell.password.error.other"));
    } finally {
      setBusy(false);
    }
  };

  const rule = (ok: boolean, label: string) => (
    <li className={`flex items-center gap-2 ${ok ? "text-success" : "text-muted-foreground"}`}>
      <Check className={`h-3.5 w-3.5 ${ok ? "" : "opacity-30"}`} strokeWidth={3} /> {label}
    </li>
  );

  return (
    <form onSubmit={submit} className="w-full max-w-md space-y-5 rounded-3xl bg-white p-7 shadow-2xl shadow-black/30 sm:p-8">
      <div>
        <h1 className="flex items-center gap-2 font-display text-2xl font-bold text-royal">
          <KeyRound className="h-6 w-6" /> {t("shell.password.title")}
        </h1>
        <p className="mt-1 text-sm text-muted-foreground">{t("shell.password.intro", { name: fullName })}</p>
      </div>

      {error && (
        <div role="alert" className="rounded-xl bg-red-50 px-4 py-3 text-center text-sm font-semibold text-destructive">
          {error}
        </div>
      )}

      <div>
        <label className="field-label" htmlFor="new-password">
          {t("shell.password.new")}
        </label>
        <div className="relative">
          <input
            id="new-password"
            type={show ? "text" : "password"}
            required
            autoFocus
            maxLength={200}
            value={pw}
            onChange={(e) => setPw(e.target.value)}
            className="field py-3 pr-12"
            autoComplete="new-password"
          />
          <button
            type="button"
            onClick={() => setShow((v) => !v)}
            className="absolute right-3 top-1/2 -translate-y-1/2 rounded-md p-1 text-muted-foreground hover:text-secondary"
            aria-label={show ? t("shell.login.hidePassword") : t("shell.login.showPassword")}
          >
            {show ? <EyeOff className="h-4 w-4" /> : <Eye className="h-4 w-4" />}
          </button>
        </div>
        <ul className="mt-2 space-y-1 text-xs font-semibold">
          {rule(checks.length, t("shell.password.rule.length"))}
          {rule(checks.mix, t("shell.password.rule.mix"))}
          {rule(checks.notUsername, t("shell.password.rule.notUsername"))}
        </ul>
      </div>

      <div>
        <label className="field-label" htmlFor="confirm-password">
          {t("shell.password.confirm")}
        </label>
        <input
          id="confirm-password"
          type={show ? "text" : "password"}
          required
          maxLength={200}
          value={again}
          onChange={(e) => setAgain(e.target.value)}
          aria-invalid={again.length > 0 && !matches}
          className={`field py-3 ${again.length > 0 && !matches ? "ring-2 ring-destructive" : ""}`}
          autoComplete="new-password"
        />
        {again.length > 0 && !matches && <p className="mt-1 text-xs font-semibold text-destructive">{t("shell.password.mismatch")}</p>}
      </div>

      <button type="submit" disabled={!ready} className="btn-gold w-full py-3.5 text-base disabled:opacity-50">
        {busy && <Loader2 className="h-4 w-4 animate-spin" />} {t("shell.password.submit")}
      </button>
      <button
        type="button"
        onClick={onCancel}
        className="flex items-center gap-1.5 text-xs font-semibold text-muted-foreground hover:text-foreground"
      >
        <ArrowLeft className="h-3.5 w-3.5" /> {t("shell.login.otherAccount")}
      </button>
    </form>
  );
}
