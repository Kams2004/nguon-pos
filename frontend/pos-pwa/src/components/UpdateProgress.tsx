import type { Device } from "../lib/api/types";
import { formatDateTime } from "../lib/format";
import { isNewerVersion } from "../lib/platform";
import { useI18n } from "../i18n";
import { Pill } from "./ui";

export type UpdatePhase = "upToDate" | "offline" | "downloading" | "ready" | "installing" | "failed" | "unsupported" | "waiting";

/** Where one till is with the published version — and what will make it move. */
export function updatePhase(d: Device, target: string | null): UpdatePhase {
  if (target === null || !isNewerVersion(target, d.appVersion)) return "upToDate";
  if (!d.online) return "offline";
  if (d.updateTarget && d.updateTarget !== target) return "waiting";
  switch (d.updateState) {
    case "DOWNLOADING":
      return "downloading";
    case "READY":
      return "ready";
    case "INSTALLING":
      return "installing";
    case "FAILED":
      return "failed";
    case "UNSUPPORTED":
      return "unsupported";
    default:
      return "waiting";
  }
}

const TONE: Record<UpdatePhase, "success" | "info" | "warning" | "danger" | "neutral"> = {
  upToDate: "success",
  offline: "neutral",
  downloading: "info",
  ready: "info",
  installing: "info",
  failed: "danger",
  unsupported: "danger",
  waiting: "warning",
};

export function UpdateProgress({ device, target }: { device: Device; target: string | null }) {
  const { t } = useI18n();
  if (device.status !== "ACTIVE") return <span className="text-muted-foreground">—</span>;
  const phase = updatePhase(device, target);
  return (
    <div className="w-72 whitespace-normal">
      <Pill tone={TONE[phase]} dot={phase === "downloading" || phase === "installing"}>
        {t(`settings.updates.phase.${phase}`, { version: target ?? "" })}
      </Pill>
      <p className="mt-1 text-[11px] leading-snug text-muted-foreground">
        {phase === "offline"
          ? t("settings.updates.hint.offline", { since: device.lastSeenAt ? formatDateTime(device.lastSeenAt) : "—" })
          : phase === "failed"
            ? (device.updateError ?? "")
            : phase === "upToDate"
              ? ""
              : t(`settings.updates.hint.${phase}`)}
      </p>
    </div>
  );
}
