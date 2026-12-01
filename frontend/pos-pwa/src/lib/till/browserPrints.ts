import { api } from "../api/client";
import type { IssuedTicket } from "../offline/sale";
import type { GateSession } from "../offline/session";
import { getOrCreateTerminalId } from "../offline/session";

// Browser till: how many times each ticket was printed, kept in this
// browser, and the print records waiting to reach central (desktop tills keep
// both in their local server instead).
const COUNTS = "nguon-pos.printCounts";
const QUEUE = "nguon-pos.printQueue";

type Queued = Parameters<typeof api.recordPrint>[1];

function read<T>(key: string, fallback: T): T {
  try {
    const raw = localStorage.getItem(key);
    return raw ? (JSON.parse(raw) as T) : fallback;
  } catch {
    return fallback;
  }
}

function write(key: string, value: unknown) {
  try {
    localStorage.setItem(key, JSON.stringify(value));
  } catch {
    /* storage full or blocked: the next print still counts in memory for this screen */
  }
}

export function browserPrintCount(ticketId: string): number {
  return read<Record<string, number>>(COUNTS, {})[ticketId] ?? 0;
}

/** Records tickets just printed; a reprint needs a reason. Returns each ticket's count now. */
export async function recordBrowserPrint(
  session: GateSession,
  saleId: string,
  tickets: IssuedTicket[],
  reason: string | null,
): Promise<Record<string, number>> {
  const counts = read<Record<string, number>>(COUNTS, {});
  const printed = tickets.map((t) => ({ ticketId: t.id, ticketNumber: t.ticketNumber, printNo: (counts[t.id] ?? 0) + 1 }));
  const reprint = printed.some((p) => p.printNo > 1);
  if (reprint && !reason?.trim()) throw new Error("REPRINT_REASON_REQUIRED");
  for (const p of printed) counts[p.ticketId] = p.printNo;
  write(COUNTS, counts);
  const terminalId = getOrCreateTerminalId();
  const queue = read<Queued[]>(QUEUE, []);
  queue.push({
    printId: crypto.randomUUID(),
    transactionId: saleId,
    gateId: session.bootstrap.gate.id,
    terminalId,
    deviceLabel: `${session.bootstrap.gate.name} · caisse ${terminalId.slice(0, 4).toUpperCase()}`,
    tickets: printed,
    reprint,
    reason: reprint ? reason!.trim() : null,
    printedAt: new Date().toISOString(),
  });
  write(QUEUE, queue);
  void flushBrowserPrints(session.token);
  return Object.fromEntries(printed.map((p) => [p.ticketId, p.printNo]));
}

/** Sends the waiting print records (oldest first); what fails stays for the next try. */
export async function flushBrowserPrints(token: string): Promise<void> {
  const queue = read<Queued[]>(QUEUE, []);
  const left: Queued[] = [];
  for (const item of queue) {
    try {
      await api.recordPrint(token, item);
    } catch {
      left.push(item);
    }
  }
  write(QUEUE, left);
}
