import { useCallback, useEffect, useState } from "react";
import { Download, PauseCircle, Rocket, Trash2 } from "lucide-react";
import { Pagination, usePaged } from "../../components/Pagination";
import { useLiveRefresh, useSession } from "../../context/SessionContext";
import { useConfirm } from "../../context/ConfirmContext";
import { useI18n } from "../../i18n";
import { api, errorMessage } from "../../lib/api/client";
import type { Device, Release, ReleaseOverview } from "../../lib/api/types";
import { formatDateTime } from "../../lib/format";
import { isNewerVersion } from "../../lib/platform";
import { CardHeader, Loading, Pill } from "../../components/ui";
import { updatePhase } from "../../components/UpdateProgress";

const PLATFORM_LABEL: Record<string, string> = { "linux-deb": "Ubuntu", "windows-nsis": "Windows" };

/**
 * Till versions: which one the establishment's tills run. Publishing a
 * version makes every connected till download it, check its signature and
 * install it at a quiet moment; freezing keeps them where they are (e.g.
 * during the festival). Versions are added by deploy/release/publish-release.sh.
 */
export function ReleasesCard({ devices }: { devices: Device[] | null }) {
  const { t } = useI18n();
  const { session } = useSession();
  const confirm = useConfirm();
  const [data, setData] = useState<ReleaseOverview | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const isSuperAdmin = session?.role === "SUPER_ADMIN";

  const load = useCallback(async () => {
    if (!session) return;
    try {
      setData(await api.listReleases(session.token));
    } catch (e) {
      setError(errorMessage(e));
    }
  }, [session]);

  useEffect(() => {
    load();
  }, [load]);
  useLiveRefresh(["AUDIT"], load);

  // Newest first, a few per page.
  const paged = usePaged(data?.releases ?? [], 5, data?.releases.length ?? 0);

  if (!session) return null;

  const active = (devices ?? []).filter((d) => d.status === "ACTIVE");
  const onVersion = (v: string) => active.filter((d) => d.appVersion === v).length;
  const target = data?.targetVersion ?? null;
  const progress = { upToDate: 0, inProgress: 0, failed: 0, offline: 0 };
  for (const d of active) {
    const p = updatePhase(d, target);
    if (p === "upToDate") progress.upToDate++;
    else if (p === "offline") progress.offline++;
    else if (p === "failed" || p === "unsupported") progress.failed++;
    else progress.inProgress++;
  }

  const choose = async (version: string | null) => {
    const ok = await confirm(
      version
        ? {
            title: t("settings.releases.publishTitle", { version }),
            message: t("settings.releases.publishMessage", { count: active.length }),
            confirmLabel: t("settings.releases.publish"),
          }
        : {
            title: t("settings.releases.freezeTitle"),
            message: t("settings.releases.freezeMessage"),
            confirmLabel: t("settings.releases.freeze"),
          },
    );
    if (!ok) return;
    setBusy(true);
    setError(null);
    try {
      setData(await api.setReleaseTarget(session.token, version));
    } catch (e) {
      setError(errorMessage(e));
    } finally {
      setBusy(false);
    }
  };

  /** The version's installers, as download buttons. */
  const downloads = (r: Release, wrap = true) => (
    <div className={`flex gap-1.5 ${wrap ? "flex-wrap" : ""}`}>
      {r.files.map((f) => {
        const file = f.url.split("/").pop() ?? "";
        return (
          <a
            key={f.platform}
            href={f.url}
            download={file}
            title={t("settings.releases.downloadTitle", { file, sha: f.sha256 })}
            className="btn-outline whitespace-nowrap px-2.5 py-1 text-xs"
          >
            <Download className="h-3.5 w-3.5" /> {PLATFORM_LABEL[f.platform] ?? f.platform}
            <span className="font-normal text-muted-foreground">
              · {t("settings.releases.size", { mb: f.size < 1_000_000 ? "< 1" : Math.round(f.size / 1_000_000) })}
            </span>
          </a>
        );
      })}
    </div>
  );

  /** Older than the deployed version (or, frozen, than the newest): may be deleted. */
  const newest = (data?.releases ?? []).reduce<string | null>((m, r) => (m === null || isNewerVersion(r.version, m) ? r.version : m), null);
  const isOld = (version: string) => {
    const ref = target ?? newest;
    return ref !== null && version !== ref && isNewerVersion(ref, version);
  };
  const oldCount = (data?.releases ?? []).filter((r) => isOld(r.version)).length;

  const remove = async (version: string) => {
    const ok = await confirm({
      title: t("settings.releases.deleteTitle", { version }),
      message: t("settings.releases.deleteMessage"),
      confirmLabel: t("common.delete"),
      tone: "danger",
    });
    if (!ok || !session) return;
    setBusy(true);
    setError(null);
    try {
      setData(await api.deleteRelease(session.token, version));
    } catch (e) {
      setError(errorMessage(e));
    } finally {
      setBusy(false);
    }
  };

  const removeOld = async () => {
    const ok = await confirm({
      title: t("settings.releases.deleteOldTitle", { count: oldCount }),
      message: t("settings.releases.deleteOldMessage", { version: target ?? newest ?? "" }),
      confirmLabel: t("common.delete"),
      tone: "danger",
    });
    if (!ok || !session) return;
    setBusy(true);
    setError(null);
    try {
      setData(await api.deleteOldReleases(session.token));
    } catch (e) {
      setError(errorMessage(e));
    } finally {
      setBusy(false);
    }
  };

  /** "Déployée", or the button that publishes this version to the tills — and, for an old one, delete. */
  const action = (version: string) =>
    !isSuperAdmin ? null : version === target ? (
      <Pill tone="success">{t("settings.releases.current")}</Pill>
    ) : (
      <div className="flex items-center justify-end gap-1.5">
        <button onClick={() => choose(version)} disabled={busy} className="btn-outline whitespace-nowrap px-3 py-1.5 text-xs">
          <Rocket className="h-3.5 w-3.5" /> {t("settings.releases.publish")}
        </button>
        {isOld(version) && (
          <button
            onClick={() => remove(version)}
            disabled={busy}
            className="rounded-lg p-1.5 text-muted-foreground hover:bg-red-50 hover:text-destructive"
            title={t("settings.releases.delete")}
            aria-label={`${t("settings.releases.delete")} ${version}`}
          >
            <Trash2 className="h-4 w-4" />
          </button>
        )}
      </div>
    );

  return (
    <div className="card overflow-hidden">
      <CardHeader
        title={t("settings.releases.title")}
        action={
          data &&
          (target ? (
            <div className="flex items-center gap-2">
              <Pill tone="success" dot>
                {t("settings.releases.deployed", { version: target })}
              </Pill>
              {isSuperAdmin && (
                <button onClick={() => choose(null)} disabled={busy} className="btn-outline px-3 py-1.5 text-xs">
                  <PauseCircle className="h-3.5 w-3.5" /> {t("settings.releases.freeze")}
                </button>
              )}
              {isSuperAdmin && oldCount > 0 && (
                <button onClick={removeOld} disabled={busy} className="btn-outline px-3 py-1.5 text-xs text-destructive">
                  <Trash2 className="h-3.5 w-3.5" /> {t("settings.releases.deleteOld", { count: oldCount })}
                </button>
              )}
            </div>
          ) : (
            <div className="flex items-center gap-2">
              <Pill tone="neutral">{t("settings.releases.frozen")}</Pill>
              {isSuperAdmin && oldCount > 0 && (
                <button onClick={removeOld} disabled={busy} className="btn-outline px-3 py-1.5 text-xs text-destructive">
                  <Trash2 className="h-3.5 w-3.5" /> {t("settings.releases.deleteOld", { count: oldCount })}
                </button>
              )}
            </div>
          ))
        }
      />
      <p className="max-w-[75ch] px-5 pb-4 text-sm text-muted-foreground">{t("settings.releases.intro")}</p>
      {target && active.length > 0 && (
        // Where the tills are with the deployed version, so "0 sur 7" never stays a mystery.
        <div className="mx-5 mb-4 flex flex-wrap items-center gap-2 rounded-xl bg-muted/50 px-3 py-2.5 text-xs">
          <span className="font-semibold text-foreground">{t("settings.releases.progressTitle", { version: target })}</span>
          {(["upToDate", "inProgress", "failed", "offline"] as const).map((k) => {
            const n = progress[k];
            if (n === 0) return null;
            const tone = k === "upToDate" ? "success" : k === "failed" ? "danger" : k === "offline" ? "neutral" : "info";
            return (
              <Pill key={k} tone={tone} dot={k === "inProgress"}>
                {t(`settings.releases.progress.${k}`, { count: n })}
              </Pill>
            );
          })}
          {progress.offline > 0 && <span className="text-muted-foreground">{t("settings.releases.offlineHint")}</span>}
        </div>
      )}
      {error && <p className="mx-5 mb-4 rounded-lg bg-red-50 px-3 py-2 text-sm font-semibold text-destructive">{error}</p>}
      {data === null ? (
        !error && <Loading />
      ) : data.releases.length === 0 ? (
        <p className="px-5 pb-6 text-sm text-muted-foreground">{t("settings.releases.empty")}</p>
      ) : (
        <>
          {/* Phones and tablets: one card per version. */}
          <ul className="divide-y divide-border/70 border-t border-border xl:hidden">
            {paged.pageItems.map((r) => (
              <li key={r.version} className="space-y-3 px-5 py-4">
                <div className="flex items-start justify-between gap-3">
                  <div className="min-w-0">
                    <p className="font-semibold tabular-nums">{r.version}</p>
                    <p className="text-xs text-muted-foreground">
                      {formatDateTime(r.createdAt)} · {t("settings.releases.tillsOn", { count: onVersion(r.version), total: active.length })}
                    </p>
                  </div>
                  {action(r.version)}
                </div>
                {r.notes && <p className="text-xs text-muted-foreground">{r.notes}</p>}
                {downloads(r)}
              </li>
            ))}
          </ul>

          {/* Wide screens: the table. */}
          <div className="hidden xl:block">
            <table className="w-full text-sm">
              <thead className="border-y border-border bg-muted/40">
                <tr>
                  <th className="th">{t("settings.releases.col.version")}</th>
                  <th className="th">{t("settings.releases.col.systems")}</th>
                  <th className="th">{t("settings.releases.col.tills")}</th>
                  <th className="th">{t("settings.releases.col.added")}</th>
                  {isSuperAdmin && <th className="th" />}
                </tr>
              </thead>
              <tbody>
                {paged.pageItems.map((r) => (
                  <tr key={r.version} className="border-b border-border/60 last:border-0">
                    <td className="td w-full whitespace-normal">
                      <p className="font-semibold tabular-nums">{r.version}</p>
                      {r.notes && (
                        // Long notes: two lines here, the whole text on hover.
                        <p title={r.notes} className="line-clamp-2 max-w-[60ch] text-xs text-muted-foreground">
                          {r.notes}
                        </p>
                      )}
                    </td>
                    <td className="td">{downloads(r, false)}</td>
                    <td className="td tabular-nums text-muted-foreground">
                      {t("settings.releases.tillsOn", { count: onVersion(r.version), total: active.length })}
                    </td>
                    <td className="td text-muted-foreground">{formatDateTime(r.createdAt)}</td>
                    {isSuperAdmin && <td className="td text-right">{action(r.version)}</td>}
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </>
      )}
      {data && (
        <Pagination
          page={paged.page}
          pages={paged.pages}
          total={paged.total}
          size={paged.size}
          onPage={paged.setPage}
          onSize={paged.setSize}
          unit={t("settings.releases.unit")}
        />
      )}
    </div>
  );
}
