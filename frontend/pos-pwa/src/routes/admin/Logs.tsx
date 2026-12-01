import { useCallback, useEffect, useMemo, useState } from "react";
import {
  Ban,
  BadgeCheck,
  DoorOpen,
  Image as ImageIcon,
  KeyRound,
  Layers,
  MonitorSmartphone,
  Printer,
  ScanLine,
  Settings,
  ShieldCheck,
  ShoppingCart,
  Tags,
  UserCog,
  UserRound,
  X,
  type LucideIcon,
} from "lucide-react";
import { useLiveEvents, useSession } from "../../context/SessionContext";
import { api, errorMessage } from "../../lib/api/client";
import type { AdminGate, AdminUser, AuditCategory, AuditEntry, TerminalStatus } from "../../lib/api/types";
import { Pagination } from "../../components/Pagination";
import { CardHeader, PageHeader, RefreshButton, SearchInput, SkeletonRows } from "../../components/ui";
import { locale, useI18n } from "../../i18n";

// Labels: `reports.logs.cat.<value>`, read at render time.
const CATEGORIES: { value: AuditCategory; icon: LucideIcon; tone: string }[] = [
  { value: "SALE", icon: ShoppingCart, tone: "bg-emerald-50 text-emerald-700" },
  { value: "SCAN", icon: ScanLine, tone: "bg-teal-50 text-teal-700" },
  { value: "PRINT", icon: Printer, tone: "bg-amber-50 text-amber-800" },
  { value: "VOID", icon: Ban, tone: "bg-red-50 text-destructive" },
  { value: "TERMINAL", icon: MonitorSmartphone, tone: "bg-blue-50 text-secondary" },
  { value: "AUTH", icon: KeyRound, tone: "bg-slate-100 text-slate-700" },
  { value: "USER", icon: UserCog, tone: "bg-violet-50 text-violet-700" },
  { value: "CATALOG", icon: Tags, tone: "bg-orange-50 text-orange-700" },
  { value: "SETTINGS", icon: Settings, tone: "bg-stone-100 text-stone-700" },
  { value: "MEDIA", icon: ImageIcon, tone: "bg-pink-50 text-pink-700" },
  { value: "SUBSCRIPTION", icon: BadgeCheck, tone: "bg-indigo-50 text-indigo-700" },
];

/** "": every gate; "none": back-office activity; otherwise a gate id. */
type GateTab = string;
const TAB_KEY = "nguon-pos.logs.gate";

function readTab(): GateTab {
  try {
    return localStorage.getItem(TAB_KEY) ?? "";
  } catch {
    return "";
  }
}

/**
 * The activity journal, gate by gate: what is happening at Porte A right now,
 * at Porte B, in the back office — or everything. Narrowed further by kind of
 * activity and by person; new entries arrive on their own.
 */
