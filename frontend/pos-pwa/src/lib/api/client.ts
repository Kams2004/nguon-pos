import type {
  Device,
  ReleaseOverview,
  PendingEnrollment,
  EnrollmentCode,
  DirectoryUser,
  SubscriptionOverview,
  SubscriptionPaymentMethod,
  SubscriptionSettings,
  ScanFilter,
  ScanPage,
  AuditEntry,
  Branding,
  MediaItem,
  TicketDesign,
  DesignOptions,
  AdminEstablishment,
  AdminGate,
  ReprintCode,
  AdminTicketType,
  AdminUser,
  BootstrapResponse,
  LoginResponse,
  PrintMode,
  ReceiptMode,
  Role,
  SaleSyncEntry,
  SaleSyncResult,
  ScanSyncEntry,
  ScanSyncResult,
  TerminalStatus,
  TransactionSummary,
  GateChoice,
  TillSession,
  Reprint,
} from "./types";
import { translate, getLang } from "../../i18n";

// nginx routes by path prefix — /api/auth -> auth-service's own /auth/**,
// /api/catalog -> catalog-service's /catalog/**, /api/sales -> sales-service's
// /sales/**. The service's own @RequestMapping base stays in the URL (hence
// the doubled "auth"/"sales" segments below) — nginx only strips the
// routing prefix, not the controller's own path.
const AUTH_BASE = "/api/auth";
const CATALOG_BASE = "/api/catalog";
const SALES_BASE = "/api/sales";

class ApiError extends Error {
  constructor(
    message: string,
    public status: number,
  ) {
    super(message);
  }
}

async function request<T>(url: string, options: RequestInit = {}): Promise<T> {
  const res = await fetch(url, {
    ...options,
    headers: {
      "Content-Type": "application/json",
      // Server-side error messages in the screen's language.
      "Accept-Language": getLang(),
      ...options.headers,
    },
  });
  if (!res.ok) {
    const body = await res.text().catch(() => "");
    throw new ApiError(body || `Request failed (${res.status})`, res.status);
  }
  if (res.status === 204) return undefined as T;
  return res.json() as Promise<T>;
}

function authHeader(token: string): Record<string, string> {
  return { Authorization: `Bearer ${token}` };
}

