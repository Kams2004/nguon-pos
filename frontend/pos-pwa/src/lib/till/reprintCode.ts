// A gate's daily reprint code — the same as the desktop tills and the back
// office compute (spec and reference values: docs/test-vectors/reprint-code.json).
// The browser till checks it on its own, offline too.

/** The day in Douala (YYYY-MM-DD): the code changes at midnight there. */
export function doualaDay(at: Date = new Date()): string {
  return new Intl.DateTimeFormat("en-CA", { timeZone: "Africa/Douala", year: "numeric", month: "2-digit", day: "2-digit" }).format(at);
}

export async function reprintCode(gateSecret: string, day: string): Promise<string> {
  const enc = new TextEncoder();
  const key = await crypto.subtle.importKey("raw", enc.encode(gateSecret), { name: "HMAC", hash: "SHA-256" }, false, ["sign"]);
  const h = new Uint8Array(await crypto.subtle.sign("HMAC", key, enc.encode(`nguon-reprint-code|${day}`)));
  const n = ((h[0] << 24) | (h[1] << 16) | (h[2] << 8) | h[3]) & 0x7fffffff;
  return String(n % 1_000_000).padStart(6, "0");
}

/** Today's code — or, in the first half hour of the day, yesterday's. */
export async function acceptsReprintCode(gateSecret: string, code: string, now: Date = new Date()): Promise<boolean> {
  const c = code.trim();
  if (!/^\d{6}$/.test(c)) return false;
  if ((await reprintCode(gateSecret, doualaDay(now))) === c) return true;
  const halfHourAgo = new Date(now.getTime() - 30 * 60_000);
  const yesterday = doualaDay(halfHourAgo);
  return yesterday !== doualaDay(now) && (await reprintCode(gateSecret, yesterday)) === c;
}