export default function Logs() {
  const { session } = useSession();
  const { t } = useI18n();
  const [entries, setEntries] = useState<AuditEntry[] | null>(null);
  const [gates, setGates] = useState<AdminGate[]>([]);
  const [users, setUsers] = useState<AdminUser[]>([]);
  const [terminals, setTerminals] = useState<TerminalStatus[]>([]);
  const [tab, setTabState] = useState<GateTab>(readTab);
  const [category, setCategory] = useState<AuditCategory | "">("");
  const [userId, setUserId] = useState("");
  const [query, setQuery] = useState("");
  const [debounced, setDebounced] = useState("");
  const [page, setPage] = useState(0);
  const [size, setSize] = useState(50);
  const [total, setTotal] = useState(0);
  const [fresh, setFresh] = useState<Set<string>>(new Set());
  const [error, setError] = useState<string | null>(null);

  const setTab = (v: GateTab) => {
    setTabState(v);
    try {
      localStorage.setItem(TAB_KEY, v);
    } catch {
      /* remembered for this visit only */
    }
  };

  useEffect(() => {
    const id = setTimeout(() => setDebounced(query.trim()), 350);
    return () => clearTimeout(id);
  }, [query]);

  // Gates, people and who is signed in where (for the tabs and "right now").
  const loadContext = useCallback(async () => {
    if (!session) return;
    const [g, u, term] = await Promise.all([
      api.listGates(session.token).catch(() => [] as AdminGate[]),
      api.listUsers(session.token).catch(() => [] as AdminUser[]),
      api.syncStatus(session.token).catch(() => [] as TerminalStatus[]),
    ]);
    setGates(g);
    setUsers(u);
    setTerminals(term);
  }, [session]);
  useEffect(() => {
    loadContext();
  }, [loadContext]);
  useLiveEvents(["TERMINAL_STATUS"], (e) => {
    const s = e.data as TerminalStatus;
    setTerminals((list) => [...list.filter((x) => x.terminalId !== s.terminalId), s]);
  });

  const load = useCallback(async () => {
    if (!session) return;
    try {
      const res = await api.listAudit(session.token, { page, size, category, q: debounced, gate: tab, userId });
      setEntries(res.content);
      setTotal(res.totalElements);
      setError(null);
    } catch (e) {
      setError(errorMessage(e));
      setEntries([]);
    }
  }, [session, page, size, category, debounced, tab, userId]);

  useEffect(() => {
    setEntries(null);
    load();
  }, [load]);
  // A new tab, filter or search starts again from the newest entries.
  useEffect(() => setPage(0), [category, debounced, size, tab, userId]);

  useLiveEvents(["AUDIT"], (e) => {
    const entry = e.data as AuditEntry;
    if (category && entry.category !== category) return;
    if (tab === "none" && entry.gateId) return;
    if (tab && tab !== "none" && entry.gateId !== tab) return;
    if (userId && entry.actorUserId !== userId) return;
    const q = debounced.toLowerCase();
    if (q && !`${entry.summary} ${entry.actorName ?? ""}`.toLowerCase().includes(q)) return;
    setTotal((n) => n + 1);
    // Live entries slide in on the first page only; on later pages they'd shift what you're reading.
    if (page !== 0) return;
    setEntries((prev) => (prev && !prev.some((p) => p.id === entry.id) ? [entry, ...prev].slice(0, size) : prev));
    setFresh((prev) => new Set(prev).add(entry.id));
    setTimeout(
      () =>
        setFresh((prev) => {
          const next = new Set(prev);
          next.delete(entry.id);
          return next;
        }),
      4_000,
    );
  });
  // After a reconnect, refetch: entries written while the stream was down never arrived live.
  useLiveEvents(["HELLO"], () => {
    load();
    loadContext();
  });

  // Who is signed in where right now (online tills only).
  const onNow = useMemo(() => terminals.filter((x) => x.online && x.loggedIn && x.currentUserId), [terminals]);
  const gateName = (id: string | null | undefined) => (id ? (gates.find((g) => g.id === id)?.name ?? "?") : null);
  const people = useMemo(() => users.filter((u) => u.role !== "SUPER_ADMIN" || u.id === userId).sort((a, b) => a.fullName.localeCompare(b.fullName)), [users, userId]);

  if (!session) return null;

  const tabs: { value: GateTab; label: string; icon: LucideIcon; count?: number }[] = [
    { value: "", label: t("reports.logs.allGates"), icon: Layers },
    ...gates.map((g) => ({ value: g.id, label: g.name, icon: DoorOpen, count: onNow.filter((x) => x.gateId === g.id).length })),
    { value: "none", label: t("reports.logs.backOffice"), icon: ShieldCheck },
  ];
  const here = tab && tab !== "none" ? onNow.filter((x) => x.gateId === tab) : [];
  const selectedPerson = users.find((u) => u.id === userId);

  return (
    <>
      <PageHeader
        title={t("reports.logs.title")}
        subtitle={t("reports.logs.subtitleByGate")}
        actions={
          <RefreshButton
            onRefresh={async () => {
              await Promise.all([load(), loadContext()]);
            }}
          />
        }
      />

      {/* Gate tabs */}
      <nav className="card flex gap-1.5 overflow-x-auto p-2" aria-label={t("reports.logs.byGate")}>
        {tabs.map((x) => {
          const on = tab === x.value;
          return (
            <button
              key={x.value || "all"}
              onClick={() => setTab(x.value)}
              aria-pressed={on}
              className={`flex flex-shrink-0 items-center gap-2 rounded-xl px-3.5 py-2 text-sm font-semibold transition-colors ${
                on ? "bg-secondary text-white shadow-sm" : "text-muted-foreground hover:bg-muted hover:text-foreground"
              }`}
            >
              <x.icon className="h-4 w-4" /> {x.label}
              {x.count !== undefined && x.count > 0 && (
                <span
                  className={`flex items-center gap-1 rounded-full px-1.5 text-[11px] font-bold ${on ? "bg-white/20 text-white" : "bg-emerald-50 text-emerald-700"}`}
                  title={t("settings.gates.signedInCount", { count: x.count })}
                >
                  <span className="h-1.5 w-1.5 rounded-full bg-emerald-500" aria-hidden /> {x.count}
                </span>
              )}
            </button>
          );
        })}
      </nav>

      {/* Right now at this gate */}
      {tab && tab !== "none" && (
        <div className="card">
          <CardHeader title={t("reports.logs.nowAt", { gate: gateName(tab) ?? "" })} />
          {here.length === 0 ? (
            <p className="px-5 pb-4 text-sm text-muted-foreground">{t("reports.logs.nobodyNow")}</p>
          ) : (
            <div className="flex flex-wrap gap-2 px-5 pb-4">
              {here.map((x) => (
                <button
                  key={x.terminalId}
                  onClick={() => setUserId(x.currentUserId ?? "")}
                  className={`flex items-center gap-2.5 rounded-xl px-3 py-2 text-left ring-1 transition-colors ${
                    userId === x.currentUserId ? "bg-blue-50 ring-secondary" : "ring-border hover:bg-muted/50"
                  }`}
                  title={t("reports.logs.onlyThisPerson")}
                >
                  <span className="h-2 w-2 rounded-full bg-emerald-500" aria-hidden />
                  <span>
                    <span className="block text-sm font-semibold text-foreground">{x.currentUserName}</span>
                    <span className="block text-[11px] text-muted-foreground">{x.deviceLabel ?? x.terminalId.slice(0, 8)}</span>
                  </span>
                </button>
              ))}
            </div>
          )}
        </div>
      )}

      {/* Kind of activity, person, search */}
      <div className="card space-y-3 p-4">
        <div className="flex flex-wrap items-center gap-3">
          <div className="min-w-[14rem] flex-1">
            <SearchInput value={query} onChange={setQuery} placeholder={t("reports.logs.searchPlaceholder")} />
          </div>
          <label className="flex items-center gap-2 text-sm">
            <UserRound className="h-4 w-4 text-muted-foreground" />
            <span className="sr-only">{t("reports.logs.person")}</span>
            <select value={userId} onChange={(e) => setUserId(e.target.value)} className="field w-56 py-2">
              <option value="">{t("reports.logs.everyone")}</option>
              {people.map((u) => (
                <option key={u.id} value={u.id}>
                  {u.fullName}
                </option>
              ))}
            </select>
          </label>
        </div>
        <div className="flex flex-wrap gap-1.5">
          <button
            onClick={() => setCategory("")}
            className={`rounded-lg px-3 py-1.5 text-xs font-semibold ${category === "" ? "bg-secondary text-white" : "bg-muted text-muted-foreground hover:text-foreground"}`}
          >
            {t("reports.logs.all")}
          </button>
          {CATEGORIES.map((c) => (
            <button
              key={c.value}
              onClick={() => setCategory(c.value)}
              className={`inline-flex items-center gap-1.5 rounded-lg px-3 py-1.5 text-xs font-semibold ${
                category === c.value ? "bg-secondary text-white" : "bg-muted text-muted-foreground hover:text-foreground"
              }`}
            >
              <c.icon className="h-3.5 w-3.5" /> {t(`reports.logs.cat.${c.value}`)}
            </button>
          ))}
        </div>
        {selectedPerson && (
          <p className="flex items-center gap-2 text-xs">
            <span className="rounded-full bg-blue-50 px-2.5 py-1 font-semibold text-royal">
              {t("reports.logs.onlyPerson", { name: selectedPerson.fullName })}
            </span>
            <button onClick={() => setUserId("")} className="flex items-center gap-1 text-muted-foreground hover:text-foreground">
              <X className="h-3.5 w-3.5" /> {t("reports.logs.clearPerson")}
            </button>
          </p>
        )}
      </div>

      <div className="card overflow-hidden">
        {error && <p className="m-4 rounded-lg bg-red-50 px-3 py-2 text-sm font-semibold text-destructive">{error}</p>}
        {entries === null ? (
          <SkeletonRows rows={8} cols={3} />
        ) : entries.length === 0 ? (
          <p className="p-8 text-center text-sm text-muted-foreground">{t("reports.logs.none")}</p>
        ) : (
          <ul className="divide-y divide-border">
            {entries.map((e) => {
              const c = CATEGORIES.find((x) => x.value === e.category);
              const Icon = c?.icon ?? Settings;
              const d = new Date(e.occurredAt);
              const gate = gateName(e.gateId);
              return (
                <li
                  key={e.id}
                  className={`flex items-start gap-3 px-4 py-3 transition-colors duration-1000 ${fresh.has(e.id) ? "bg-amber-50" : ""}`}
                >
                  <span className={`mt-0.5 flex h-8 w-8 flex-shrink-0 items-center justify-center rounded-lg ${c?.tone ?? "bg-muted"}`}>
                    <Icon className="h-4 w-4" />
                  </span>
                  <div className="min-w-0 flex-1">
                    <p className="text-sm text-foreground">{e.summary}</p>
                    <p className="flex flex-wrap items-center gap-x-1.5 text-[11px] text-muted-foreground">
                      {e.actorUserId ? (
                        <button onClick={() => setUserId(e.actorUserId!)} className="font-semibold hover:text-secondary hover:underline">
                          {e.actorName ?? t("reports.logs.system")}
                        </button>
                      ) : (
                        <span>{e.actorName ?? t("reports.logs.system")}</span>
                      )}
                      <span>· {c ? t(`reports.logs.cat.${c.value}`) : e.category}</span>
                      {/* On the "every gate" view, where it happened. */}
                      {tab === "" && gate && (
                        <button
                          onClick={() => setTab(e.gateId!)}
                          className="inline-flex items-center gap-1 rounded-md bg-muted px-1.5 py-0.5 font-semibold text-foreground hover:bg-blue-50 hover:text-secondary"
                        >
                          <DoorOpen className="h-3 w-3" /> {gate}
                        </button>
                      )}
                    </p>
                  </div>
                  <time className="flex-shrink-0 text-right text-[11px] leading-tight text-muted-foreground" dateTime={e.occurredAt}>
                    {d.toLocaleDateString(locale(), { day: "2-digit", month: "short" })}
                    <br />
                    <span className="font-semibold text-foreground">{d.toLocaleTimeString(locale())}</span>
                  </time>
                </li>
              );
            })}
          </ul>
        )}
        <Pagination
          page={page}
          pages={Math.max(1, Math.ceil(total / size))}
          total={total}
          size={size}
          onPage={setPage}
          onSize={setSize}
          unit={t("reports.unit.entries")}
        />
      </div>
    </>
  );
}