export const api = {
  login(username: string, password: string): Promise<LoginResponse> {
    return request(`${AUTH_BASE}/auth/login`, {
      method: "POST",
      body: JSON.stringify({ username, password }),
    });
  },

  /** Sets a new password; with the token of a first sign-in no current password is needed. Answers like login. */
  changePassword(token: string, newPassword: string, currentPassword?: string): Promise<LoginResponse> {
    return request(`${AUTH_BASE}/auth/password`, {
      method: "POST",
      headers: authHeader(token),
      body: JSON.stringify({ newPassword, currentPassword }),
    });
  },

  /** The till's documents for a gate the user may work at (none: their only gate). */
  bootstrap(token: string, gateId?: string): Promise<BootstrapResponse> {
    const q = gateId ? `?gateId=${encodeURIComponent(gateId)}` : "";
    return request(`${CATALOG_BASE}/catalog/bootstrap${q}`, {
      headers: authHeader(token),
    });
  },

  /** The active gates this user may work at. */
  myGates(token: string): Promise<GateChoice[]> {
    return request(`${CATALOG_BASE}/catalog/my-gates`, { headers: authHeader(token) });
  },

  syncTransactions(token: string, terminalId: string, gateId: string, entries: SaleSyncEntry[]): Promise<{ results: SaleSyncResult[] }> {
    return request(`${SALES_BASE}/sales/sync/transactions`, {
      method: "POST",
      headers: authHeader(token),
      body: JSON.stringify({ terminalId, gateId, entries }),
    });
  },

  syncScans(token: string, terminalId: string, gateId: string, entries: ScanSyncEntry[]): Promise<{ results: ScanSyncResult[] }> {
    return request(`${SALES_BASE}/sales/sync/scans`, {
      method: "POST",
      headers: authHeader(token),
      body: JSON.stringify({ terminalId, gateId, entries }),
    });
  },

  /** Tickets a browser till printed; a reprint is journaled and announced to the back office. */
  recordPrint(
    token: string,
    data: {
      printId: string;
      transactionId: string;
      gateId: string;
      terminalId: string;
      deviceLabel: string;
      tickets: { ticketId: string; ticketNumber: string; printNo: number }[];
      reprint: boolean;
      reason: string | null;
      printedAt: string;
    },
  ): Promise<void> {
    return request(`${SALES_BASE}/sales/sync/prints`, { method: "POST", headers: authHeader(token), body: JSON.stringify(data) });
  },

  /** Reprinted tickets in [from, to), newest first (Rapports, alerts). */
  reprints(token: string, from: string, to: string): Promise<Reprint[]> {
    const q = `from=${encodeURIComponent(from)}&to=${encodeURIComponent(to)}`;
    return request(`${SALES_BASE}/sales/admin/reprints?${q}`, { headers: authHeader(token) });
  },

  heartbeat(token: string, terminalId: string, gateId: string, localPendingCount: number, deviceLabel?: string): Promise<void> {
    return request(`${SALES_BASE}/sales/sync/heartbeat`, {
      method: "POST",
      headers: authHeader(token),
      body: JSON.stringify({ terminalId, gateId, localPendingCount, deviceLabel }),
    });
  },

  terminalLogout(token: string, terminalId: string): Promise<void> {
    return request(`${SALES_BASE}/sales/sync/terminal-logout`, {
      method: "POST",
      headers: authHeader(token),
      body: JSON.stringify({ terminalId }),
    });
  },

  logout(token: string): Promise<void> {
    return request(`${AUTH_BASE}/auth/logout`, { method: "POST", headers: authHeader(token) });
  },

  listTransactions(
    token: string,
    page = 0,
    size = 25,
    filters: { terminalId?: string; cashierUserId?: string; gateId?: string; ticketTypeId?: string; from?: string; to?: string } = {},
  ): Promise<{ content: TransactionSummary[]; totalElements: number; totalPages: number }> {
    const params = new URLSearchParams({ page: String(page), size: String(size) });
    if (filters.terminalId) params.set("terminalId", filters.terminalId);
    if (filters.cashierUserId) params.set("cashierUserId", filters.cashierUserId);
    if (filters.gateId) params.set("gateId", filters.gateId);
    if (filters.ticketTypeId) params.set("ticketTypeId", filters.ticketTypeId);
    if (filters.from) params.set("from", filters.from);
    if (filters.to) params.set("to", filters.to);
    return request(`${SALES_BASE}/sales/transactions?${params}`, {
      headers: authHeader(token),
    });
  },

  listScans(
    token: string,
    page = 0,
    size = 25,
    filters: { result?: ScanFilter; gateId?: string; terminalId?: string; from?: string; to?: string } = {},
  ): Promise<ScanPage> {
    const params = new URLSearchParams({ page: String(page), size: String(size) });
    for (const [k, v] of Object.entries(filters)) if (v) params.set(k, v);
    return request(`${SALES_BASE}/sales/admin/scans?${params}`, { headers: authHeader(token) });
  },

  listAudit(
    token: string,
    /** gate: a gate id, or "none" for back-office activity; userId: one person's activity. */
    params: { page?: number; size?: number; category?: string; q?: string; gate?: string; userId?: string } = {},
  ): Promise<{ content: AuditEntry[]; totalElements: number }> {
    const qs = new URLSearchParams();
    for (const [k, v] of Object.entries(params)) if (v !== undefined && v !== "") qs.set(k, String(v));
    return request(`${SALES_BASE}/sales/admin/audit?${qs}`, { headers: authHeader(token) });
  },

  voidTransaction(token: string, id: string, reason: string): Promise<TransactionSummary> {
    return request(`${SALES_BASE}/sales/transactions/${id}/void`, {
      method: "POST",
      headers: authHeader(token),
      body: JSON.stringify({ reason }),
    });
  },

  // ── Admin: desktop tills (enrollment, revocation) ───────────────────

  listDevices(token: string): Promise<Device[]> {
    return request(`${SALES_BASE}/sales/admin/devices`, { headers: authHeader(token) });
  },

  createEnrollmentCode(token: string, gateId: string, label: string): Promise<EnrollmentCode> {
    return request(`${SALES_BASE}/sales/admin/devices/enrollment-codes`, {
      method: "POST",
      headers: authHeader(token),
      body: JSON.stringify({ gateId, label }),
    });
  },

  listPendingEnrollments(token: string): Promise<PendingEnrollment[]> {
    return request(`${SALES_BASE}/sales/admin/devices/enrollment-codes`, { headers: authHeader(token) });
  },

  cancelEnrollment(token: string, id: string): Promise<void> {
    return request(`${SALES_BASE}/sales/admin/devices/enrollment-codes/${encodeURIComponent(id)}`, {
      method: "DELETE",
      headers: authHeader(token),
    });
  },

  revokeDevice(token: string, id: string): Promise<void> {
    return request(`${SALES_BASE}/sales/admin/devices/${encodeURIComponent(id)}/revoke`, { method: "POST", headers: authHeader(token) });
  },

  listReleases(token: string): Promise<ReleaseOverview> {
    return request(`${SALES_BASE}/sales/admin/releases`, { headers: authHeader(token) });
  },

  /** Publish a version to the establishment's tills, or freeze them where they are (null). */
  /** Removes a version and its installers (never the deployed one or a newer one). */
  deleteRelease(token: string, version: string): Promise<ReleaseOverview> {
    return request(`${SALES_BASE}/sales/admin/releases/${encodeURIComponent(version)}`, { method: "DELETE", headers: authHeader(token) });
  },

  /** Removes every version older than the deployed one. */
  deleteOldReleases(token: string): Promise<ReleaseOverview & { deleted: number }> {
    return request(`${SALES_BASE}/sales/admin/releases/delete-old`, { method: "POST", headers: authHeader(token) });
  },

  setReleaseTarget(token: string, version: string | null): Promise<ReleaseOverview> {
    return request(`${SALES_BASE}/sales/admin/releases/target`, {
      method: "PUT",
      headers: authHeader(token),
      body: JSON.stringify({ version }),
    });
  },

  syncStatus(token: string): Promise<TerminalStatus[]> {
    return request(`${SALES_BASE}/sales/admin/sync-status`, {
      headers: authHeader(token),
    });
  },

  /** Who was signed in on which till, at which gate, from when to when, over [from, to). */
  tillSessions(token: string, from: string, to: string): Promise<TillSession[]> {
    const q = `from=${encodeURIComponent(from)}&to=${encodeURIComponent(to)}`;
    return request(`${SALES_BASE}/sales/admin/sync-status/sessions?${q}`, { headers: authHeader(token) });
  },

  // ── Admin: catalog ──────────────────────────────────────────────────

  listGates(token: string): Promise<AdminGate[]> {
    return request(`${CATALOG_BASE}/catalog/admin/gates`, { headers: authHeader(token) });
  },

  /** Each gate's reprint code of the day (changes at midnight, Douala time). */
  reprintCodes(token: string): Promise<ReprintCode[]> {
    return request(`${CATALOG_BASE}/catalog/admin/gates/reprint-codes`, { headers: authHeader(token) });
  },

  createGate(token: string, name: string, code: string): Promise<AdminGate> {
    return request(`${CATALOG_BASE}/catalog/admin/gates`, {
      method: "POST",
      headers: authHeader(token),
      body: JSON.stringify({ name, code }),
    });
  },

  updateGate(token: string, id: string, name: string, active: boolean): Promise<AdminGate> {
    return request(`${CATALOG_BASE}/catalog/admin/gates/${id}`, {
      method: "PUT",
      headers: authHeader(token),
      body: JSON.stringify({ name, active }),
    });
  },

  listTicketTypesAdmin(token: string): Promise<AdminTicketType[]> {
    return request(`${CATALOG_BASE}/catalog/admin/ticket-types`, { headers: authHeader(token) });
  },

  createTicketType(
    token: string,
    data: {
      gateIds: string[];
      name: string;
      price: number;
      currency: string;
      printMode: PrintMode;
      icon: string | null;
      color: string | null;
    },
  ): Promise<AdminTicketType> {
    return request(`${CATALOG_BASE}/catalog/admin/ticket-types`, {
      method: "POST",
      headers: authHeader(token),
      body: JSON.stringify(data),
    });
  },

  updateTicketType(
    token: string,
    id: string,
    data: {
      gateIds: string[];
      name: string;
      price: number;
      currency: string;
      printMode: PrintMode;
      icon: string | null;
      color: string | null;
    },
  ): Promise<AdminTicketType> {
    return request(`${CATALOG_BASE}/catalog/admin/ticket-types/${id}`, {
      method: "PUT",
      headers: authHeader(token),
      body: JSON.stringify(data),
    });
  },

  setTicketTypeActive(token: string, id: string, active: boolean): Promise<AdminTicketType> {
    return request(`${CATALOG_BASE}/catalog/admin/ticket-types/${id}/active`, {
      method: "PUT",
      headers: authHeader(token),
      body: JSON.stringify({ active }),
    });
  },

  // ── Admin: subscription (Super Admin) ────────────────────────────────

  getSubscription(token: string): Promise<SubscriptionOverview> {
    return request(`${CATALOG_BASE}/catalog/admin/subscription`, { headers: authHeader(token) });
  },

  updateSubscriptionSettings(token: string, data: SubscriptionSettings): Promise<SubscriptionOverview> {
    return request(`${CATALOG_BASE}/catalog/admin/subscription/settings`, {
      method: "PUT",
      headers: authHeader(token),
      body: JSON.stringify(data),
    });
  },

  createSubscriptionPeriod(token: string, data: { startDate: string; note?: string }): Promise<SubscriptionOverview> {
    return request(`${CATALOG_BASE}/catalog/admin/subscription/periods`, {
      method: "POST",
      headers: authHeader(token),
      body: JSON.stringify(data),
    });
  },

  cancelSubscriptionPeriod(token: string, id: string): Promise<SubscriptionOverview> {
    return request(`${CATALOG_BASE}/catalog/admin/subscription/periods/${encodeURIComponent(id)}/cancel`, {
      method: "POST",
      headers: authHeader(token),
    });
  },

  recordSubscriptionPayment(
    token: string,
    periodId: string,
    data: { amount: number; method: SubscriptionPaymentMethod; reference?: string; paidAt?: string; note?: string },
  ): Promise<SubscriptionOverview> {
    return request(`${CATALOG_BASE}/catalog/admin/subscription/periods/${encodeURIComponent(periodId)}/payments`, {
      method: "POST",
      headers: authHeader(token),
      body: JSON.stringify(data),
    });
  },

  getEstablishment(token: string): Promise<AdminEstablishment> {
    return request(`${CATALOG_BASE}/catalog/admin/establishment`, { headers: authHeader(token) });
  },

  updateEstablishment(
    token: string,
    data: {
      name: string;
      logoUrl: string | null;
      brandPrimaryColor: string | null;
      brandSecondaryColor: string | null;
      receiptMode: ReceiptMode;
      loginBackgroundUrl: string | null;
    } & TicketDesign &
      DesignOptions,
  ): Promise<AdminEstablishment> {
    return request(`${CATALOG_BASE}/catalog/admin/establishment`, {
      method: "PUT",
      headers: authHeader(token),
      body: JSON.stringify(data),
    });
  },

  getBranding(): Promise<Branding> {
    return request(`${CATALOG_BASE}/catalog/public/branding`);
  },

  // ── Admin: media library ─────────────────────────────────────────────

  listMedia(token: string): Promise<MediaItem[]> {
    return request(`${CATALOG_BASE}/catalog/admin/media`, { headers: authHeader(token) });
  },

  async uploadMedia(token: string, file: File): Promise<MediaItem> {
    // Not via request(): the browser must set the multipart boundary itself.
    const form = new FormData();
    form.append("file", file);
    const res = await fetch(`${CATALOG_BASE}/catalog/admin/media`, { method: "POST", headers: authHeader(token), body: form });
    if (!res.ok) {
      const body = await res.json().catch(() => null);
      throw new ApiError(body?.message || body?.detail || translate("shell.api.uploadFailed", { status: res.status }), res.status);
    }
    return res.json();
  },

  deleteMedia(token: string, id: string): Promise<void> {
    return request(`${CATALOG_BASE}/catalog/admin/media/${id}`, { method: "DELETE", headers: authHeader(token) });
  },

  // ── Admin: users ─────────────────────────────────────────────────────

  /** Names only — readable by coordinators too (cashier filter and breakdown). */
  listDirectory(token: string): Promise<DirectoryUser[]> {
    return request(`${AUTH_BASE}/auth/admin/directory`, { headers: authHeader(token) });
  },

  listUsers(token: string): Promise<AdminUser[]> {
    return request(`${AUTH_BASE}/auth/admin/users`, { headers: authHeader(token) });
  },

  createUser(
    token: string,
    data: { username: string; password: string; fullName: string; role: Role; gateIds: string[] },
  ): Promise<AdminUser> {
    return request(`${AUTH_BASE}/auth/admin/users`, {
      method: "POST",
      headers: authHeader(token),
      body: JSON.stringify(data),
    });
  },

  updateUser(
    token: string,
    id: string,
    data: { fullName: string; role: Role; gateIds: string[]; active: boolean; password?: string },
  ): Promise<AdminUser> {
    return request(`${AUTH_BASE}/auth/admin/users/${id}`, {
      method: "PUT",
      headers: authHeader(token),
      body: JSON.stringify(data),
    });
  },
};

export { ApiError };

/** A readable French message from a failed call — the server's own reason when it gave one. */
export function errorMessage(err: unknown, fallback = translate("common.error")): string {
  if (err instanceof ApiError) {
    try {
      const body = JSON.parse(err.message);
      return body.message || body.detail || fallback;
    } catch {
      return err.message && err.message.length < 200 ? err.message : fallback;
    }
  }
  return err instanceof Error ? err.message : fallback;
}
